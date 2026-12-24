package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.UUID

/** One explicitly admitted natural-language cloud question; REPLAY never sends a question. */
class LearningProgressDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup() {
        val args=InstrumentationRegistry.getArguments()
        if(args.getString("realBackend")!="true" || args.getString("class")!=javaClass.name)return
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FragPickerApplication
        runBlocking {
            val user=app.authRepository.restore();val floor=args.getString("coreOwnerFloor")?.toLongOrNull()
            if(user!=null && floor!=null && user.id>=floor && user.username==args.getString("coreUsername") && user.serverInstanceId==args.getString("coreInstance"))app.authRepository.logout()
        }
    }
    fun wait(tag:String){ui.waitUntil(60000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    @Test fun realProgressQuestionMatchesReadOnlyFactsAndHistoryRemainsVisibleOfflineFromModel() {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend")=="true" && args.getString("progressLive")=="true" && args.getString("class")==javaClass.name)
        val port=requireNotNull(args.getString("coreApiPort")).toInt();require(port in 1024..65535)
        require(BuildConfig.API_BASE_URL.trimEnd('/')=="http://10.0.2.2:$port")
        val run=requireNotNull(args.getString("progressRun"));require(UUID.fromString(run).toString()==run)
        val phase=requireNotNull(args.getString("progressPhase"));require(phase in setOf("CREATE","REPLAY"))
        val username=requireNotNull(args.getString("coreUsername"))
        ui.waitUntil(60000){ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isNotEmpty() || ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        if(ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isEmpty()) {
            ui.onNodeWithTag("login_username").performTextInput(username)
            ui.onNodeWithTag("login_password").performTextInput(requireNotNull(args.getString("corePassword")))
            ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("nav_HOME")
        }
        val app=ui.activity.application as FragPickerApplication;val user=runBlocking{app.authRepository.restore()!!}
        assertEquals(username,user.username);assertEquals(args.getString("coreInstance"),user.serverInstanceId)
        assertTrue(user.id>=requireNotNull(args.getString("coreOwnerFloor")).toLong())
        val api=JsonApi(app.authRepository,user.id);fun get(path:String)=runBlocking{api.request("GET",path)}
        val question="我本周收藏了多少条视频、复习了几次？现在有多少待复习卡？请查询我的实时学习进度，不生成或更改任何资料。仅返回一行JSON，四个字段collectedVideos、reviewEvents、dueNow、masteryAssessed；最后一个字段表示是否有客观掌握评估依据，不要把复习评分当成掌握程度。不要创建或读取已生成的周期报告。"
        val file=File(app.filesDir,"progress-chat-$run.json");var receipt:JSONObject
        ui.onNodeWithTag("nav_CHAT").performClick();wait("chat_send")
        if(phase=="CREATE") {
            check(!file.exists()){ "A question was already armed; REPLAY is required" }
            val facts=get("/api/v1/reports/facts?period=WEEK");val due=get("/api/v1/reviews/due?limit=50")
            assertTrue("This acceptance fixture must have a complete bounded queue",due.isNull("nextAfterId"))
            val expected=JSONObject().put("collectedVideos",facts.getJSONObject("counts").getLong("collectedVideos"))
                .put("reviewEvents",facts.getJSONObject("counts").getLong("reviewEvents"))
                .put("dueNow",due.getJSONArray("items").length()).put("masteryAssessed",false)
            val sessions=get("/api/v1/chat/sessions?limit=20").getJSONArray("items");assertTrue(sessions.length()<20)
            val before=JSONArray();for(i in 0 until sessions.length())before.put(sessions.getJSONObject(i).getLong("sessionId"))
            ui.onNodeWithContentDescription("新对话").performClick()
            receipt=JSONObject().put("owner",user.id).put("base",api.baseUrl).put("instance",user.serverInstanceId)
                .put("question",question).put("before",before).put("expected",expected)
                .put("periodStart",facts.getString("startDate")).put("factsObservedAt",facts.getString("observedAt")).put("armed",true)
            file.writeText(receipt.toString(),Charsets.UTF_8) // Before the sole send; never implicitly resubmit.
            ui.onNodeWithTag("chat_question").performTextInput(question);ui.onNodeWithTag("chat_send").performClick()
        } else {
            check(file.exists()){ "REPLAY has no armed receipt; it cannot send" };receipt=JSONObject(file.readText(Charsets.UTF_8))
            assertEquals(user.id,receipt.getLong("owner"));assertEquals(api.baseUrl,receipt.getString("base"))
            assertEquals(user.serverInstanceId,receipt.getString("instance"));assertEquals(question,receipt.getString("question"))
        }
        val before=receipt.getJSONArray("before");val old=(0 until before.length()).map{before.getLong(it)}.toSet()
        var saved:JSONObject?=null;var session=0L;var nextPoll=0L
        ui.waitUntil(180000) {
            val now=android.os.SystemClock.elapsedRealtime()
            if(now<nextPoll)false else {
                nextPoll=now+1000;val sessions=get("/api/v1/chat/sessions?limit=20").getJSONArray("items")
                for(i in 0 until sessions.length()) {
                    val id=sessions.getJSONObject(i).getLong("sessionId");if(id in old)continue
                    val turns=get("/api/v1/chat/sessions/$id/messages?limit=20").getJSONArray("items")
                    for(j in 0 until turns.length())if(turns.getJSONObject(j).optString("question")==question){saved=turns.getJSONObject(j);session=id}
                }
                saved?.optString("state") in setOf("COMPLETED","FAILED")
            }
        }
        val turn=requireNotNull(saved);receipt.put("sessionId",session).put("turnId",turn.getLong("turnId"))
        file.writeText(receipt.toString(),Charsets.UTF_8)
        File(app.filesDir,"progress-chat-result.json").writeText(turn.toString(),Charsets.UTF_8)
        assertEquals("COMPLETED",turn.getString("state"));assertEquals(1,turn.getInt("toolCalls"));assertEquals(2,turn.getInt("modelRounds"))
        assertEquals(0,turn.getJSONArray("cards").length())
        val answer=turn.getString("answer");var body=answer.trim()
        if(body.startsWith("```"))body=body.substringAfter('\n').substringBeforeLast("```").trim()
        val parsed=JSONObject(body);assertEquals(setOf("collectedVideos","reviewEvents","dueNow","masteryAssessed"),parsed.keys().asSequence().toSet())
        val expected=receipt.getJSONObject("expected")
        for(key in listOf("collectedVideos","reviewEvents","dueNow")) {
            assertTrue("Counts must be JSON integers",parsed.get(key) is Int || parsed.get(key) is Long)
            assertEquals(expected.getLong(key),parsed.getLong(key))
        }
        assertEquals(false,parsed.get("masteryAssessed"))
        if(phase=="REPLAY") {
            if(ui.onAllNodesWithTag("chat_confirm").fetchSemanticsNodes().isNotEmpty())ui.onNodeWithTag("chat_confirm").performClick()
            ui.waitUntil(60000){ui.onAllNodes(hasTestTag("chat_send") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription("历史对话").performClick();wait("session_$session");ui.onNodeWithTag("session_$session").performClick()
            assertEquals(receipt.getString("answer"),answer)
        }
        ui.waitUntil(60000){ui.onAllNodes(hasTestTag("chat_send") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        val tag="chat_answer_${turn.getLong("turnId")}"
        ui.onNodeWithTag("chat_messages").performScrollToNode(hasTestTag(tag));ui.onNodeWithTag(tag).assertIsDisplayed().assertTextContains(body,substring=true)
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        fun rendered(view:android.view.View):Boolean {
            if(view is android.widget.TextView && view.tag=="fragpicker_markdown" && view.isShown && view.text.toString().contains(body))return true
            if(view is android.view.ViewGroup)for(i in 0 until view.childCount)if(rendered(view.getChildAt(i)))return true
            return false
        }
        ui.waitUntil(60000){var visible=false;instrumentation.runOnMainSync{visible=rendered(ui.activity.window.decorView)};visible}
        ui.waitUntil(10000){instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()==app.packageName}
        val bitmap=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(app.filesDir,"progress-chat-$phase.png").outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()
        receipt.put("answer",answer).put("status","VERIFIED_VISIBLE_PROGRESS");file.writeText(receipt.toString(),Charsets.UTF_8)
        val marker="REAL_LEARNING_PROGRESS_CHAT_OK phase=$phase rounds=2 toolCalls=1 cards=0 numbers=MATCH visible=true"
        println(marker);instrumentation.sendStatus(0,android.os.Bundle().apply{putString("learningProgressEvidence",marker)})
    }
}
