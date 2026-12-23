package com.fragpicker.android

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.theme.*
import com.fragpicker.android.core.ui.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ContextFramePreviewTest {
    @get:Rule val ui = createComposeRule()
    private fun image(at: Long = 1200, relation: String = "NEARBY", distance: Long = 200) =
        ContextFrameImage(at, relation, distance, Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).asImageBitmap())
    private fun body(start: Long = 1000, end: Long? = null, at: Long = 1200, relation: String = "NEARBY", distance: Long = 200) =
        JSONObject().put("fragmentId", 42).put("startMs", start).put("endMs", end ?: JSONObject.NULL)
            .put("purpose", "CONTEXT_ONLY").put("relation", relation).put("distanceMs", distance).put("maxDistanceMs", 10000)
            .put("frame", JSONObject().put("atMs", at).put("image", JSONObject().put("url", "https://example.test/frame")))

    @Test fun readsExactInsideNearbyAndUnavailableWithoutChangingTheSource() = runBlocking {
        val legacyVisual = JSONObject("""{"startMs":61600,"endMs":61600}""")
        assertEquals(61600L, legacyVisual.frameSourcePoint())
        assertNull(legacyVisual.frameSourceInterval())
        val cases = listOf(
            FrameSourceInterval(0, null) to body(0, null, 0, "EXACT", 0),
            FrameSourceInterval(1000, 4000) to body(1000, 4000, 3000, "IN_INTERVAL", 0),
            FrameSourceInterval(1000, null) to body(),
            FrameSourceInterval(1000, 2000) to body(1000, 2000, 2000, "NEARBY", 1),
            FrameSourceInterval(Long.MAX_VALUE, null) to body(Long.MAX_VALUE, null, Long.MAX_VALUE-1, "NEARBY", 1)
        )
        for ((source, response) in cases) {
            var path = ""; var calls = 0
            val result = readContextFrame(42, source, { path = it; response }, { calls++; image().image })!!
            assertEquals("/api/v1/visual/42/reference?startMs=${source.start}" + (source.end?.let { "&endMs=$it" } ?: ""), path)
            assertEquals(response.getJSONObject("frame").getLong("atMs"), result.atMs); assertEquals(1, calls)
        }
        val unavailable = body().put("relation", "UNAVAILABLE").put("frame", JSONObject.NULL).put("distanceMs", JSONObject.NULL)
        assertNull(readContextFrame(42, FrameSourceInterval(1000, null), { unavailable }, { error("Must not decode") }))
    }

    @Test fun rejectsMismatchedIdentityPurposeIntervalsAndNonIntegerTimesBeforeDecode() = runBlocking {
        val bad = listOf(
            body().put("fragmentId", 99), body().put("startMs", 999), body().put("endMs", 2000),
            body().put("purpose", "SUPPORTED"), body().put("startMs", "1000"), body().put("maxDistanceMs", 10001),
            body().put("maxDistanceMs", -1), body().put("distanceMs", 200.5), body().put("relation", "SUPPORTED"),
            body().apply { getJSONObject("frame").put("atMs", 1200.5) }
        )
        for (response in bad) {
            var decoded = false; var rejected = false
            try { readContextFrame(42, FrameSourceInterval(1000, null), { response }, { decoded = true; image().image }) }
            catch (_: Exception) { rejected = true }
            assertTrue(response.toString(), rejected); assertFalse(decoded)
        }
        for (source in listOf("""{"startMs":1.5}""", """{"startMs":-1}""", """{"startMs":1,"endMs":1}""", """{"startMs":1,"endMs":"2"}"""))
            assertNull(JSONObject(source).frameSourceInterval())
    }

    @Test fun rejectsFalseRelationsDistancesAndMissingOrInsecurePictures() = runBlocking {
        val bad = listOf(
            body(at=1200, relation="EXACT", distance=0), body(at=1000, relation="NEARBY", distance=0),
            body(at=11001, distance=10001), body(distance=199), body(at=-1, distance=1001),
            body(relation="IN_INTERVAL", distance=0), body().apply { getJSONObject("frame").put("image", JSONObject.NULL) },
            body().apply { getJSONObject("frame").getJSONObject("image").put("url", "http://example.test/frame") },
            body().put("relation", "UNAVAILABLE")
        )
        for (response in bad) {
            var decoded = false; var rejected = false
            try { readContextFrame(42, FrameSourceInterval(1000, null), { response }, { decoded = true; image().image }) }
            catch (_: Exception) { rejected = true }
            assertTrue(rejected); assertFalse(decoded)
        }
    }

    @Test fun missingTimeDoesNotRequestOrShowCover() {
        var calls = 0
        ui.setContent { ContextFrameContent("missing", false) { calls++; image() } }
        ui.onNodeWithTag("context_frame_missing").assertExists()
        ui.onNodeWithText("刷新画面").assertDoesNotExist(); ui.onNodeWithContentDescription("视频封面").assertDoesNotExist()
        ui.runOnIdle { assertEquals(0, calls) }
    }

    @Test fun loadingFailureRetryPublishesActualTimeAndContextLabelTogether() {
        val first = CompletableDeferred<Unit>(); var calls = 0
        ui.setContent { ContextFrameContent("owner/base/video/source", true) {
            calls++; if (calls == 1) { first.await(); error("Unavailable") }; image()
        } }
        ui.onNodeWithTag("context_frame_loading").assertExists(); first.complete(Unit)
        ui.waitUntil { ui.onAllNodesWithTag("context_frame_error").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("重试画面").performClick()
        ui.waitUntil { ui.onAllNodesWithTag("context_frame_1200").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("context_frame_caption_1200").assertTextContains("附近画面 · 00:01.200（相距 0.200 秒）", substring=true)
            .assertTextContains("仅作上下文插图，不代表视觉证据", substring=true)
        ui.onNodeWithContentDescription("命中关键帧 00:01").assertDoesNotExist()
        ui.runOnIdle { assertEquals(2, calls) }
    }

    @Test fun unavailableIsDifferentFromNetworkFailureAndCanRefresh() {
        ui.setContent { ContextFrameContent("empty", true) { null } }
        ui.waitUntil { ui.onAllNodesWithTag("context_frame_missing").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("context_frame_error").assertDoesNotExist(); ui.onNodeWithText("刷新画面").assertExists()
    }

    @Test fun expiredAccountRejectsTheWholeImageMetadataPublication() {
        ui.setContent { ContextFrameContent("expired", true, publish={error("SESSION_EXPIRED")}) { image() } }
        ui.waitUntil { ui.onAllNodesWithTag("context_frame_error").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("context_frame_1200").assertDoesNotExist(); ui.onNodeWithTag("context_frame_caption_1200").assertDoesNotExist()
    }

    @Test fun changedIdentityRejectsLateCancelledImageAndCaption() {
        var key by mutableStateOf("old"); val old = CompletableDeferred<Unit>(); val next = CompletableDeferred<Unit>()
        ui.setContent { val identity = key; ContextFrameContent(identity, true) {
            withContext(NonCancellable) { if (identity == "old") old.await() else next.await() }
            image(if (identity == "old") 1200 else 2200)
        } }
        try {
            ui.onNodeWithTag("context_frame_loading").assertExists(); ui.runOnIdle { key = "new-account/base/source" }
            old.complete(Unit); ui.waitForIdle(); ui.onNodeWithTag("context_frame_1200").assertDoesNotExist()
            ui.onNodeWithTag("context_frame_caption_1200").assertDoesNotExist(); next.complete(Unit)
            ui.waitUntil { ui.onAllNodesWithTag("context_frame_2200").fetchSemanticsNodes().isNotEmpty() }
        } finally { old.complete(Unit); next.complete(Unit) }
    }

    @Test fun actualFrameTimeAndContextDisclaimerWrapAtLargeFontInDarkTheme() {
        ui.setContent { FragmentsPickerTheme(ThemeMode.DARK) {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,1.5f)) {
                ContextFrameContent("large",true,Modifier.width(320.dp)) { image(3667,"IN_INTERVAL",0) }
            }
        } }
        ui.waitUntil { ui.onAllNodesWithTag("context_frame_caption_3667").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("context_frame_caption_3667").assertTextContains("区间内画面 · 00:03.667",substring=true).assertIsDisplayed()
    }
}
