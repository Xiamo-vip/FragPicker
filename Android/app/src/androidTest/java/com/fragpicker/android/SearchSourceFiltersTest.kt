package com.fragpicker.android

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.core.theme.*
import com.fragpicker.android.feature.search.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class SearchSourceFiltersTest {
    @get:Rule val ui = createComposeRule()
    private val topicId = 4_294_967_299L
    private fun empty() = JSONObject().put("items", JSONArray())
    private fun platforms() = JSONObject("""{"items":[{"code":"BILIBILI","label":"哔哩哔哩"},{"code":"DOUYIN","label":"抖音"},{"code":"OTHER","label":"其他来源"}]}""")
    private fun topic(id: Long, name: String) = JSONObject().put("id", id).put("name", name).put("description", "")
        .put("revision", 1).put("fragmentCount", 1).put("segmentCount", 0)
        .put("createdAt", "2026-10-06T00:00:00").put("updatedAt", "2026-10-06T00:00:00")
    private fun page(vararg rows: JSONObject, next: Long? = null) = JSONObject().put("items", JSONArray(rows.toList())).put("nextBefore", next ?: JSONObject.NULL)
    private suspend fun fixtureRead(path: String) = if (path == "/api/v1/search/platforms") platforms() else page(topic(topicId, "后端学习"))
    private fun render(search: suspend (String, JSONObject) -> JSONObject = { _, _ -> empty() },
                       read: suspend (String) -> JSONObject = { fixtureRead(it) }) {
        ui.setContent { FragmentsPickerTheme(ThemeMode.DARK) { SearchScreen({}, search, "owner-A", read) { Text(it.optString("title")) } } }
    }
    private fun scroll(tag: String) { ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag(tag)) }
    private fun click(tag: String) { scroll(tag); ui.onNodeWithTag(tag).performClick() }
    private fun advanced() {
        scroll("search_filters")
        if (ui.onAllNodes(hasTestTag("search_filters") and hasText("收起筛选")).fetchSemanticsNodes().isEmpty()) click("search_filters")
    }
    private fun open(kind: String) { advanced();click("search_$kind") }
    private fun chooseBoth() {
        open("platform"); ui.onNodeWithTag("source_platform_DOUYIN").performScrollTo().performClick()
        open("topic"); ui.onNodeWithTag("source_topic_$topicId").performScrollTo().performClick()
    }
    private fun submit() = click("search_submit")
    @Test fun platformParserRejectsMalformedOrDuplicateCodesAndLabels() {
        assertEquals(3, readPlatformFilters(platforms()).size)
        for (raw in listOf("""{"items":[]}""", """{"items":[{"code":"douyin","label":"抖音"}]}""",
            """{"items":[{"code":"DOUYIN","label":" "}]}""", """{"items":[{"code":1,"label":"抖音"}]}""",
            """{"items":[{"code":"DOUYIN","label":"抖音"},{"code":"DOUYIN","label":"另一个"}]}""")) {
            assertTrue(runCatching { readPlatformFilters(JSONObject(raw)) }.isFailure)
        }
    }
    @Test fun everyModePreservesBothFiltersIncludingBaselineAndExpandedIntervals() {
        val calls = mutableListOf<Pair<String, JSONObject>>()
        render(search = { path, body -> calls.add(path to JSONObject(body.toString())); empty() })
        chooseBoth(); scroll("search_query");ui.onNodeWithTag("search_query").performTextInput("导数");submit()
        for (mode in listOf("segments", "unified", "visual", "notes", "images", "videos")) click("search_$mode")
        click("search_segments");click("rank_baseline");click("rank_rerank")
        ui.runOnIdle {
            assertTrue(calls.map { it.first }.containsAll(listOf("/api/v1/fragments/search", "/api/v1/search/segments?perVideo=3&mode=HYBRID",
                "/api/v1/search/segments?perVideo=3", "/api/v1/search/unified?perVideo=3", "/api/v1/search/visual?perVideo=3",
                "/api/v1/search/notes?perVideo=3", "/api/v1/search/images?perVideo=3",
                "/api/v1/search/segments?perVideo=3&mode=HYBRID_RERANK")))
            assertTrue(calls.all { it.second.getString("platform") == "DOUYIN" && it.second.get("topicId") == topicId })
        }
    }
    @Test fun clearRemovesBothFieldsAndBlankIntentNeverSilentlyIgnoresSourceFilters() {
        val calls = mutableListOf<JSONObject>()
        render(search = { _, body -> calls.add(JSONObject(body.toString())); empty() })
        chooseBoth();click("search_intent");ui.onNodeWithTag("filter_EXAM").performScrollTo().performClick();ui.onNodeWithTag("filter_apply").performClick()
        scroll("search_intent");ui.onNodeWithTag("search_intent").assertTextContains("准备考试", substring = true);submit()
        ui.onNodeWithTag("search_error").assertTextEquals("组合其他筛选条件时，请输入搜索内容。").assertIsDisplayed();ui.runOnIdle { assertTrue(calls.isEmpty()) }
        advanced();click("search_clear_filters");scroll("search_query");ui.onNodeWithTag("search_query").performTextInput("公式");submit()
        ui.runOnIdle { assertEquals(1, calls.size);assertFalse(calls.single().has("platform"));assertFalse(calls.single().has("topicId"));assertFalse(calls.single().has("intentKind")) }
    }
    @Test fun failedPlatformLoadRetriesAndCancelDoesNotReplaceExistingChoice() {
        var failed = true
        render(read = { path -> if (failed) throw IOException("offline") else fixtureRead(path) })
        open("platform");ui.onNodeWithTag("source_error").assertExists();ui.onNodeWithTag("source_platform_DOUYIN").assertDoesNotExist()
        ui.runOnIdle { failed = false };ui.onNodeWithTag("source_retry").performClick();ui.onNodeWithTag("source_platform_DOUYIN").performClick()
        open("platform");ui.onNodeWithTag("source_platform_DOUYIN").assertIsSelected();ui.onNodeWithTag("source_cancel").performClick()
        scroll("search_source_summary");ui.onNodeWithTag("search_source_summary").assertTextContains("平台：抖音", substring = true)
        open("platform");ui.onNodeWithTag("source_all").performClick();ui.onNodeWithTag("search_source_summary").assertDoesNotExist()
    }
    @Test fun topicsSupportKeysetPagingLiteralSearchEmptyAndRetryWithoutLosingEarlierRows() {
        val paths = mutableListOf<String>();var failMore = true
        render(read = { path ->
            paths.add(path)
            when {
                "keyword=" in path -> page()
                "before=" in path && failMore -> throw IOException("offline")
                "before=" in path -> page(topic(2, "第二页专题"))
                else -> page(topic(topicId, "第一页专题"), next = topicId)
            }
        })
        open("topic");ui.onNodeWithTag("source_list").performScrollToNode(hasTestTag("source_more"));ui.onNodeWithTag("source_more").performClick()
        ui.onNodeWithTag("source_error").assertExists();ui.onNodeWithTag("source_topic_$topicId").assertExists()
        ui.runOnIdle { failMore = false };ui.onNodeWithTag("source_retry").performClick();ui.onNodeWithTag("source_topic_2").performScrollTo().performClick()
        open("topic");ui.onNodeWithTag("source_topic_query").performTextInput("Java.%_");ui.onNodeWithTag("source_topic_search").performClick()
        ui.onNodeWithTag("source_empty").assertExists();ui.onNodeWithTag("source_cancel").performClick()
        scroll("search_source_summary");ui.onNodeWithTag("search_source_summary").assertTextContains("专题：第二页专题", substring = true)
        ui.runOnIdle { assertTrue(paths.any { "before=$topicId" in it });assertTrue(paths.any { "Java%2E" in it && "%25" in it }) }
    }
    @Test fun switchingOwnerCancelsLateCatalogueAndSearchWithoutRestoringOldSelection() {
        val catalog = CompletableDeferred<Unit>();val search = CompletableDeferred<Unit>()
        var owner by mutableStateOf("A");var holdCatalog = false
        ui.setContent { FragmentsPickerTheme(ThemeMode.DARK) {
            SearchScreen({}, { _, _ -> withContext(NonCancellable) { search.await() };JSONObject().put("items", JSONArray().put(JSONObject().put("fragmentId", 1).put("title", "旧账号结果"))) }, owner,
                { path -> if (holdCatalog) withContext(NonCancellable) { catalog.await() };fixtureRead(path) }) { Text(it.getString("title")) }
        } }
        chooseBoth();scroll("search_query");ui.onNodeWithTag("search_query").performTextInput("私有内容");submit()
        ui.runOnIdle { holdCatalog = true };open("platform")
        ui.onNodeWithTag("source_loading").assertExists()
        ui.runOnIdle { owner = "B";catalog.complete(Unit);search.complete(Unit) }
        ui.onNodeWithTag("source_list").assertDoesNotExist();ui.onNodeWithTag("search_source_summary").assertDoesNotExist()
        ui.onNodeWithText("旧账号结果").assertDoesNotExist()
        assertEquals("", ui.onNodeWithTag("search_query").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
    }
    @Test fun expandMoreCarriesTheSameSubmittedScopeAfterDraftChanges() {
        val calls = mutableListOf<JSONObject>()
        render(search = { _, body ->
            calls.add(JSONObject(body.toString()))
            JSONObject().put("items", JSONArray((0..2).map { JSONObject().put("fragmentId", 7).put("title", "片段$it").put("match", JSONObject().put("chunkOrdinal", it)) }))
        })
        chooseBoth();scroll("search_query");ui.onNodeWithTag("search_query").performTextInput("公式");click("search_segments");submit()
        open("platform");ui.onNodeWithTag("source_platform_BILIBILI").performScrollTo().performClick()
        click("search_more")
        ui.runOnIdle { assertEquals(2, calls.size);assertTrue(calls.all { it.getString("platform") == "DOUYIN" && it.getLong("topicId") == topicId }) }
    }
    @Test fun largeFontDarkPickerKeepsAllAndCancelAccessibleAndShowsEmptyTopics() {
        ui.setContent { FragmentsPickerTheme(ThemeMode.DARK) {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.6f)) {
                SearchScreen({}, { _, _ -> empty() }, "large-font", { empty() }) { Text("") }
            }
        } }
        open("topic");ui.onNodeWithTag("source_empty").assertExists()
        ui.onNodeWithTag("source_all").assertIsDisplayed();ui.onNodeWithTag("source_cancel").assertIsDisplayed().performClick()
        ui.onNodeWithTag("source_list").assertDoesNotExist()
    }
}
