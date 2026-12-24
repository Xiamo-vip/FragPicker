package com.fragpicker.android

import android.view.View
import android.view.ViewGroup
import android.widget.VideoView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.UUID

/** One explicitly paid real question, then read-only replay of its persisted result. Never submits a video. */
class VisualChatDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup() {
        val args=InstrumentationRegistry.getArguments()
        if(args.getString("realBackend")!="true" || args.getString("class")!=javaClass.name)return
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FragPickerApplication
        runBlocking {
            val user=app.authRepository.restore()
            val floor=args.getString("coreOwnerFloor")?.toLongOrNull()
            if(user!=null && floor!=null && user.id>=floor && user.username==args.getString("coreUsername") && user.serverInstanceId==args.getString("coreInstance"))app.authRepository.logout()
        }
    }
    fun wait(tag:String){ui.waitUntil(60000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    @Test fun realVisualChatPersistsCandidateAndReplaysActualPrivateOssFrame() {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend")=="true" && args.getString("chatLive")=="true" && args.getString("class")==javaClass.name)
        val port=requireNotNull(args.getString("coreApiPort")).toInt();require(port in 1024..65535)
        require(BuildConfig.API_BASE_URL.trimEnd('/')=="http://10.0.2.2:$port")
        val run=requireNotNull(args.getString("visualRun"));require(UUID.fromString(run).toString()==run)
        val mode=requireNotNull(args.getString("visualPhase"));require(mode in setOf("CREATE","REPLAY"))
        val unified=args.getString("unifiedKnowledge")=="true"
        val prefix=if(unified)"unified-chat" else "visual-chat"
        val video=requireNotNull(args.getString("coreFragment")).toLong();val username=requireNotNull(args.getString("coreUsername"))
        ui.waitUntil(60000){ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isNotEmpty() || ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        if(ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isEmpty()){
            ui.onNodeWithTag("login_username").performTextInput(username);ui.onNodeWithTag("login_password").performTextInput(requireNotNull(args.getString("corePassword")))
            ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("nav_HOME")
        }
        val app=ui.activity.application as FragPickerApplication;val user=runBlocking{app.authRepository.restore()!!}
        assertEquals(username,user.username);assertEquals(args.getString("coreInstance"),user.serverInstanceId);assertTrue(user.id>=requireNotNull(args.getString("coreOwnerFloor")).toLong())
        val api=JsonApi(app.authRepository,user.id);fun get(path:String)=runBlocking{api.request("GET",path)}
        val content=get("/api/v1/fragments/$video/content");assertEquals("READY",content.getString("status"))
        val duration=content.getJSONObject("knowledge").getLong("durationMs")
        val question=if(unified)"请调用 findKnowledgeSegments，retrievalMode 使用 UNIFIED_RERANK，查找我收藏视频中的面部练习相关片段。只列出工具返回的候选播放时间与citation，区分语音依据和相似画面候选，不复述语音或歌词，不评价健康效果。" else "请找我收藏视频里一名戴白色发带的长发女性和一名黑色上衣男性上下分屏的画面，仅根据画面检索结果给出候选时间点，不要用语音转写猜测。"
        val file=File(app.filesDir,"$prefix-$run.json")
        var receipt:JSONObject
        ui.onNodeWithTag("nav_CHAT").performClick();wait("chat_send")
        if(mode=="CREATE") {
            check(!file.exists()){ "A question was already armed; use explicit REPLAY without another paid send" }
            val sessions=get("/api/v1/chat/sessions?limit=20").getJSONArray("items");assertTrue(sessions.length()<20)
            val before=JSONArray();for(i in 0 until sessions.length())before.put(sessions.getJSONObject(i).getLong("sessionId"))
            ui.onNodeWithContentDescription("新对话").performClick()
            receipt=JSONObject().put("owner",user.id).put("base",api.baseUrl).put("instance",user.serverInstanceId).put("video",video).put("question",question).put("before",before).put("armed",true)
            file.writeText(receipt.toString(),Charsets.UTF_8)
            ui.onNodeWithTag("chat_question").performTextInput(question);ui.onNodeWithTag("chat_send").performClick()
        } else {
            check(file.exists()){ "No prior receipt; REPLAY cannot create a question" };receipt=JSONObject(file.readText(Charsets.UTF_8))
            assertEquals(user.id,receipt.getLong("owner"));assertEquals(api.baseUrl,receipt.getString("base"));assertEquals(user.serverInstanceId,receipt.getString("instance"));assertEquals(video,receipt.getLong("video"));assertEquals(question,receipt.getString("question"))
        }
        val before=receipt.getJSONArray("before");val old=(0 until before.length()).map{before.getLong(it)}.toSet()
        var saved:JSONObject?=null;var selectedSession=0L;var nextPoll=0L
        ui.waitUntil(180000){
            val now=android.os.SystemClock.elapsedRealtime()
            if(now<nextPoll)false else {
                nextPoll=now+1000;val sessions=get("/api/v1/chat/sessions?limit=20").getJSONArray("items")
                for(i in 0 until sessions.length()) {
                    val id=sessions.getJSONObject(i).getLong("sessionId");if(id in old)continue
                    val turns=get("/api/v1/chat/sessions/$id/messages?limit=20").getJSONArray("items")
                    for(j in 0 until turns.length())if(turns.getJSONObject(j).optString("question")==question){saved=turns.getJSONObject(j);selectedSession=id}
                }
                saved?.optString("state") in setOf("COMPLETED","FAILED")
            }
        }
        val turn=requireNotNull(saved);receipt.put("sessionId",selectedSession).put("turnId",turn.getLong("turnId"));file.writeText(receipt.toString(),Charsets.UTF_8)
        assertEquals("COMPLETED",turn.getString("state"));assertTrue(turn.getInt("toolCalls") in 1..3);assertTrue(turn.getInt("modelRounds") in 2..4)
        val cards=turn.getJSONArray("cards");assertTrue(cards.length()>0)
        val candidates=(0 until cards.length()).map{cards.getJSONObject(it)}.filter{it.getLong("fragmentId")==video}
        val chosen=if(unified)candidates.first{it.getJSONObject("match").getString("sourceKind") in setOf("TRANSCRIPT","IMAGE_SIMILARITY","OCR")} else candidates.first{it.getJSONObject("match").getString("sourceKind")=="IMAGE_SIMILARITY"}
        val sourceKind=chosen.getJSONObject("match").getString("sourceKind")
        val indirect=sourceKind=="IMAGE_SIMILARITY"
        // HYBRID can itself contain indexed OCR with a legitimate native chunk ordinal.
        // Only image similarity is unambiguously in the non-native citation namespace here.
        if(unified && indirect)assertTrue(chosen.getJSONObject("match").getInt("chunkOrdinal") in 1999999980..2000000000)
        val expected=chosen.getJSONObject("match").getLong("startMs");assertTrue(expected in (if(unified)0L else 5000L)..duration-15000)
        if(indirect)assertTrue(chosen.getJSONObject("match").isNull("endMs"))
        val selectedMarker="[资料$video#${chosen.getJSONObject("match").getInt("chunkOrdinal")}]"
        assertTrue(turn.getString("answer").contains(selectedMarker))
        val checks=turn.getJSONObject("evidenceReview").getJSONArray("checks")
        if(!unified)for(i in 0 until checks.length())assertNotEquals("SUPPORTED",checks.getJSONObject(i).getString("status"))
        else if(indirect) {
            val related=(0 until checks.length()).map{checks.getJSONObject(it)}.filter{it.optString("marker")==selectedMarker}
            assertTrue(related.isNotEmpty());related.forEach{assertNotEquals("SUPPORTED",it.getString("status"))}
        }
        if(mode=="REPLAY") {
            if(ui.onAllNodesWithTag("chat_confirm").fetchSemanticsNodes().isNotEmpty())ui.onNodeWithTag("chat_confirm").performClick()
            ui.waitUntil(60000){ui.onAllNodes(hasTestTag("chat_send") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithContentDescription("历史对话").performClick();wait("session_$selectedSession");ui.onNodeWithTag("session_$selectedSession").performClick()
        }
        ui.waitUntil(60000){ui.onAllNodes(hasTestTag("chat_send") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        val button=hasTestTag("play_match_$video") and hasText("播放片段 · ${com.fragpicker.android.core.network.timestamp(expected)}",substring=true)
        ui.onNodeWithTag("chat_messages").performScrollToNode(button)
        if(indirect)ui.onAllNodesWithTag("fragment_visual_$video",useUnmergedTree=true).onFirst().assertTextContains("相似画面候选",substring=true)
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        fun screenshot(name:String){val bitmap=requireNotNull(instrumentation.uiAutomation.takeScreenshot());File(app.filesDir,name).outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()}
        if(indirect || sourceKind=="OCR") {
            val frameTag="evidence_frame_$expected"
            ui.waitUntil(60000){ui.onAllNodesWithTag(frameTag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
            ui.onAllNodesWithTag(frameTag,useUnmergedTree=true).onFirst().performScrollTo().assertIsDisplayed()
        }
        ui.waitUntil(10000) {
            if(instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()!=app.packageName)false
            else {
                screenshot("$prefix-candidates.png")
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()==app.packageName
            }
        }
        ui.onNodeWithTag("chat_messages").performScrollToNode(button)
        ui.onAllNodes(button).onFirst().performClick();wait("detail_page");wait("video_surface")
        fun find(v:View):VideoView? {if(v is VideoView)return v;if(v is ViewGroup)for(i in 0 until v.childCount)find(v.getChildAt(i))?.let{return it};return null}
        fun sample():Triple<Int,Int,Boolean>? {var value:Triple<Int,Int,Boolean>?=null;instrumentation.runOnMainSync{find(ui.activity.window.decorView)?.let{value=Triple(it.duration,it.currentPosition,it.isPlaying)}};return value}
        var prior=-1;var priorAt=0L;var started:Triple<Int,Int,Boolean>?=null
        ui.waitUntil(120000){val v=sample();val now=android.os.SystemClock.elapsedRealtime()
            if(v==null || !v.third || v.second.toLong() !in expected..expected+5000){prior=-1;false}
            else if(prior>=0 && v.second-prior in 1..1500 && now-priorAt>=100){started=v;true}
            else {if(prior<0 || v.second-prior !in 0..1500){prior=v.second;priorAt=now};false}
        }
        val first=requireNotNull(started);var advanced:Triple<Int,Int,Boolean>?=null
        ui.waitUntil(90000){sample()?.let{v->(v.second>=first.second+700).also{if(it)advanced=v}}==true}
        val last=requireNotNull(advanced);assertTrue(last.first>0);assertTrue(last.second.toLong() in expected..expected+5000)
        // An OS dialog must not be mistaken for bright video pixels. Copy from the actual
        // VideoView Surface, and require this app to own the foreground accessibility window
        // both before and after the complete screenshot. Capture while playing, before pause.
        var renderedRatio=0.0;var framePosition=-1;var nextCapture=0L
        fun foreground()=instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()==app.packageName
        ui.waitUntil(10000) {
            val now=android.os.SystemClock.elapsedRealtime()
            if(now<nextCapture || !foreground())false else {
                nextCapture=now+400
                val frame=android.graphics.Bitmap.createBitmap(128,128,android.graphics.Bitmap.Config.ARGB_8888)
                val latch=java.util.concurrent.CountDownLatch(1);var result=-1;var requested=false
                instrumentation.runOnMainSync {
                    find(ui.activity.window.decorView)?.let { view ->
                        val rect=android.graphics.Rect()
                        if(view.isShown && view.getGlobalVisibleRect(rect) && rect.width()>100 && rect.height()>100) {
                            requested=true
                            android.view.PixelCopy.request(view,frame,{ code -> result=code;latch.countDown() },android.os.Handler(android.os.Looper.getMainLooper()))
                        }
                    }
                }
                val copied=requested && latch.await(2,java.util.concurrent.TimeUnit.SECONDS) && result==android.view.PixelCopy.SUCCESS
                var total=0;var bright=0
                if(copied)for(y in 0 until 128 step 2)for(x in 0 until 128 step 2){val color=frame.getPixel(x,y);total++;if(android.graphics.Color.red(color)>24 || android.graphics.Color.green(color)>24 || android.graphics.Color.blue(color)>24)bright++}
                val ratio=if(total==0)0.0 else bright.toDouble()/total
                val bitmap=if(copied && ratio in 0.03..0.90 && foreground())instrumentation.uiAutomation.takeScreenshot() else null
                val position=sample()
                val accepted=bitmap!=null && foreground() && position!=null && position.third && position.second.toLong() in expected..expected+5000
                if(accepted){
                    renderedRatio=ratio;framePosition=position!!.second
                    File(app.filesDir,"$prefix-playback.png").outputStream().use{bitmap!!.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                    File(app.filesDir,"$prefix-surface.png").outputStream().use{frame.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                }
                bitmap?.recycle();frame.recycle();accepted
            }
        }
        assertTrue(renderedRatio in 0.03..0.90);assertTrue(framePosition.toLong() in expected..expected+5000)
        ui.onNodeWithTag("video_error").assertDoesNotExist();ui.onNodeWithTag("video_seek_preroll").assertDoesNotExist();ui.onNodeWithTag("video_toggle").performClick()
        receipt.put("targetMs",expected).put("sourceKind",sourceKind).put("citationKey",chosen.getJSONObject("match").getInt("chunkOrdinal")).put("initialMs",first.second).put("advancedMs",last.second).put("framePositionMs",framePosition).put("visiblePixelRatio",renderedRatio).put("status","VERIFIED_VISIBLE_FRAME");file.writeText(receipt.toString(),Charsets.UTF_8)
        File(app.filesDir,"$prefix-result.json").writeText(turn.toString(),Charsets.UTF_8)
        val marker="${if(unified)"REAL_UNIFIED_CHAT_PLAYBACK_OK" else "REAL_VISUAL_CHAT_PLAYBACK_OK"} mode=$mode toolCalls=${turn.getInt("toolCalls")} rounds=${turn.getInt("modelRounds")} cards=${cards.length()} target=$expected initial=${first.second} advanced=${last.second} rendered=true framePosition=$framePosition visibleRatio=$renderedRatio"
        println(marker);instrumentation.sendStatus(0,android.os.Bundle().apply{putString("visualChatEvidence",marker)})
    }
}
