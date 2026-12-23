package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.UUID

/** Real existing video/model indices. Temporary explicitly-created topics are deleted in finally. */
class SearchSourceDeviceIntegrationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @After fun cleanup() = cleanupRealSession()
    private fun wait(tag: String) { ui.waitUntil(90000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() } }
    private fun scroll(tag: String) { ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag(tag)) }
    private fun click(tag: String) {
        scroll(tag)
        val node = ui.onNodeWithTag(tag).performScrollTo()
        // A composed lazy item may still be beneath the floating glass navigation bar.
        repeat(5) {
            val list = ui.onNodeWithTag("search_list")
            val viewport = list.fetchSemanticsNode().boundsInRoot
            // The app intentionally removes its navigation bar while the IME is visible.
            val glass = ui.onAllNodesWithTag("liquid_tabs").fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            val bounds = node.fetchSemanticsNode().boundsInRoot
            val bottom = minOf(viewport.bottom, glass?.top ?: viewport.bottom) - 16f
            val top = viewport.top + 16f
            val delta = when { bounds.bottom > bottom -> bounds.bottom - bottom + 24f; bounds.top < top -> bounds.top - top - 24f; else -> 0f }
            if (delta != 0f) list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, delta) }
        }
        val action = node.fetchSemanticsNode().boundsInRoot
        val viewport = ui.onNodeWithTag("search_list").fetchSemanticsNode().boundsInRoot
        val glass = ui.onAllNodesWithTag("liquid_tabs").fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        assertTrue(action.bottom < minOf(viewport.bottom, glass?.top ?: viewport.bottom))
        assertTrue(action.top >= viewport.top)
        node.performClick()
    }
    private fun screenshot(name: String) {
        val i = InstrumentationRegistry.getInstrumentation()
        val app = ui.activity.application
        assertEquals(app.packageName, i.uiAutomation.rootInActiveWindow?.packageName?.toString())
        val bitmap = requireNotNull(i.uiAutomation.takeScreenshot())
        File(app.filesDir, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) };bitmap.recycle()
    }
    @Test fun realPlatformAndTopicFiltersReachAllSearchModesAndCanBeCleared() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend") == "true" && args.getString("sourceFiltersLive") == "true" && args.getString("class") == javaClass.name)
        val port = requireNotNull(args.getString("coreApiPort")).toInt()
        require(BuildConfig.API_BASE_URL.trimEnd('/') == "http://10.0.2.2:$port")
        val video = requireNotNull(args.getString("coreFragment")).toLong();val username = requireNotNull(args.getString("coreUsername"))
        ui.waitUntil(90000) { ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isNotEmpty() || ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        if (ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isEmpty()) {
            ui.onNodeWithTag("login_username").performTextInput(username);ui.onNodeWithTag("login_password").performTextInput(requireNotNull(args.getString("corePassword")))
            ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("nav_HOME")
        }
        val app = ui.activity.application as FragPickerApplication;val user = runBlocking { app.authRepository.restore()!! }
        assertEquals(username, user.username);assertEquals(args.getString("coreInstance"), user.serverInstanceId)
        assertTrue(user.id >= requireNotNull(args.getString("coreOwnerFloor")).toLong())
        val api = JsonApi(app.authRepository, user.id)
        fun call(method: String, path: String, body: JSONObject? = null) = runBlocking { api.request(method, path, body) }
        assertEquals(25, runBlocking { api.getArray("/api/v1/search/platforms") }.length())
        val created = mutableListOf<Long>()
        val run = UUID.randomUUID().toString().take(8)
        fun create(name: String): Long {
            val row = call("POST", "/api/v1/topics", JSONObject().put("requestKey", UUID.randomUUID().toString()).put("name", name).put("description", "设备筛选验收临时专题"))
            return row.getLong("id").also { created.add(it) }
        }
        try {
            val selected = create("验收有资料-$run");val empty = create("验收空专题-$run")
            val current = call("GET", "/api/v1/topics/$selected")
            call("PUT", "/api/v1/topics/$selected/fragments/$video", JSONObject().put("revision", current.getLong("revision")))
            val transcript = call("GET", "/api/v1/fragments/$video/transcript?limit=20").getJSONArray("items")
            val speech = (0 until transcript.length()).map { transcript.getJSONObject(it).getString("text") }.first { it.length in 8..200 }.take(80)
            val frames = call("GET", "/api/v1/visual/$video?limit=20").getJSONArray("frames")
            val screen = (0 until frames.length()).mapNotNull { frames.getJSONObject(it).optString("ocrText").takeIf { t -> t.length >= 4 } }.first().lineSequence().first { it.length >= 4 }.take(12)
            ui.onNodeWithTag("nav_HOME").performClick();wait("home_search");ui.onNodeWithTag("home_search").performClick();wait("search_query")
            fun open(kind: String) {
                scroll("search_filters")
                if (ui.onAllNodes(hasTestTag("search_filters") and hasText("收起筛选")).fetchSemanticsNodes().isEmpty()) click("search_filters")
                click("search_$kind")
            }
            fun platform(code: String) { open("platform");wait("source_platform_$code");ui.onNodeWithTag("source_list").performScrollToNode(hasTestTag("source_platform_$code"));ui.onNodeWithTag("source_platform_$code").performClick() }
            fun topic(id: Long) { open("topic");wait("source_topic_$id");ui.onNodeWithTag("source_topic_$id").performScrollTo().performClick() }
            fun search(query: String, mode: String, expected: String) {
                scroll("search_query");ui.onNodeWithTag("search_query").performTextReplacement(query);click("search_$mode");click("search_submit")
                ui.waitUntil(120000) { runCatching { ui.onNodeWithTag("search_list").performScrollToNode(hasText(expected, substring = true));true }.getOrDefault(false) }
                ui.onNodeWithText(expected, substring = true).assertExists()
            }
            platform("DOUYIN");topic(selected)
            search(speech, "videos", "最相关的 1 条视频")
            scroll("search_source_summary");ui.onNodeWithTag("search_source_summary").assertTextContains("平台：抖音", substring = true).assertTextContains("专题：验收有资料-$run", substring = true)
            screenshot("search-source-matching.png")
            search(speech, "segments", "1 条视频 · ")
            click("rank_baseline");ui.waitUntil(90000) { runCatching { ui.onNodeWithTag("search_list").performScrollToNode(hasText("1 条视频 · ", substring = true));true }.getOrDefault(false) }
            search(screen, "visual", "1 条视频 · ")
            search(speech, "notes", "没有找到匹配的时间笔记")
            val image = "一名戴白色发带的长发女性和一名黑色上衣男性，上下分屏"
            search(image, "images", "1 条视频 · ");search(image, "unified", "1 条视频 · ")
            platform("BILIBILI");search(speech, "videos", "未找到相关视频")
            screenshot("search-source-mismatch.png")
            platform("DOUYIN");topic(empty);search(speech, "videos", "未找到相关视频")
            click("search_filters");click("search_clear_filters");click("search_submit")
            ui.waitUntil(90000) { runCatching { ui.onNodeWithTag("search_list").performScrollToNode(hasText("最相关的 1 条视频", substring = true));true }.getOrDefault(false) }
            ui.onNodeWithTag("search_source_summary").assertDoesNotExist();screenshot("search-source-cleared.png")
            val proof = JSONObject().put("fragmentId", video).put("platform", "DOUYIN").put("topicId", selected).put("emptyTopicId", empty).put("modes", 7).put("newCloudQuestions", 0)
            File(app.filesDir, "search-source-result.json").writeText(proof.toString())
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("sourceFilterEvidence", "REAL_SOURCE_FILTER_UI_OK modes=7 platform=DOUYIN topic=OWNED mismatch=EMPTY emptyTopic=EMPTY clear=RESTORED") })
        } finally {
            for (id in created.asReversed()) {
                val row = call("GET", "/api/v1/topics/$id")
                call("DELETE", "/api/v1/topics/$id?expectedRevision=${row.getLong("revision")}")
            }
        }
    }
}
