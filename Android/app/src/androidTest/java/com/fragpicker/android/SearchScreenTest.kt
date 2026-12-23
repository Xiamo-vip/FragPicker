package com.fragpicker.android

import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.search.SearchScreen
import com.fragpicker.android.core.ui.videoMatch
import com.fragpicker.android.core.theme.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SearchScreenTest {
    @get:Rule val ui = createComposeRule()

    @androidx.compose.runtime.Composable
    private fun FixtureSearch(
        search: suspend (String, JSONObject) -> List<JSONObject>,
        result: @androidx.compose.runtime.Composable (JSONObject) -> Unit
    ) {
        SearchScreen({}, { path, body ->
            JSONObject().put("items", org.json.JSONArray(search(path, body)))
        }, result)
    }

    @Test fun unifiedSwitchesEvidenceWithoutChangingOtherIntervalsAndReportsPartialSearch() {
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.LIGHT) {
                SearchScreen({}, { path, body ->
                    assertEquals("/api/v1/search/unified?perVideo=3", path)
                    if (body.getString("query") == "空") {
                        JSONObject("""{"items":[],"unavailable":{"HYBRID":"SEARCH_INDEX_INVALID"}}""")
                    } else JSONObject("""{
                        "unavailable":{"IMAGES":"IMAGE_SEARCH_DISABLED"},
                        "items":[{"fragmentId":42,"videoMediaPath":"/video","match":{"startMs":0},"evidence":[
                            {"segmentId":42,"match":{"sourceKind":"USER_NOTE","startMs":0,"endMs":900,"text":"公式"}},
                            {"match":{"sourceKind":"OCR","startMs":0,"text":"SUM"}}]},
                            {"fragmentId":42,"videoMediaPath":"/video","match":{"startMs":900},"evidence":[
                            {"match":{"sourceKind":"TRANSCRIPT","startMs":900,"endMs":2000,"text":"求和"}}]}]
                    }""")
                }) { Text(it.videoMatch().let { t -> "${t.startMs}:${t.endMs}:${t.highlightText}" }) }
            }
        }
        ui.onNodeWithTag("search_unified").performClick()
        ui.onNodeWithTag("search_query").performTextInput("公式")
        ui.onNodeWithTag("search_submit").performClick()
        ui.onNodeWithText("相似画面检索未开启", substring = true).assertExists()
        ui.onNodeWithText("0:900:我的笔记：公式").assertExists()
        ui.onNodeWithTag("search_list").performScrollToNode(hasText("900:2000:求和"))
        ui.onNode(hasText("画面文字") and hasAnyAncestor(hasTestTag("unified_42_0")))
            .performScrollTo().performClick()
        ui.onNodeWithText("0:null:SUM").assertExists()
        ui.onNodeWithText("900:2000:求和").assertExists()
        ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("search_query"))
        ui.onNodeWithTag("search_query").performTextReplacement("空")
        ui.onNodeWithTag("search_submit").performClick()
        ui.onNodeWithText("混合检索暂不可用", substring = true).assertExists()
        ui.onNodeWithText("可用来源中暂无匹配结果。").assertExists()
        ui.onNodeWithText("0:null:SUM").assertDoesNotExist()
    }

    @Test fun imageSearchPreservesFramePointAndDistinguishesDisabledFromNoMatch() {
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.LIGHT) {
                FixtureSearch({ path, body ->
                    assertEquals("/api/v1/search/images?perVideo=3", path)
                    when (body.getString("query")) {
                        "暂停" -> throw com.fragpicker.android.core.auth.AuthApiFailure(503, "IMAGE_SEARCH_DISABLED")
                        "蓝色" -> listOf(JSONObject().put("fragmentId", 5).put("videoMediaPath", "/video")
                            .put("match", JSONObject().put("sourceKind", "IMAGE_SIMILARITY")
                                .put("startMs", 0).put("text", "相似画面")))
                        else -> emptyList()
                    }
                }) { Text(it.videoMatch().let { t -> "${t.startMs}:${t.endMs}:${t.highlightText}" }) }
            }
        }
        ui.onNodeWithTag("search_images").performScrollTo().performClick()
        fun search(text: String) {
            ui.onNodeWithTag("search_query").performTextReplacement(text)
            ui.onNodeWithTag("search_submit").performClick()
        }
        search("蓝色")
        ui.onNodeWithText("0:null:相似画面").assertExists()
        search("空")
        ui.onNodeWithText("没有找到相似画面", substring = true).assertExists()
        search("暂停")
        ui.onNodeWithText("尚未开启画面语义搜索", substring = true).assertExists()
        ui.onNodeWithText("没有找到相似画面", substring = true).assertDoesNotExist()
    }

    @Test fun notesKeepIntervalAndDoNotLeakIntoOtherModes() {
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.DARK) {
                FixtureSearch({ path, request ->
                    if (path == "/api/v1/search/notes?perVideo=3" && request.getString("query") == "切线") {
                        listOf(JSONObject().put("fragmentId", 7).put("segmentId", 4000000000L)
                            .put("videoMediaPath", "/video")
                            .put("match", JSONObject().put("sourceKind", "USER_NOTE").put("startMs", 0)
                                .put("endMs", 1250).put("text", "复习切线")))
                    } else emptyList()
                }) { Text(it.videoMatch().let { t -> "${t.startMs}:${t.endMs}:${t.highlightText}" }) }
            }
        }
        ui.onNodeWithTag("search_notes").performScrollTo().performClick()
        ui.onNodeWithTag("search_query").performTextInput("切线")
        ui.onNodeWithTag("search_submit").performClick()
        ui.onNodeWithText("0:1250:我的笔记：复习切线").assertExists()
        ui.onNodeWithTag("search_videos").performClick()
        ui.onNodeWithText("0:1250:我的笔记：复习切线").assertDoesNotExist()
        ui.onNodeWithTag("search_query").performTextReplacement("不存在")
        ui.onNodeWithTag("search_submit").performClick()
        ui.onNodeWithTag("search_notes").performClick()
        ui.onNodeWithText("没有找到匹配的时间笔记", substring = true).assertExists()
    }

    @Test fun screenTextIsIndependentOfTranscriptAndRetainsZeroTime() {
        val paths = mutableListOf<String>()
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.DARK) {
                FixtureSearch({ path, request ->
                    paths.add(path)
                    assertEquals("SUM", request.getString("query"))
                    if (path.contains("/visual")) listOf(JSONObject().put("fragmentId", 7)
                        .put("videoMediaPath", "/video")
                        .put("match", JSONObject().put("sourceKind", "OCR").put("startMs", 0)
                            .put("text", "SUM(A1:A2)").put("chunkOrdinal", 0))) else emptyList()
                }) { Text(it.videoMatch().let { target -> "${target.startMs}:${target.highlightText}" }) }
            }
        }
        ui.onNodeWithTag("search_visual").performClick()
        ui.onNodeWithTag("search_query").performTextInput("SUM")
        ui.onNodeWithTag("search_submit").performClick()
        ui.onNodeWithText("0:SUM(A1:A2)").assertExists()
        ui.onNodeWithTag("search_segments").performClick()
        ui.onNodeWithText("0:SUM(A1:A2)").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf("/api/v1/search/visual?perVideo=3", "/api/v1/search/segments?perVideo=3&mode=HYBRID"), paths) }
    }

    @Test fun expandsSeveralMatchesForOneVideoAndReturnsToVideoMode() {
        val paths = mutableListOf<String>()
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.LIGHT) {
                FixtureSearch({ path, request ->
                    assertEquals("导数", request.getString("query"))
                    paths.add(path)
                    val count = when (path) {
                        "/api/v1/search/segments?perVideo=3&mode=HYBRID" -> 3
                        "/api/v1/search/segments?perVideo=10&mode=HYBRID" -> 4
                        "/api/v1/fragments/search" -> 1
                        else -> error(path)
                    }
                    List(count) { JSONObject().put("fragmentId", 42).put("match", JSONObject().put("chunkOrdinal", it)) }
                }) { Text("证据" + it.getJSONObject("match").getInt("chunkOrdinal")) }
            }
        }
        ui.onNodeWithTag("search_query").performTextInput("导数")
        ui.onNodeWithTag("search_segments").performClick()
        ui.onNodeWithTag("search_submit").performClick()
        ui.onNodeWithText("1 条视频 · 3 个片段").assertExists()
        ui.onNodeWithTag("search_more").performClick()
        ui.onNodeWithText("1 条视频 · 4 个片段").assertExists()
        ui.onNodeWithText("证据3").assertExists()
        ui.onNodeWithTag("search_videos").performClick()
        ui.onNodeWithText("最相关的 1 条视频", substring = true).assertExists()
        ui.runOnIdle { assertEquals(3, paths.size) }
    }

    @Test fun hybridKeepsFiltersAndCanSwitchToBaselineWithoutSendingDrafts() {
        val paths = mutableListOf<String>()
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.DARK) {
                FixtureSearch({ path, body ->
                    paths.add(path)
                    assertEquals("导数", body.getString("query"))
                    assertEquals("张老师", body.getString("author"))
                    if (path.endsWith("HYBRID")) {
                        throw com.fragpicker.android.core.auth.AuthApiFailure(503, "SEARCH_INDEX_CHANGED")
                    }
                    listOf(JSONObject().put("fragmentId", 7).put("videoMediaPath", "/video")
                        .put("match", JSONObject().put("sourceKind", "TRANSCRIPT")
                            .put("startMs", 3000).put("endMs", 5000).put("text", "切线")))
                }) { Text(it.videoMatch().let { target -> "${target.startMs}:${target.endMs}" }) }
            }
        }
        fun tap(tag: String) = ui.onNodeWithTag(tag).performScrollTo().performClick()
        tap("search_segments")
        ui.onNodeWithTag("rank_hybrid").assertIsSelected()
        ui.onNodeWithTag("search_query").performTextInput("导数")
        tap("search_filters")
        ui.onNodeWithTag("search_author").performScrollTo().performTextInput("张老师")
        tap("search_submit")
        ui.onNodeWithText("知识库刚刚更新", substring = true).assertExists()
        tap("rank_baseline")
        ui.onNodeWithText("3000:5000").assertExists()
        ui.onNodeWithText("知识库刚刚更新", substring = true).assertDoesNotExist()
        ui.onNodeWithTag("search_query").performTextReplacement("积分")
        tap("rank_hybrid")
        ui.onNodeWithText("3000:5000").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf("/api/v1/search/segments?perVideo=3&mode=HYBRID",
                "/api/v1/search/segments?perVideo=3"), paths)
        }
    }

    @Test fun intentBrowsingPaginatesAndCustomTextIsEncodedOnlyForGet() {
        val calls = mutableListOf<Pair<String, JSONObject>>()
        ui.setContent {
            SearchScreen({}, { path, body ->
                calls.add(path to body)
                val id = if ("before=42" in path) 12 else 42
                JSONObject().put("items", org.json.JSONArray().put(JSONObject().put("fragmentId", id)))
                    .apply { if (id == 42) put("nextBefore", 42) }
            }) { Text("收藏 " + it.getLong("fragmentId")) }
        }
        fun tap(tag: String) = ui.onNodeWithTag(tag).performScrollTo().performClick()
        tap("search_intent")
        tap("filter_CUSTOM")
        ui.onNodeWithTag("filter_label").performScrollTo().performTextInput("字".repeat(81))
        ui.onNodeWithTag("filter_apply").assertIsNotEnabled()
        ui.onNodeWithTag("filter_label").performTextReplacement(" 期末%_&.. ")
        ui.onNodeWithTag("filter_apply").performClick()
        tap("search_submit")
        ui.onNodeWithText("收藏 42").assertExists()
        ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("intent_more"))
        tap("intent_more")
        ui.onNodeWithTag("search_list").performScrollToNode(hasText("收藏 12"))
        ui.onNodeWithTag("intent_more").assertDoesNotExist()
        ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("search_query"))
        ui.onNodeWithTag("search_query").performTextInput("函数")
        tap("search_submit")
        ui.waitForIdle()
        assertEquals(3, calls.size)
        assertEquals("/api/v1/collection-intents?limit=20&kind=CUSTOM&keyword=%E6%9C%9F%E6%9C%AB%25_%26%2E%2E", calls.first().first)
        assertEquals(calls.first().first + "&before=42", calls[1].first)
        assertEquals("/api/v1/fragments/search", calls.last().first)
        assertEquals("期末%_&..", calls.last().second.getString("intentKeyword"))
        tap("search_intent")
        tap("filter_NONE")
        ui.onNodeWithTag("filter_apply").performClick()
        tap("search_submit")
        ui.waitForIdle()
        assertEquals("NONE", calls.last().second.getString("intentKind"))
        assertFalse(calls.last().second.has("intentKeyword"))
        tap("search_intent")
        tap("filter_all")
        ui.onNodeWithTag("filter_apply").performClick()
        tap("search_submit")
        ui.waitForIdle()
        assertFalse(calls.last().second.has("intentKind"))
    }

    @Test fun validatesFiltersThenShowsResultsAndEmptyState() {
        val requests = mutableListOf<JSONObject>()
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.LIGHT) {
                FixtureSearch({ path, request ->
                    assertEquals("/api/v1/fragments/search", path)
                    requests.add(request)
                    if (requests.size == 1) listOf(JSONObject().put("fragmentId", 17).put("title", "导数")) else emptyList()
                }) { Text(it.getString("title")) }
            }
        }
        fun node(tag: String): SemanticsNodeInteraction {
            ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag(tag))
            return ui.onNodeWithTag(tag).performScrollTo()
        }
        fun tap(tag: String) = node(tag).performClick()
        tap("search_submit")
        ui.onNodeWithText("请输入想找的知识。").assertExists()
        ui.onNodeWithTag("search_query").performTextInput("变化率")
        tap("search_filters")
        node("search_keyword").performTextInput("数学")
        node("search_from").performTextInput("2026-02-30")
        tap("search_submit")
        ui.runOnIdle { assertTrue(requests.isEmpty()) }
        node("search_from").performTextReplacement("2026-02-28")
        tap("search_submit")
        ui.onNodeWithText("导数").assertExists()
        ui.runOnIdle {
            val body = requests.single()
            assertEquals("变化率", body.getString("query"))
            assertEquals("数学", body.getString("keyword"))
            assertEquals("2026-02-28", body.getString("fromDate"))
            assertFalse(body.has("toDate"))
        }
        tap("search_submit")
        ui.onNodeWithText("未找到相关视频", substring = true).assertExists()
        ui.onNodeWithText("导数").assertDoesNotExist()
    }
}

class SearchDeviceIntegrationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @org.junit.After fun cleanup() = cleanupRealSession()

    @Test fun searchesIndexedTranscriptWithoutChatService() {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("realBackend") == "true" && args.getString("knowledgeFixture") == "true")
        fun waitFor(matcher: SemanticsMatcher) = ui.waitUntil(60_000) {
            ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
        waitFor(hasTestTag("login_username") and isEnabled())
        ui.onNodeWithTag("login_username").performTextInput("android_fixture")
        ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!")
        ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        waitFor(hasTestTag("home_search"))
        ui.onNodeWithTag("home_search").performClick()
        ui.onNodeWithTag("search_query").performTextInput("导数")
        ui.onNodeWithTag("search_segments").performClick()
        ui.onNodeWithTag("search_submit").performClick()
        waitFor(hasText("1 条视频 · ", substring = true))
        ui.onNodeWithTag("search_list").performScrollToNode(hasText("导数与瞬时变化率课程"))
        ui.onNodeWithText("其他人的秘密数学课程").assertDoesNotExist()
        ui.onNodeWithTag("search_list").performScrollToNode(hasText("播放片段", substring = true))
        ui.onAllNodesWithText("播放片段", substring = true).onFirst().performClick()
        waitFor(hasTestTag("detail_page"))
        waitFor(hasText("导数与瞬时变化率课程"))
        waitFor(hasText("收藏意图 · 未设置"))
        ui.onNodeWithTag("intent_edit").performScrollTo().performClick()
        ui.onNodeWithTag("intent_EXAM").performScrollTo().performClick()
        ui.onNodeWithTag("intent_save").performClick()
        waitFor(hasText("收藏意图 · 准备考试"))
        ui.onNodeWithTag("detail_page").performScrollToNode(hasText("命中片段", substring = true))
        fun tap(tag: String) = ui.onNodeWithTag(tag).performScrollTo().performClick()
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("detail_tab_3"))
        tap("detail_tab_3")
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("new_segment"))
        waitFor(hasTestTag("new_segment") and isEnabled())
        tap("new_segment")
        ui.onNodeWithTag("segment_start").performTextReplacement("0")
        ui.onNodeWithTag("segment_end").performTextReplacement("1.25")
        ui.onNodeWithTag("segment_note").performTextInput("学习切线")
        ui.onNodeWithTag("segment_submit").performClick()
        waitFor(hasText("学习切线") and !hasSetTextAction())
        tap("edit_note")
        ui.onNodeWithTag("segment_note").performTextReplacement("回顾导数")
        ui.onNodeWithTag("segment_submit").performClick()
        waitFor(hasText("回顾导数") and !hasSetTextAction())
        ui.onNodeWithContentDescription("返回").performClick()
        waitFor(hasText("1 条视频 · ", substring = true))
        ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("search_segments"))
        ui.onNodeWithTag("search_segments").assertIsSelected()
        ui.onNodeWithTag("rank_hybrid").assertIsSelected()
        tap("rank_baseline")
        waitFor(hasText("1 条视频 · ", substring = true))
        ui.onNodeWithTag("rank_baseline").assertIsSelected()
        ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("search_query"))
        ui.onNodeWithTag("search_query").performTextClearance()
        tap("search_intent")
        tap("filter_EXAM")
        ui.onNodeWithTag("filter_apply").performClick()
        tap("search_submit")
        waitFor(hasTestTag("intent_hit"))
        ui.onNodeWithTag("intent_hit").assertTextContains("导数与瞬时变化率课程")
        ui.onNodeWithTag("search_query").performTextInput("导数")
        tap("search_notes")
        tap("search_submit")
        waitFor(hasText("1 条视频 · 1 条笔记"))
        ui.onNodeWithTag("search_list").performScrollToNode(hasText("我的笔记：回顾导数"))
        ui.onNodeWithTag("search_list").performScrollToNode(hasText("播放片段", substring = true))
        ui.onNodeWithText("播放片段", substring = true).performClick()
        waitFor(hasTestTag("detail_page"))
        waitFor(hasText("收藏意图 · 准备考试"))
        tap("intent_edit")
        tap("intent_NONE")
        ui.onNodeWithTag("intent_save").performClick()
        waitFor(hasText("收藏意图 · 未设置"))
        ui.onNodeWithTag("detail_page").performScrollToNode(hasText("我的笔记：回顾导数"))
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("detail_tab_3"))
        tap("detail_tab_3")
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("delete_note"))
        tap("delete_note")
        ui.onNodeWithTag("confirm_delete_note").performClick()
        waitFor(hasText("还没有笔记", substring = true))
        ui.onNodeWithContentDescription("返回").performClick()
        waitFor(hasText("没有找到匹配的时间笔记", substring = true))
        ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("search_notes"))
        ui.onNodeWithTag("search_notes").assertIsSelected()
        ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("search_intent"))
        tap("search_intent")
        tap("filter_all")
        ui.onNodeWithTag("filter_apply").performClick()
        tap("search_visual")
        tap("search_submit")
        waitFor(hasText("1 条视频 · 1 个画面"))
        ui.onNodeWithTag("search_list").performScrollToNode(hasText("画面原文：导数公式"))
        ui.onNodeWithText("播放片段 · 00:02").performScrollTo().performClick()
        waitFor(hasTestTag("detail_page"))
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("detail_tab_4"))
        tap("detail_tab_4")
        waitFor(hasText("已识别画面文字"))
        if (args.getString("captionFixture") == "true") {
            ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("cue_KEY_POINT_1000"))
            ui.onNodeWithTag("cue_KEY_POINT_1000").assertTextEquals("通过切线斜率理解导数")
            ui.onNodeWithTag("cue_TRANSCRIPT_1000").assertTextContains("瞬时变化率", substring = true)
            ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("caption_text_1000"))
            ui.onNodeWithTag("caption_text_1000").assertTextContains("blue", substring = true)
            ui.onNodeWithText("画面描述 · 模型推断").assertExists()
            tap("caption_model_1000")
            ui.onNodeWithText("smolvlm-256m-instruct:", substring = true).assertExists()
        }
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("frame_jump_2000"))
        ui.onNodeWithTag("cue_KEY_POINT_2000").assertTextEquals("用差商极限求导")
        tap("frame_jump_2000")
        if (args.getString("clipFixture") == "true") {
            ui.onNodeWithContentDescription("返回").performClick()
            waitFor(hasTestTag("search_list"))
            ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("search_query"))
            ui.onNodeWithTag("search_query").performTextReplacement("蓝色的正方形")
            tap("search_unified")
            tap("search_submit")
            waitFor(hasText("个时间点", substring = true))
            ui.onNodeWithTag("search_list").performScrollToNode(hasText("相似画面"))
            ui.onNodeWithText("相似画面").assertExists()
            ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("search_images"))
            tap("search_images")
            tap("search_submit")
            waitFor(hasText("1 条视频 · 1 个相似画面"))
            ui.onNodeWithTag("search_list").performScrollToNode(hasText("播放片段 · 00:01"))
            ui.onNodeWithText("播放片段 · 00:01").performClick()
            waitFor(hasTestTag("detail_page"))
            ui.onNodeWithTag("detail_page").performScrollToNode(hasText("命中片段 · 00:01"))
            ui.onNodeWithText("相似画面 · 请回看原片核对").assertExists()
        }
    }
}
