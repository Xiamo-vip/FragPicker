package com.fragpicker.android

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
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

/** Actual Compose device interactions with controlled callbacks, not a real model/backend test. */
class SearchUnifiedRerankTest {
    @get:Rule val ui=createComposeRule()
    private val model="Xenova/bge-reranker-base:cbd4c47f870c4bb77534e06b8853de9c6e958b82:int8:v1"
    private val policy="TEXT_SLOTS_VISUAL_ANCHORED"
    private fun match(kind: String, text: String, at: Long=1000) = JSONObject()
        .put("sourceKind",kind).put("chunkOrdinal",0).put("startMs",at)
        .put("endMs",if(kind=="TRANSCRIPT" || kind=="USER_NOTE") at+1000 else JSONObject.NULL).put("text",text)
    private fun row(id: Long, at: Long=1000, text: String="原文$id") = JSONObject()
        .put("fragmentId",id).put("title","资料$id").put("videoMediaPath","/api/v1/fragments/$id/media/VIDEO")
        .put("score",if(id==2L) .01 else .1).put("rerankScore",if(id==2L) .9 else .1)
        .put("match",match("TRANSCRIPT",text,at)).put("evidence",JSONArray().put(
            JSONObject().put("channel","HYBRID").put("match",match("TRANSCRIPT",text,at))))
    private fun response(state: String="APPLIED", rows: JSONArray=JSONArray().put(row(2))) = JSONObject()
        .put("items",rows).put("policy",policy).put("ranking",JSONObject().put("state",state)
            .put("model",if(state=="APPLIED") model else JSONObject.NULL).put("candidates",if(state=="APPLIED") 1 else 0))
    private fun render(search: suspend (String,JSONObject)->JSONObject) {
        ui.setContent { FragmentsPickerTheme(ThemeMode.DARK) { SearchScreen({},search) {
            val m=it.getJSONObject("match")
            Text("${it.getLong("fragmentId")}:${m.getLong("startMs")}:${m.opt("endMs")}:${m.getString("text")}:${it.opt("segmentId")}",
                Modifier.testTag("evidence_${it.getLong("fragmentId")}_${m.getLong("startMs")}"))
        } } }
    }
    private fun scroll(tag: String) {ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag(tag))}
    private fun click(tag: String) {
        // Dismiss the IME as a user would before scrolling a long form; retain input focus
        // until the application action explicitly clears it (asserted in the expansion test).
        val activity=ui.runOnIdle {
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).single()
        }
        ui.runOnIdle {
            (activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(activity.window.decorView.windowToken,0)
        }
        ui.waitUntil(5000) {ui.runOnIdle {
            val insets=androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)
            insets!=null && !insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
        }}
        scroll(tag);ui.onNodeWithTag(tag).performScrollTo().performClick()
    }
    private fun setup(query: String="关闭文件") {
        click("search_unified");click("rank_unified_rerank");scroll("search_query")
        ui.onNodeWithTag("search_query").performTextInput(query)
    }
    private fun status(text: String) {
        // Expansion briefly removes results while loading. Never assert against a recycled lazy node.
        ui.waitUntil(10000) {runCatching {
            scroll("search_ranking_status")
            ui.onNodeWithTag("search_ranking_status").assertTextContains(text,substring=true).assertIsDisplayed()
        }.isSuccess}
    }
    private fun query(text: String) {scroll("search_query");ui.onNodeWithTag("search_query").performTextReplacement(text);click("search_submit")}
    private fun screenshot(name: String) {
        val bitmap=ui.onRoot().captureToImage().asAndroidBitmap()
        File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir,name).outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
    }
    @Test fun unifiedSuccessRequiresKnownPolicyAndValidMetadataRatherThanScores() {
        assertTrue(searchRankingMessage(response(),true).contains("已应用"))
        for(value in listOf<Any>(JSONObject.NULL,"",17,"RRF","UNKNOWN_POLICY")) {
            assertFalse(searchRankingMessage(response().put("policy",value),true).contains("已应用"))
        }
        for(value in listOf<Any>(0,17,1.0,"1",JSONObject.NULL)) {
            val r=response();r.getJSONObject("ranking").put("candidates",value)
            assertFalse(searchRankingMessage(r,true).contains("已应用"))
        }
        assertTrue(searchRankingMessage(response("NO_TEXT_EVIDENCE"),true).contains("未调用文本重排序"))
        assertFalse(searchRankingMessage(response("NO_TEXT_EVIDENCE")).contains("已应用"))
        assertFalse(searchRankingMessage(JSONObject().put("items",JSONArray().put(row(2))),true).contains("已应用"))
    }
    @Test fun defaultFusionThenExplicitRerankAndExpansionKeepSubmittedAuthorPlatformAndBigintTopic() {
        val calls=mutableListOf<Pair<String,JSONObject>>()
        val topic=4_294_967_299L
        ui.setContent { FragmentsPickerTheme(ThemeMode.DARK) {
            SearchScreen({}, { path,body -> calls.add(path to JSONObject(body.toString()))
                response(rows=JSONArray().put(row(2,1000)).put(row(2,4000)).put(row(2,7000))) },"owner-A",
                { path -> if(path=="/api/v1/search/platforms") JSONObject("""{"items":[{"code":"DOUYIN","label":"抖音"}]}""")
                    else JSONObject().put("items",JSONArray().put(JSONObject().put("id",topic).put("name","后端学习")
                        .put("description","").put("revision",1).put("fragmentCount",1).put("segmentCount",0)
                        .put("createdAt","2026-10-06T00:00:00").put("updatedAt","2026-10-06T00:00:00"))) }) { Text(it.getJSONObject("match").getString("text")) }
        } }
        click("search_unified");scroll("rank_unified_rrf");ui.onNodeWithTag("rank_unified_rrf").assertIsSelected()
        scroll("search_query");ui.onNodeWithTag("search_query").performTextInput("关闭文件")
        click("search_filters");click("search_platform");ui.onNodeWithTag("source_platform_DOUYIN").performScrollTo().performClick()
        click("search_topic");ui.onNodeWithTag("source_topic_$topic").performScrollTo().performClick()
        scroll("search_author");ui.onNodeWithTag("search_author").performTextInput("张老师")
        click("search_submit")
        ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
        click("rank_unified_rerank");status("已应用")
        scroll("search_query");ui.onNodeWithTag("search_query").performTextReplacement("未提交草稿")
        ui.onNodeWithTag("search_query").assertIsFocused()
        click("search_more");status("已应用")
        scroll("search_query");ui.onNodeWithTag("search_query").assertIsNotFocused()
        ui.runOnIdle {
            assertEquals(listOf("/api/v1/search/unified?perVideo=3","/api/v1/search/unified?perVideo=3&mode=LOCAL_RERANK",
                "/api/v1/search/unified?perVideo=10&mode=LOCAL_RERANK"),calls.map{it.first})
            calls.forEach {assertEquals("关闭文件",it.second.getString("query"));assertEquals("张老师",it.second.getString("author"))
                assertEquals("DOUYIN",it.second.getString("platform"));assertEquals(topic,it.second.getLong("topicId"))}
        }
        click("rank_unified_rrf");ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
        ui.runOnIdle {assertEquals(3,calls.size)} // Mode changes must not submit edited draft.
    }
    @Test fun serverOrderAndEachSourceIntervalSurviveRerankAndPartialChannels() {
        val first=row(2).put("evidence",JSONArray()
            .put(JSONObject().put("channel","HYBRID").put("match",match("TRANSCRIPT","真实原文")))
            .put(JSONObject().put("channel","NOTES").put("segmentId",4_294_967_300L).put("match",match("USER_NOTE","个人笔记")))
            .put(JSONObject().put("channel","SCREEN").put("match",match("OCR","代码截图")))
            .put(JSONObject().put("channel","IMAGES").put("match",match("IMAGE_SIMILARITY","相似画面 · 请回看原片核对"))))
        val originalMatch=first.getJSONObject("match").toString()
        render {_,_->response(rows=JSONArray().put(first).put(row(1))).put("unavailable",JSONObject().put("IMAGES","SEARCH_BUSY"))}
        setup();click("search_submit");status("有文字的候选")
        ui.onNodeWithText("相似画面检索暂不可用",substring=true).assertExists()
        scroll("evidence_2_1000");ui.onNodeWithTag("evidence_2_1000").assertTextContains("真实原文",substring=true)
        screenshot("unified-rerank-applied-component.png")
        for((label,expected) in listOf("我的笔记" to "2:1000:2000:个人笔记:4294967300","画面文字" to "2:1000:null:代码截图:null",
            "相似画面" to "2:1000:null:相似画面 · 请回看原片核对:null")) {
            ui.onNode(hasText(label) and hasAnyAncestor(hasTestTag("unified_2_1000"))).performScrollTo().performClick()
            ui.onNodeWithTag("evidence_2_1000").assertTextEquals(expected)
        }
        scroll("evidence_1_1000")
        val firstTop=ui.onNodeWithTag("evidence_2_1000").fetchSemanticsNode().positionInRoot.y
        val secondTop=ui.onNodeWithTag("evidence_1_1000").fetchSemanticsNode().positionInRoot.y
        assertTrue(firstTop<secondTop) // Deliberately lower original RRF score stays first.
        ui.runOnIdle {assertEquals(originalMatch,first.getJSONObject("match").toString())}
    }
    @Test fun visualOnlyDisabledFallbackAndMissingPolicyDoNotClaimTextInference() {
        render {_,body-> when(body.getString("query")) {
            "纯图片" -> response("NO_TEXT_EVIDENCE",JSONArray().put(row(3).put("match",match("IMAGE_SIMILARITY","相似画面 · 请回看原片核对"))
                .put("evidence",JSONArray().put(JSONObject().put("channel","IMAGES").put("match",match("IMAGE_SIMILARITY","相似画面 · 请回看原片核对"))))))
            "超时" -> response("FALLBACK").also{it.getJSONObject("ranking").put("reason","TIMEOUT")}
            "旧策略" -> response().put("policy","RRF")
            "缺失" -> JSONObject().put("items",JSONArray().put(row(2)))
            else -> response("DISABLED")
        } }
        setup("纯图片");click("search_submit");status("未调用文本重排序")
        scroll("evidence_3_1000");screenshot("unified-rerank-visual-component.png")
        query("超时");status("已保留融合检索结果")
        query("关闭");status("尚未开启")
        query("旧策略");status("状态不完整")
        query("缺失");status("未确认")
    }
    @Test fun lateUnifiedModelResponseCannotReplaceNewFusionResultsOrStatus() {
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        render {path,_->if(path.endsWith("LOCAL_RERANK")) {entered.complete(Unit);withContext(NonCancellable){release.await();response()}}
            else response("NOT_REQUESTED",JSONArray())}
        setup();click("search_submit");ui.waitUntil(10000){entered.isCompleted}
        click("rank_unified_rrf");ui.runOnIdle{release.complete(Unit)};ui.waitForIdle()
        ui.onNodeWithTag("search_ranking_status").assertDoesNotExist();ui.onNodeWithTag("evidence_2_1000").assertDoesNotExist()
        scroll("rank_unified_rrf");ui.onNodeWithTag("rank_unified_rrf").assertIsSelected()
    }
    @Test fun accountSwitchClearsUnifiedChoiceQueryAndEvidence() {
        var owner by mutableStateOf("A")
        ui.setContent {FragmentsPickerTheme(ThemeMode.DARK){SearchScreen({}, {_,_->response()},owner,null){Text("旧账号证据")}}}
        setup();click("search_submit");status("已应用")
        ui.runOnIdle{owner="B"};ui.waitForIdle()
        scroll("search_query");ui.onNodeWithTag("search_query").assert(SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText,androidx.compose.ui.text.AnnotatedString("")))
        ui.onNodeWithTag("search_ranking_status").assertDoesNotExist();ui.onNodeWithText("旧账号证据").assertDoesNotExist()
        click("search_unified");ui.onNodeWithTag("rank_unified_rrf").assertIsSelected()
        ui.onNodeWithTag("rank_unified_rerank").assertIsNotSelected()
    }
    @Test fun unifiedAndSegmentChoicesAreIndependentAndOtherRoutesRemainUnchanged() {
        val paths=mutableListOf<String>();render {p,_->paths.add(p);response()}
        setup();click("search_submit");status("已应用")
        click("search_segments");scroll("rank_hybrid");ui.onNodeWithTag("rank_hybrid").assertIsSelected()
        ui.runOnIdle {assertEquals("/api/v1/search/segments?perVideo=3&mode=HYBRID",paths.last())}
        click("rank_rerank");click("search_unified");status("已应用")
        click("rank_unified_rrf");click("search_segments");status("已应用")
        ui.runOnIdle {assertEquals("/api/v1/search/segments?perVideo=3&mode=HYBRID_RERANK",paths.last())}
        for((tag,path) in listOf("notes" to "/api/v1/search/notes?perVideo=3","images" to "/api/v1/search/images?perVideo=3",
            "visual" to "/api/v1/search/visual?perVideo=3","videos" to "/api/v1/fragments/search")) {
            click("search_$tag");ui.runOnIdle{assertEquals(path,paths.last())};ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
        }
    }
    @Test fun largeFontDarkModeShowsCorrectOldServerErrorsAndKeepsFusionControlReachable() {
        ui.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,1.6f)) {FragmentsPickerTheme(ThemeMode.DARK){
                SearchScreen({}, {_,body->throw AuthApiFailure(if(body.getString("query")=="四百")400 else 404,"INVALID_REQUEST")}) {Text("不应出现")}
            }}
        }
        setup("四百");click("search_submit")
        ui.onNodeWithTag("search_error").assertTextContains("切换到「融合检索」",substring=true)
        query("四零四");ui.onNodeWithTag("search_error").assertTextContains("不支持本地重排序",substring=true)
        ui.onNodeWithTag("search_ranking_status").assertDoesNotExist()
        scroll("rank_unified_rrf");ui.onNodeWithTag("rank_unified_rrf").assertIsDisplayed();click("rank_unified_rrf")
        ui.onNodeWithTag("rank_unified_rrf").assertIsSelected()
    }
}
