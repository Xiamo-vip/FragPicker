package com.fragpicker.android

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.theme.*
import com.fragpicker.android.feature.search.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Real Compose interactions with controlled service responses; NOT real backend/model acceptance. */
class SearchRerankTest {
    @get:Rule val ui = createComposeRule()
    private val model = "Xenova/bge-reranker-base:cbd4c47f870c4bb77534e06b8853de9c6e958b82:int8:v1"
    private fun rows(count: Int = 1) = JSONArray((0 until count).map { i ->
        JSONObject().put("fragmentId", 7).put("title", "资源关闭")
            .put("match", JSONObject().put("sourceKind", "TRANSCRIPT").put("chunkOrdinal", i)
                .put("startMs", 1000 + i * 2000).put("endMs", 2000 + i * 2000).put("text", "原始证据$i"))
    })
    private fun response(state: String, reason: String? = null, count: Int = 1) = JSONObject()
        .put("items", rows(count)).put("ranking", JSONObject().put("state", state)
            .put("candidates", if (state == "DISABLED" || state == "EMPTY") 0 else count)
            .put("model", if (state == "APPLIED") model else JSONObject.NULL).put("reason", reason ?: JSONObject.NULL))
    private fun render(search: suspend (String, JSONObject) -> JSONObject) {
        ui.setContent { FragmentsPickerTheme(ThemeMode.DARK) { SearchScreen({}, search) { Text(it.getJSONObject("match").getString("text")) } } }
    }
    private fun scroll(tag: String) = ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag(tag))
    private fun click(tag: String) { scroll(tag); ui.onNodeWithTag(tag).performScrollTo().performClick() }
    private fun setupQuery(text: String = "如何关闭文件") {
        click("search_segments"); click("rank_rerank"); scroll("search_query")
        ui.onNodeWithTag("search_query").performTextInput(text)
    }
    private fun status(part: String) {
        scroll("search_ranking_status")
        ui.onNodeWithTag("search_ranking_status").assertTextContains(part, substring = true).assertIsDisplayed()
    }
    private fun screenshot(name: String) {
        val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
        File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, name).outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @Test fun parserDoesNotInferSuccessFromChipScoresOrMalformedStatus() {
        assertFalse(searchRankingMessage(JSONObject().put("items", rows())).contains("已应用"))
        for (bad in listOf(JSONObject(), JSONObject().put("state", "unknown"),
            JSONObject().put("state", "APPLIED").put("candidates", 1),
            JSONObject().put("state", "APPLIED").put("candidates", 17).put("model", model),
            JSONObject().put("state", "APPLIED").put("candidates", "1").put("model", model),
            JSONObject().put("state", "APPLIED").put("candidates", 1.0).put("model", model),
            JSONObject().put("state", "APPLIED").put("candidates", 1).put("model", "private\npath")))
            assertFalse(searchRankingMessage(JSONObject().put("ranking", bad)).contains("已应用"))
        assertTrue(searchRankingMessage(response("APPLIED")).contains("已应用"))
        assertFalse(searchRankingMessage(response("FALLBACK", "private-key")).contains("private-key"))
        assertTrue(searchRankingMessage(response("EMPTY")).contains("没有可重排序"))
        assertTrue(searchRankingMessage(response("NOT_REQUESTED")).contains("未执行"))
    }
    @Test fun explicitRerankKeepsSubmittedFiltersAndExpansionThenReturnsToOldModes() {
        val calls = mutableListOf<Pair<String, JSONObject>>()
        render { path, body -> calls.add(path to body); response("APPLIED", count = 3) }
        setupQuery(); click("search_filters"); scroll("search_author")
        ui.onNodeWithTag("search_author").performTextInput("张老师");click("search_submit")
        status("已应用");screenshot("rerank-applied-component.png")
        scroll("search_query");ui.onNodeWithTag("search_query").performTextReplacement("未提交草稿")
        click("search_more");status("已应用")
        ui.runOnIdle {
            assertEquals(2, calls.size)
            assertEquals("/api/v1/search/segments?perVideo=3&mode=HYBRID_RERANK", calls[0].first)
            assertEquals("/api/v1/search/segments?perVideo=10&mode=HYBRID_RERANK", calls[1].first)
            calls.forEach { assertEquals("如何关闭文件", it.second.getString("query"));assertEquals("张老师", it.second.getString("author")) }
        }
        click("rank_hybrid");ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
        ui.runOnIdle { assertEquals(2, calls.size) }
        click("search_submit");click("rank_baseline")
        ui.runOnIdle {
            assertEquals("/api/v1/search/segments?perVideo=3&mode=HYBRID",calls[2].first)
            assertEquals("/api/v1/search/segments?perVideo=3",calls[3].first)
            assertEquals("未提交草稿",calls[3].second.getString("query"))
        }
    }
    @Test fun disabledFallbackMissingAndUnknownStatesNeverClaimModelSuccessOrHideResults() {
        render { _, body -> when (body.getString("query")) {
            "缺失" -> JSONObject().put("items", rows())
            "超时" -> response("FALLBACK", "TIMEOUT")
            "未知" -> response("unexpected")
            else -> response("DISABLED")
        } }
        setupQuery("关闭");click("search_submit");status("尚未开启")
        scroll("search_query");ui.onNodeWithTag("search_query").performTextReplacement("超时");click("search_submit")
        status("超时，已保留");screenshot("rerank-fallback-component.png")
        scroll("search_ranking_status");ui.onNodeWithTag("search_ranking_status").assertTextContains("已保留混合检索结果", substring = true)
        ui.onNodeWithTag("search_list").performScrollToNode(hasText("原始证据0"));ui.onNodeWithText("原始证据0").assertExists()
        for (query in listOf("缺失", "未知")) {
            scroll("search_query");ui.onNodeWithTag("search_query").performTextReplacement(query);click("search_submit")
            status("未确认");ui.onNodeWithTag("search_ranking_status").assertTextContains("核对", substring = true)
        }
    }
    @Test fun oldServerRejectionIsNotShownAsEmptyOrAutomaticRerankSuccess() {
        render { _, body -> throw AuthApiFailure(if (body.getString("query") == "四百") 400 else 404, "INVALID_REQUEST") }
        setupQuery("四百");click("search_submit")
        ui.onNodeWithTag("search_error").assertTextContains("未被服务接受", substring = true)
        scroll("search_query");ui.onNodeWithTag("search_query").performTextReplacement("四零四");click("search_submit")
        ui.onNodeWithTag("search_error").assertTextContains("不支持本地重排序", substring = true)
        ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
    }
    @Test fun cancelledLateResponseCannotRestoreOldRerankStatusOrEvidence() {
        val entered = CompletableDeferred<Unit>();val release = CompletableDeferred<Unit>()
        render { path, _ -> if (path.endsWith("HYBRID_RERANK")) {
            entered.complete(Unit);withContext(NonCancellable) { release.await();response("APPLIED") }
        } else JSONObject().put("items", JSONArray()) }
        setupQuery();click("search_submit");ui.waitUntil(10000) { entered.isCompleted }
        click("rank_hybrid");ui.runOnIdle { release.complete(Unit) };ui.waitForIdle()
        ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
        ui.onNodeWithText("原始证据0").assertDoesNotExist()
        scroll("rank_hybrid");ui.onNodeWithTag("rank_hybrid").assertIsSelected()
    }
    @Test fun rerankChoiceDoesNotChangeUnifiedImagesNotesVideoOrIntentRoutes() {
        val paths = mutableListOf<String>()
        render { path, _ -> paths.add(path);response("APPLIED") }
        setupQuery();click("search_submit");status("已应用")
        for ((tag, path) in listOf("search_unified" to "/api/v1/search/unified?perVideo=3",
            "search_notes" to "/api/v1/search/notes?perVideo=3", "search_visual" to "/api/v1/search/visual?perVideo=3",
            "search_images" to "/api/v1/search/images?perVideo=3", "search_videos" to "/api/v1/fragments/search")) {
            click(tag);ui.waitForIdle();ui.runOnIdle { assertEquals(path, paths.last()) }
            ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
        }
        scroll("search_query");ui.onNodeWithTag("search_query").performTextReplacement("")
        click("search_intent");ui.onNodeWithTag("filter_NONE").performScrollTo().performClick()
        ui.onNodeWithTag("filter_apply").performClick();click("search_submit")
        ui.runOnIdle { assertEquals("/api/v1/collection-intents?limit=20&kind=NONE", paths.last()) }
        ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
    }
    @Test fun switchingOwnerClearsSavedModeQueryResultsAndStatus() {
        var owner by mutableStateOf("owner-A")
        ui.setContent { FragmentsPickerTheme(ThemeMode.DARK) {
            SearchScreen({}, { _, _ -> response("APPLIED") }, owner, null) { Text("owner-evidence") }
        } }
        setupQuery();click("search_submit");status("已应用")
        ui.runOnIdle { owner="owner-B" };ui.waitForIdle()
        scroll("search_query")
        ui.onNodeWithTag("search_query").assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
        ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
        scroll("search_videos");ui.onNodeWithTag("search_videos").assertIsSelected()
        click("search_segments");ui.onNodeWithTag("rank_hybrid").assertIsSelected()
        ui.onNodeWithTag("rank_rerank").assertIsNotSelected()
    }
    @Test fun largeFontDarkModeKeepsChoiceAndConfirmedStatusAccessible() {
        ui.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,1.6f)) {
                FragmentsPickerTheme(ThemeMode.DARK) { SearchScreen({}, { _, _ -> response("DISABLED") }) { Text("结果") } }
            }
        }
        setupQuery();click("search_submit");status("尚未开启")
        scroll("rank_rerank");ui.onNodeWithTag("rank_rerank").assertIsDisplayed().assertIsSelected()
    }
}
