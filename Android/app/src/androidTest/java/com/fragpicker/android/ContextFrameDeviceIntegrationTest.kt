package com.fragpicker.android

import android.view.View
import android.view.ViewGroup
import android.widget.VideoView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.timestamp
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

/** Read existing transcripts/search/frame resources only. Never submits a video or a model question. */
class ContextFrameDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(60000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    @Test fun realTranscriptSourceShowsContextFrameAndPlaysOriginalSourceTime() {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend")=="true" && args.getString("contextLive")=="true" && args.getString("class")==javaClass.name)
        val port=requireNotNull(args.getString("coreApiPort")).toInt();require(port in 1024..65535)
        require(BuildConfig.API_BASE_URL.trimEnd('/')=="http://10.0.2.2:$port")
        val video=requireNotNull(args.getString("coreFragment")).toLong();val username=requireNotNull(args.getString("coreUsername"))
        ui.waitUntil(60000){ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isNotEmpty() || ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        if(ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isEmpty()){
            ui.onNodeWithTag("login_username").performTextInput(username);ui.onNodeWithTag("login_password").performTextInput(requireNotNull(args.getString("corePassword")))
            ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("nav_HOME")
        }
        val app=ui.activity.application as FragPickerApplication;val user=runBlocking{app.authRepository.restore()!!}
        assertEquals(username,user.username);assertEquals(args.getString("coreInstance"),user.serverInstanceId)
        assertTrue(user.id>=requireNotNull(args.getString("coreOwnerFloor")).toLong())
        val api=JsonApi(app.authRepository,user.id)
        fun get(path:String)=runBlocking{api.request("GET",path)}
        val content=get("/api/v1/fragments/$video/content");assertEquals("READY",content.getString("status"))
        val duration=content.getJSONObject("knowledge").getLong("durationMs")
        val transcript=get("/api/v1/fragments/$video/transcript?limit=20").getJSONArray("items")
        var query:String?=null;var selected:JSONObject?=null;var reference:JSONObject?=null
        for(i in 0 until transcript.length()) {
            val sentence=transcript.getJSONObject(i);val at=sentence.getLong("startMs");val text=sentence.getString("text")
            if(at<5000 || at>=duration-15000 || text.length !in 8..200)continue
            val q=text.take(80)
            val results=runBlocking{api.request("POST","/api/v1/search/segments?mode=HYBRID&perVideo=3",JSONObject().put("query",q).put("limit",5))}.getJSONArray("items")
            for(j in 0 until results.length()) {
                val hit=results.getJSONObject(j);val match=hit.getJSONObject("match")
                if(hit.getLong("fragmentId")!=video || match.optString("sourceKind")!="TRANSCRIPT")continue
                val start=match.optLong("startMs",-1);val end=match.optLong("endMs",-1)
                if(start<5000 || start>=duration-15000 || end<=start)continue
                val frame=get("/api/v1/visual/$video/reference?startMs=$start&endMs=$end")
                if(frame.optJSONObject("frame")?.optJSONObject("image")==null)continue
                query=q;selected=hit;reference=frame;break
            }
            if(selected!=null)break
        }
        val hit=requireNotNull(selected){"Existing real transcript must produce a timed search source with a saved frame"}
        val match=hit.getJSONObject("match");val expected=match.getLong("startMs");val end=match.getLong("endMs")
        val ref=requireNotNull(reference);assertEquals("CONTEXT_ONLY",ref.getString("purpose"))
        val frameAt=ref.getJSONObject("frame").getLong("atMs")
        ui.onNodeWithTag("nav_HOME").performClick();wait("home_search");ui.onNodeWithTag("home_search").performClick();wait("search_query")
        ui.onNodeWithTag("search_segments").performScrollTo().performClick()
        ui.onNodeWithTag("search_query").performTextInput(requireNotNull(query));ui.onNodeWithTag("search_submit").performScrollTo().performClick()
        val button=hasTestTag("play_match_$video") and hasText("播放片段 · ${timestamp(expected)}",substring=true)
        ui.waitUntil(120000){runCatching{ui.onNodeWithTag("search_list").performScrollToNode(button);true}.getOrDefault(false)}
        val frameTag="context_frame_$frameAt";val captionTag="context_frame_caption_$frameAt"
        ui.waitUntil(60000){ui.onAllNodesWithTag(frameTag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        ui.onAllNodesWithTag(frameTag,useUnmergedTree=true).onFirst().performScrollTo().assertIsDisplayed()
        val caption=ui.onAllNodesWithTag(captionTag,useUnmergedTree=true).onFirst()
        caption.assertTextContains("仅作上下文插图，不代表视觉证据",substring=true).assertIsDisplayed()
        val label=when(ref.getString("relation")){"EXACT"->"来源时间画面";"IN_INTERVAL"->"区间内画面";"NEARBY"->"附近画面";else->error("Unexpected reference relation")}
        caption.assertTextContains(label,substring=true)
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        ui.waitUntil(10000) {
            if(instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()!=app.packageName)false
            else {
                val screenshot=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                File(app.filesDir,"context-source-card.png").outputStream().use{screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                screenshot.recycle();instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString()==app.packageName
            }
        }
        val list=ui.onNodeWithTag("search_list")
        list.performScrollToNode(button)
        ui.onAllNodes(button).onFirst().performScrollTo()
        // Lazy item visibility is not enough: the glass bar overlays the list viewport.
        // Scroll the real list until the entire button is above it, then use a physical tap.
        repeat(5) {
            val action=ui.onAllNodes(button).onFirst().fetchSemanticsNode().boundsInRoot
            val viewport=list.fetchSemanticsNode().boundsInRoot
            val glass=ui.onNodeWithTag("liquid_tabs").fetchSemanticsNode().boundsInRoot
            val top=viewport.top+16f;val bottom=minOf(viewport.bottom,glass.top)-16f
            val delta=when { action.bottom>bottom -> action.bottom-bottom+24f; action.top<top -> action.top-top-24f; else -> 0f }
            if(delta!=0f)list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy){it(0f,delta)}
            ui.waitForIdle()
        }
        val action=ui.onAllNodes(button).onFirst().fetchSemanticsNode().boundsInRoot
        val viewport=list.fetchSemanticsNode().boundsInRoot
        val glass=ui.onNodeWithTag("liquid_tabs").fetchSemanticsNode().boundsInRoot
        assertTrue(action.top>=viewport.top && action.bottom<glass.top)
        val actionScreenshot=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(app.filesDir,"context-source-action.png").outputStream().use{actionScreenshot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        actionScreenshot.recycle()
        ui.onAllNodes(button).onFirst().assertIsDisplayed().performClick()
        wait("detail_page");wait("video_surface")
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
                    File(app.filesDir,"context-source-playback.png").outputStream().use{bitmap!!.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                    File(app.filesDir,"context-source-surface.png").outputStream().use{frame.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
                }
                bitmap?.recycle();if(!requested || latch.count==0L)frame.recycle();accepted
            }
        }
        assertTrue(renderedRatio in 0.03..0.90);assertTrue(framePosition.toLong() in expected..expected+5000)
        ui.onNodeWithTag("video_error").assertDoesNotExist();ui.onNodeWithTag("video_seek_preroll").assertDoesNotExist();ui.onNodeWithTag("video_toggle").performClick()
        val receipt=JSONObject().put("video",video).put("sourceStartMs",expected).put("sourceEndMs",end)
            .put("frameAtMs",frameAt).put("relation",ref.getString("relation")).put("purpose","CONTEXT_ONLY")
            .put("initialMs",first.second).put("advancedMs",last.second).put("surfacePositionMs",framePosition).put("visibleRatio",renderedRatio)
        File(app.filesDir,"context-source-result.json").writeText(receipt.toString(),Charsets.UTF_8)
        val marker="REAL_CONTEXT_FRAME_OK sourceStart=$expected sourceEnd=$end frame=$frameAt relation=${ref.getString("relation")} initial=${first.second} advanced=${last.second} rendered=true surfacePosition=$framePosition"
        println(marker);instrumentation.sendStatus(0,android.os.Bundle().apply{putString("contextFrameEvidence",marker)})
    }
}
