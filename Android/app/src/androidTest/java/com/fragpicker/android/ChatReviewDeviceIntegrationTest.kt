package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.review.ChatReviewStore
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.UUID

/** Guarded real HTTP/cloud acceptance. CREATE sends once; STUDY/REPLAY never send a chat question. */
class ChatReviewDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup(){
        val a=InstrumentationRegistry.getArguments();if(a.getString("realBackend")!="true" || a.getString("class")!=javaClass.name)return
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FragPickerApplication
        runBlocking{val u=app.authRepository.restore();val floor=a.getString("coreOwnerFloor")?.toLongOrNull()
            if(u!=null && floor!=null && u.id>=floor && u.username==a.getString("coreUsername") && u.serverInstanceId==a.getString("coreInstance"))app.authRepository.logout()}
    }
    private fun wait(tag:String){ui.waitUntil(60000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    @Test fun actualChatDraftApprovalAndFsrsReviewAreOwnerBoundAndRecoverable(){
        val a=InstrumentationRegistry.getArguments();assumeTrue(a.getString("realBackend")=="true" && a.getString("chatReviewLive")=="true" && a.getString("class")==javaClass.name)
        val phase=requireNotNull(a.getString("reviewPhase"));require(phase in setOf("CREATE","STUDY","REPLAY","NEGATIVE"))
        val run=requireNotNull(a.getString("reviewRun"));require(UUID.fromString(run).toString()==run)
        val port=requireNotNull(a.getString("coreApiPort")).toInt();require(port in 1024..65535 && BuildConfig.API_BASE_URL.trimEnd('/')=="http://10.0.2.2:$port")
        val video=requireNotNull(a.getString("coreFragment")).toLong();val start=requireNotNull(a.getString("reviewStart")).toLong();val end=requireNotNull(a.getString("reviewEnd")).toLong()
        require(video>0 && start>=0 && end>start)
        val question="请根据我收藏的视频ID${video}在${start}至${end}毫秒这段的语音转写内容，生成一道问答复习题草稿，暂不保存为卡片，等我核对后再确认；只使用该段原文，不用通用知识补全。"
        ui.waitUntil(60000){ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isNotEmpty() || ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        if(ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isEmpty()){
            ui.onNodeWithTag("login_username").performTextInput(requireNotNull(a.getString("coreUsername")))
            ui.onNodeWithTag("login_password").performTextInput(requireNotNull(a.getString("corePassword")))
            ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("nav_HOME")
        }
        val app=ui.activity.application as FragPickerApplication;val user=runBlocking{app.authRepository.restore()!!}
        assertEquals(a.getString("coreUsername"),user.username);assertEquals(a.getString("coreInstance"),user.serverInstanceId);assertTrue(user.id>=a.getString("coreOwnerFloor")!!.toLong())
        val api=JsonApi(app.authRepository,user.id);fun get(path:String)=runBlocking{api.request("GET",path)}
        val file=File(app.filesDir,"chat-review-live-$run.json");var proof=JSONObject()
        fun save(){file.writeText(proof.toString(),Charsets.UTF_8)}
        fun screenshot(name:String){val bitmap=requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            File(app.filesDir,name).outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}
        ui.onNodeWithTag("nav_CHAT").performClick();wait("chat_send")
        if(phase=="CREATE"){
            check(!file.exists()){ "Already armed; read existing result, never resend CREATE" }
            assertEquals(0,get("/api/v1/reviews/cards?limit=20").getJSONArray("items").length())
            val sessions=get("/api/v1/chat/sessions?limit=20").getJSONArray("items");assertTrue(sessions.length()<20)
            val before=JSONArray();for(i in 0 until sessions.length())before.put(sessions.getJSONObject(i).getLong("sessionId"))
            ui.onNodeWithContentDescription("新对话").performClick()
            proof=JSONObject().put("owner",user.id).put("instance",user.serverInstanceId).put("base",api.baseUrl).put("question",question).put("before",before).put("armed",true)
                .put("video",video).put("startMs",start).put("endMs",end);save()
            ui.onNodeWithTag("chat_question").performTextInput(question);ui.onNodeWithTag("chat_send").performClick()
        }else{
            check(file.exists()){ "No original receipt; cannot send another question" };proof=JSONObject(file.readText(Charsets.UTF_8))
            assertEquals(user.id,proof.getLong("owner"));assertEquals(user.serverInstanceId,proof.getString("instance"));assertEquals(api.baseUrl,proof.getString("base"));assertEquals(question,proof.getString("question"))
        }
        val old=proof.getJSONArray("before").let{v->(0 until v.length()).map{v.getLong(it)}.toSet()};var saved:JSONObject?=null;var session=0L;var nextPoll=0L
        ui.waitUntil(180000){val now=android.os.SystemClock.elapsedRealtime();if(now<nextPoll)false else{
            nextPoll=now+1000;val sessions=get("/api/v1/chat/sessions?limit=20").getJSONArray("items")
            for(i in 0 until sessions.length()){val id=sessions.getJSONObject(i).getLong("sessionId");if(id in old)continue
                val turns=get("/api/v1/chat/sessions/$id/messages?limit=20").getJSONArray("items")
                for(j in 0 until turns.length())if(turns.getJSONObject(j).optString("question")==question){saved=turns.getJSONObject(j);session=id}}
            saved?.optString("state") in setOf("COMPLETED","FAILED")}}
        val turn=requireNotNull(saved);val turnId=turn.getLong("turnId");proof.put("sessionId",session).put("turnId",turnId);save()
        File(app.filesDir,"chat-review-live-turn-$run.json").writeText(turn.toString(),Charsets.UTF_8)
        assertEquals("COMPLETED",turn.getString("state"));assertTrue(turn.getInt("toolCalls") in 1..3);assertTrue(turn.getInt("modelRounds") in 2..4);assertTrue(turn.getBoolean("reviewQuestionsAvailable"));assertEquals(0,turn.getJSONArray("cards").length())
        val path="/api/v1/chat/sessions/$session/messages/$turnId/review-questions"
        fun drafts():JSONObject=get(path).also{assertEquals("CURRENT",it.getString("status"));assertEquals(video,it.getLong("fragmentId"));assertEquals(start,it.getLong("startMs"));assertEquals(end,it.getLong("endMs"));assertEquals(if(phase=="NEGATIVE")0 else 1,it.getJSONArray("items").length());assertEquals("NOT_ASSESSED",it.getString("semanticSupport"))}
        var draft=drafts();val candidate=if(phase=="NEGATIVE")JSONObject() else draft.getJSONArray("items").getJSONObject(0).getJSONObject("draft")
        if(phase!="NEGATIVE"){assertEquals("QUESTION_ANSWER",candidate.getString("kind"));assertTrue(candidate.getJSONObject("source").getString("text").contains(candidate.getString("quote")))}
        File(app.filesDir,"chat-review-live-drafts-$run.json").writeText(draft.toString(),Charsets.UTF_8)
        if(phase!="CREATE"){
            if(ui.onAllNodesWithTag("chat_confirm").fetchSemanticsNodes().isNotEmpty())ui.onNodeWithTag("chat_confirm").performClick()
            ui.waitUntil(60000){ui.onAllNodes(hasTestTag("chat_send") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription("历史对话").performClick();wait("session_$session");ui.onNodeWithTag("session_$session").performClick()
        }
        val entry="chat_review_open_$turnId";ui.onNodeWithTag("chat_messages").performScrollToNode(hasTestTag(entry));ui.onNodeWithTag(entry).performClick();wait("chat_review_play")
        if(phase=="NEGATIVE"){
            ui.onNodeWithTag("chat_review_empty").performScrollTo().assertIsDisplayed();ui.onNodeWithTag("chat_review_edit_0").assertDoesNotExist()
            assertEquals(0,get("/api/v1/reviews/cards?limit=20").getJSONArray("items").length())
            proof.put("status","EMPTY_VISIBLE");save();screenshot("chat-review-live-NEGATIVE.png")
        }else if(phase=="CREATE"){
            ui.onNodeWithTag("chat_review_edit_0").performScrollTo().assertIsEnabled()
            assertEquals(0,get("/api/v1/reviews/cards?limit=20").getJSONArray("items").length());assertTrue(draft.getJSONArray("items").getJSONObject(0).isNull("approvedCardId"))
            proof.put("status","DRAFT_VISIBLE");save();screenshot("chat-review-live-CREATE.png")
        }else{
            var approved=draft.getJSONArray("items").getJSONObject(0).optLong("approvedCardId",0)
            if(phase=="STUDY" && approved==0L){
                val store=ChatReviewStore(app,user.id,api.baseUrl);val pending=store.read()
                if(pending!=null){assertEquals(session,pending.session);assertEquals(turnId,pending.turn);ui.onNodeWithTag("chat_review_retry").performScrollTo().performClick()}
                else{
                    check(!proof.optBoolean("approvalArmed")){ "Uncertain approval has no journal: inspect server; never create another request" }
                    val edited=candidate.getString("question")+"（原文核对）";proof.put("editedQuestion",edited).put("approvalArmed",true);save()
                    ui.onNodeWithTag("chat_review_edit_0").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").assertIsNotEnabled()
                    ui.onNodeWithTag("generation_edit_question").performTextReplacement(edited)
                    ui.onNodeWithTag("generation_approve_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").performClick()
                }
                wait("chat_review_saved_0");draft=drafts();approved=draft.getJSONArray("items").getJSONObject(0).getLong("approvedCardId")
                assertNull(store.read())
            }else assertTrue("REPLAY requires an already approved card",approved>0)
            val card=get("/api/v1/reviews/cards/$approved").getJSONObject("card")
            assertEquals(proof.getString("editedQuestion"),card.getString("question"));assertEquals(candidate.getString("answer"),card.getString("answer"));assertEquals(video,card.getLong("fragmentId"))
            assertEquals(turnId,card.getJSONObject("content").getLong("chatTurnId"));assertTrue(card.getJSONObject("content").isNull("generationJobId"));assertEquals(1,get("/api/v1/reviews/cards?limit=20").getJSONArray("items").length())
            proof.put("cardId",approved).put("segmentId",card.getLong("segmentId"));save()
            if(phase=="STUDY"){
                // Real activity recreation rereads the saved approval, not a second chat/model call.
                ui.activityRule.scenario.recreate();wait("chat_review_saved_0");ui.onNodeWithTag("chat_review_edit_0").assertDoesNotExist()
                val memory=get("/api/v1/reviews/cards/$approved/state")
                if(memory.getInt("reviewCount")==0){
                    assertEquals("NEW",memory.getString("state"));ui.onNodeWithTag("chat_review_study").performScrollTo().performClick();wait("review_question")
                    ui.onNodeWithTag("review_question").assertTextEquals(proof.getString("editedQuestion"));ui.onNodeWithTag("review_rate_GOOD").assertDoesNotExist()
                    proof.put("ratingArmed",true);save();ui.onNodeWithTag("review_reveal").performScrollTo().performClick();ui.onNodeWithTag("review_answer").assertTextEquals(candidate.getString("answer"))
                    ui.onNodeWithTag("review_rate_GOOD").performScrollTo().performClick();wait("review_receipt")
                }
            }
            val state=get("/api/v1/reviews/cards/$approved/state");assertEquals(1,state.getInt("reviewCount"));assertEquals("MODEL_ESTIMATE_NOT_MASTERY",state.getString("interpretation"))
            val events=get("/api/v1/reviews/cards/$approved/events").getJSONArray("items");assertEquals(1,events.length());assertEquals("GOOD",events.getJSONObject(0).getString("rating"))
            proof.put("event",events.getJSONObject(0)).put("memory",state).put("status","REVIEW_SAVED");save();screenshot("chat-review-live-$phase.png")
        }
        val marker="REAL_CHAT_REVIEW_OK phase=$phase status="+proof.getString("status")+" rounds="+turn.getInt("modelRounds")+" tools="+turn.getInt("toolCalls")
        InstrumentationRegistry.getInstrumentation().sendStatus(0,android.os.Bundle().apply{putString("chatReviewEvidence",marker)})
    }
}
