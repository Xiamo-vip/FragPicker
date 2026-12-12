package com.fragpicker.android

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.theme.*
import com.fragpicker.android.feature.detail.VideoPlayer
import com.fragpicker.android.feature.detail.VideoChapter
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Rule
import org.junit.Test
import java.io.File
import com.fragpicker.android.core.ui.SourceExcerpt
import com.fragpicker.android.core.ui.videoMatch
import com.fragpicker.android.core.ui.VideoDestination
import org.json.JSONObject
import org.junit.Assert.assertEquals

class VideoPlayerTest {
    @get:Rule val compose = createComposeRule()
    @Test fun handlesLegacyAndIncompleteSources() {
        val item = JSONObject().put("fragmentId", 7L)
        assertEquals(VideoDestination(7), item.videoMatch())
        val match = JSONObject().put("text", "原文").put("startMs", 0).put("endMs", 2000)
        item.put("match", match)
        assertEquals(null, item.videoMatch().startMs)
        item.put("videoMediaPath", "/video")
        assertEquals(VideoDestination(7, 0, 2000, "原文"), item.videoMatch())
        match.put("endMs", 0)
        assertEquals(null, item.videoMatch().endMs)
        match.put("startMs", JSONObject.NULL)
        assertEquals(null, item.videoMatch().startMs)
    }

    @Test fun followsCaptionsAcrossSilenceAndReloadsAfterLongSeek() {
        val position = mutableLongStateOf(0L)
        val requests = mutableListOf<Long>()
        compose.setContent {
            FragmentsPickerTheme(ThemeMode.LIGHT) { Column(Modifier.statusBarsPadding()) {
                com.fragpicker.android.feature.detail.CaptionPanel(position.longValue, false, { at ->
                    requests.add(at)
                    val first = if (at >= 8000L) 8 else 0
                    val rows = org.json.JSONArray()
                    repeat(8) { i ->
                        val n = first + i
                        rows.put(JSONObject().put("ordinal", n).put("startMs", n * 1000)
                            .put("endMs", n * 1000 + 800).put("text", "字幕$n"))
                    }
                    JSONObject().put("items", rows).put("nextMs", if (first == 0) 8000 else JSONObject.NULL)
                }) { position.longValue = it }
            } }
        }
        compose.onNodeWithTag("cue_0").assertIsSelected()
        compose.onNodeWithTag("caption_next").performClick()
        compose.onNodeWithTag("cue_1").assertIsSelected()
        compose.onNodeWithTag("caption_previous").performClick()
        compose.onNodeWithTag("cue_0").assertIsSelected()
        compose.runOnIdle { position.longValue = 800L }
        compose.onNodeWithTag("cue_0").assertIsNotSelected()
        compose.runOnIdle { position.longValue = 6000L }
        compose.onNodeWithTag("cue_6").assertIsDisplayed().assertIsSelected()
        compose.runOnIdle { position.longValue = 12000L }
        compose.onNodeWithTag("cue_12").assertIsDisplayed().assertIsSelected()
        compose.runOnIdle { assertEquals(listOf(0L, 12000L), requests) }
    }

    @Test fun opensTimedSourceAndLoopsLocalVideo() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "match-test.mp4")
        instrumentation.context.assets.open("player-test.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        val source = JSONObject("""{"fragmentId":7,"videoMediaPath":"/video",
            "match":{"startMs":1000,"endMs":2500,"text":"切线与变化率"}}""").videoMatch()
        try {
            compose.setContent {
                var selected by remember { mutableStateOf<VideoDestination?>(null) }
                FragmentsPickerTheme(ThemeMode.LIGHT) {
                    selected?.let {
                        VideoPlayer(file.toURI().toString(), 0, 0, {}, clipStartMs = it.startMs, clipEndMs = it.endMs,
                            captions = { JSONObject("""{"items":[{"ordinal":0,"startMs":1000,"endMs":3000,"text":"切线"}]}""") })
                    } ?: SourceExcerpt(source) { selected = it }
                }
            }
            compose.onNodeWithText("切线与变化率").assertIsDisplayed()
            compose.onNodeWithTag("play_match_7").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("暂停").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("cue_0") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("repeat_clip").performClick().assertIsSelected()
            compose.waitUntil(6000) { compose.onAllNodesWithText("00:02 / 00:04").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(6000) { compose.onAllNodesWithText("00:01 / 00:04").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("video_toggle").performClick()
        } finally { file.delete() }
    }

    @Test fun decodesSelfGeneratedVideoPlaysPausesAndSeeks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "player-test.mp4")
        instrumentation.context.assets.open("player-test.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        try {
            compose.setContent {
                var seek by remember { mutableIntStateOf(0) }
                FragmentsPickerTheme(ThemeMode.DARK) { Column {
                    VideoPlayer(file.toURI().toString(), if (seek > 0) 2000 else 0, seek, {}, chapters = listOf(
                        VideoChapter(0, 0, 2000, "基础概念"), VideoChapter(1, 2000, 4000, "切线与变化率")))
                    Button(onClick = { seek++ }) { Text("跳到两秒") }
                } }
            }
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("video_toggle") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("video_toggle").performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText("00:01 / 00:04").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("暂停").performClick()
            compose.onNodeWithContentDescription("播放").assertExists()
            compose.onNodeWithText("跳到两秒").performClick()
            compose.onNodeWithText("00:02 / 00:04").assertExists()
            compose.onNodeWithTag("video_current_chapter").assertTextContains("切线与变化率", substring = true)
            compose.onNodeWithTag("video_speed").performClick()
            compose.onNodeWithTag("video_speed_1.5").performClick()
            compose.onNodeWithTag("video_speed").assertTextContains("1.5×")
            compose.onNodeWithContentDescription("播放").assertExists()
            compose.onNodeWithTag("video_forward").performClick()
            compose.onNodeWithText("00:04 / 00:04").assertExists()
            compose.onNodeWithTag("video_rewind").performClick()
            compose.onNodeWithText("00:00 / 00:04").assertExists()
            compose.onNodeWithTag("video_seek").performSemanticsAction(SemanticsActions.SetProgress) { it(2000f) }
            compose.onNodeWithTag("video_fullscreen").performClick()
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("video_toggle") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("video_fullscreen_panel").assertIsDisplayed()
            compose.onNodeWithText("00:02 / 00:04").assertExists()
            compose.onNodeWithTag("video_fullscreen").performClick()
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("video_toggle") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("video_fullscreen_panel").assertDoesNotExist()
            compose.onNodeWithTag("video_error").assertDoesNotExist()
            instrumentation.uiAutomation.takeScreenshot()?.let { screenshot ->
                File(instrumentation.targetContext.cacheDir, "player-verified.png").outputStream().use {
                    screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }; screenshot.recycle()
            }
        } finally { file.delete() }
    }
}
