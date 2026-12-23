package com.fragpicker.android

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.VideoView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.time.LocalDate
import java.time.ZoneId

/** Explicit live gate: real production backend/cloud/CDNs/VideoView, never provider or player fixtures. */
class CoreCloudDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val args get()=InstrumentationRegistry.getArguments()
    private val phase get()=args.getString("corePhase")
    private fun wait(tag:String,timeout:Long=120000){ui.waitUntil(timeout){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun note(text:String){InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply{putString("coreEvidence",text)})}
    @After fun clean(){if(phase=="VERIFY")cleanupRealSession()}
    @Test fun sameUserVideoFlowsThroughRealCloudAndPlaysAtRetrievedTimestamp(){
        assumeTrue(args.getString("realBackend")=="true" && args.getString("coreCloud")=="true" && args.getString("class")==javaClass.name && phase in setOf("SUBMIT","VERIFY"))
        assertTrue(BuildConfig.API_BASE_URL.matches(Regex("http://10\\.0\\.2\\.2:[0-9]{4,5}")))
        val username=requireNotNull(args.getString("coreUser"));assertTrue(username.matches(Regex("core_[a-f0-9]{12}")))
        val password=requireNotNull(args.getString("corePassword"));val instance=requireNotNull(args.getString("coreInstance"));val floor=requireNotNull(args.getString("coreOwnerFloor")).toLong();assertTrue(floor>=1000000000000L)
        ui.waitUntil(30000){ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isNotEmpty() || ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        if(ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isEmpty()){ui.onNodeWithTag("login_username").performTextInput(username);ui.onNodeWithTag("login_password").performTextInput(password);ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("nav_HOME")}
        ui.onNodeWithTag("nav_HOME").performClick();wait("home_search");note("VERIFY_OR_SUBMIT_HOME_READY")
        val app=ui.activity.application as FragPickerApplication;val user=runBlocking{app.authRepository.restore()!!};assertTrue(user.id>=floor);assertEquals(username,user.username);assertEquals(instance,user.serverInstanceId)
        val api=JsonApi(app.authRepository,user.id);fun call(method:String,path:String,body:JSONObject?=null)=runBlocking{api.request(method,path,body)}
        if(phase=="SUBMIT"){
            val source=requireNotNull(args.getString("coreSource"));assertTrue(source.startsWith("https://"));val day=LocalDate.now(ZoneId.of("Asia/Shanghai"))
            val existing=call("GET","/api/v1/fragments?date=$day&limit=20").getJSONArray("items")
            if(existing.length()>0){assertEquals(1,existing.length());val id=existing.getJSONObject(0).getLong("fragmentId");assertEquals(source,call("GET","/api/v1/fragments/$id").getString("sourceUrl"));note("SUBMIT_REUSED_EXISTING_OWNED_VIDEO");return}
            ui.onNodeWithTag("nav_FEED").performClick();wait("feed_submit");ui.onNodeWithTag("feed_share").performScrollTo().performTextInput(source);ui.onNodeWithTag("feed_submit").performScrollTo().performClick();wait("feed_result")
            val saved=app.getSharedPreferences("feed_last",android.content.Context.MODE_PRIVATE).getLong("${api.baseUrl}:${user.id}",0);assertTrue(saved>0);assertEquals(source,call("GET","/api/v1/fragments/$saved").getString("sourceUrl"))
            ui.activityRule.scenario.recreate();wait("feed_result");assertEquals(saved,app.getSharedPreferences("feed_last",android.content.Context.MODE_PRIVATE).getLong("${api.baseUrl}:${user.id}",0));note("SUBMIT_CONFIRMED_REAL_FEED_AND_RECREATION");return
        }
        val id=requireNotNull(args.getString("coreFragment")).toLong();val content=call("GET","/api/v1/fragments/$id/content");assertEquals("READY",content.getString("status"));assertTrue(content.getLong("sentenceCount")>0);assertTrue(content.getJSONObject("knowledge").getLong("durationMs")>0)
        val transcript=call("GET","/api/v1/fragments/$id/transcript?limit=20").getJSONArray("items");assertTrue(transcript.length()>0)
        val minimum=args.getString("coreMinimumStart")?.toLong() ?: 5000L;assertTrue(minimum in 5000L..86400000L)
        var query:String?=null;var selected:JSONObject?=null
        val candidates=(0 until transcript.length()).map{transcript.getJSONObject(it)}.filter{it.getLong("startMs")>=minimum && it.getLong("startMs")<content.getJSONObject("knowledge").getLong("durationMs")-15000 && it.getString("text").length in 8..200}.take(12)
        for(sentence in candidates){val q=sentence.getString("text").take(80);val results=call("POST","/api/v1/search/segments?mode=HYBRID&perVideo=3",JSONObject().put("query",q).put("limit",5)).getJSONArray("items");val hit=(0 until results.length()).map{results.getJSONObject(it)}.firstOrNull{it.getLong("fragmentId")==id && it.getJSONObject("match").optLong("startMs",0)>=minimum};if(hit!=null){query=q;selected=hit;break}}
        assertNotNull("Real timed index must return a non-zero source interval",selected);val expected=selected!!.getJSONObject("match").getLong("startMs");note("VERIFY_REAL_TIMED_SEARCH target=$expected")
        ui.onNodeWithTag("home_search").performClick();wait("search_query");ui.onNodeWithTag("search_segments").performScrollTo().performClick();ui.onNodeWithTag("search_query").performTextInput(query!!);ui.onNodeWithTag("search_submit").performScrollTo().performClick()
        val targetButton=hasTestTag("play_match_$id") and hasText("播放片段 · ${com.fragpicker.android.core.network.timestamp(expected)}",substring=true)
        ui.waitUntil(120000){runCatching{ui.onNodeWithTag("search_list").performScrollToNode(targetButton);true}.getOrDefault(false)}
        ui.onAllNodes(targetButton).onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick){it()};note("VERIFY_SEARCH_SOURCE_OPENED");wait("detail_page");note("VERIFY_DETAIL_READY");wait("video_surface")
        fun video(view:View):VideoView? {if(view is VideoView)return view;if(view is ViewGroup)for(i in 0 until view.childCount){val child=video(view.getChildAt(i));if(child!=null)return child};return null}
        fun sample():Triple<Int,Int,Boolean>? {var value:Triple<Int,Int,Boolean>?=null;InstrumentationRegistry.getInstrumentation().runOnMainSync{video(ui.activity.window.decorView)?.let{value=Triple(it.duration,it.currentPosition,it.isPlaying)}};return value}
        var started:Triple<Int,Int,Boolean>?=null
        var priorPosition=-1;var priorAt=0L
        // A pending seek can report its requested timestamp while showing no frames. Require actual
        // monotonic movement after the seek jump, not merely isPlaying or a target-position snapshot.
        ui.waitUntil(120000){
            val value=sample();val now=android.os.SystemClock.elapsedRealtime()
            if(value==null || !value.third || value.second.toLong() !in expected..expected+5000){priorPosition=-1;false}
            else if(priorPosition>=0 && value.second-priorPosition in 1..1500 && now-priorAt>=100){started=value;true}
            else {if(priorPosition<0 || value.second-priorPosition !in 0..1500){priorPosition=value.second;priorAt=now};false}
        }
        val first=requireNotNull(started);note("VERIFY_PLAYER_POSITION duration=${first.first} target=$expected initial=${first.second}")
        var advanced:Triple<Int,Int,Boolean>?=null
        ui.waitUntil(90000){sample()?.let{value->(value.second>=first.second+700).also{if(it)advanced=value}}==true}
        val final=requireNotNull(advanced);assertTrue(final.first>0);assertTrue("Actual advancing playback must remain within the source tolerance",final.second.toLong() in (expected-5000).coerceAtLeast(0)..expected+5000)
        ui.onNodeWithTag("video_error").assertDoesNotExist();ui.onNodeWithTag("video_seek_preroll").assertDoesNotExist();ui.onNodeWithTag("video_toggle").performClick()
        val window=call("GET","/api/v1/fragments/$id/transcript/window?atMs=${final.second}");assertTrue(window.getJSONArray("items").length()>0)
        val visual=call("GET","/api/v1/visual/$id?limit=20");assertTrue(visual.getJSONArray("frames").length()>0)
        val usage=call("GET","/api/v1/usage/records");assertTrue(usage.getJSONArray("items").length()>0)
        val recovered=ui.onAllNodesWithText("已恢复片段定位，原始片段未被跳过。").fetchSemanticsNodes().isNotEmpty()
        note("VERIFY_REAL_PRIVATE_OSS_VIDEOVIEW duration=${final.first} target=$expected initial=${first.second} advanced=${final.second} frames=${visual.getJSONArray("frames").length()} recovered=$recovered")
    }
}
