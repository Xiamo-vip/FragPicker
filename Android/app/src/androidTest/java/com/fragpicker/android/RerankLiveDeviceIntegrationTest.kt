package com.fragpicker.android

import android.os.Bundle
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

/** Opt-in actual MainActivity → owned Java API → pinned CPU worker → private video playback. */
class RerankLiveDeviceIntegrationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val args get() = InstrumentationRegistry.getArguments()
    @After fun cleanup() {
        if(args.getString("realBackend")!="true" || args.getString("rerankLive")!="true")return
        val floor=args.getString("coreOwnerFloor")?.toLongOrNull() ?: return
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FragPickerApplication
        runBlocking {
            val user=app.authRepository.restore()
            if(user!=null && user.id>=floor && user.username==args.getString("coreUsername") &&
                user.serverInstanceId==args.getString("coreInstance"))app.authRepository.logout()
        }
    }
    private fun wait(tag: String) { ui.waitUntil(120000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() } }
    private fun click(tag: String) {
        val list = ui.onNodeWithTag("search_list")
        list.performScrollToNode(hasTestTag(tag)); val node = ui.onNodeWithTag(tag).performScrollTo()
        repeat(5) {
            val viewport=list.fetchSemanticsNode().boundsInRoot
            val glass=ui.onAllNodesWithTag("liquid_tabs").fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            val bounds=node.fetchSemanticsNode().boundsInRoot;val bottom=minOf(viewport.bottom,glass?.top ?: viewport.bottom)-16f
            val delta=when { bounds.bottom>bottom -> bounds.bottom-bottom+24f;bounds.top<viewport.top -> bounds.top-viewport.top-24f;else -> 0f }
            if(delta!=0f)list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy){it(0f,delta)}
        }
        node.assertIsDisplayed().performClick()
    }
    @Test fun realRerankedSourceOpensAndDecodesAtItsOriginalTimestamp() {
        assumeTrue(args.getString("realBackend")=="true" && args.getString("rerankLive")=="true" && args.getString("class")==javaClass.name)
        val port=requireNotNull(args.getString("coreApiPort")).toInt()
        require(BuildConfig.API_BASE_URL.trimEnd('/')=="http://10.0.2.2:$port")
        val id=requireNotNull(args.getString("coreFragment")).toLong();val expected=requireNotNull(args.getString("targetMs")).toLong()
        val mode=args.getString("searchMode") ?: "SEGMENTS";require(mode in setOf("SEGMENTS","UNIFIED"))
        val unified=mode=="UNIFIED"
        val query=requireNotNull(args.getString("query"));val username=requireNotNull(args.getString("coreUsername"))
        ui.waitUntil(90000) { ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isNotEmpty() || ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        if(ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isEmpty()) {
            ui.onNodeWithTag("login_username").performTextInput(username);ui.onNodeWithTag("login_password").performTextInput(requireNotNull(args.getString("corePassword")))
            ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("nav_HOME")
        }
        val app=ui.activity.application as FragPickerApplication;val user=runBlocking{app.authRepository.restore()!!}
        assertEquals(username,user.username);assertEquals(args.getString("coreInstance"),user.serverInstanceId)
        assertTrue(user.id>=requireNotNull(args.getString("coreOwnerFloor")).toLong())
        val api=JsonApi(app.authRepository,user.id)
        val endpoint=if(unified) "/api/v1/search/unified?perVideo=3&mode=LOCAL_RERANK" else "/api/v1/search/segments?perVideo=3&mode=HYBRID_RERANK"
        val result=runBlocking { api.request("POST",endpoint,JSONObject().put("query",query).put("limit",20)) }
        assertEquals("APPLIED",result.getJSONObject("ranking").getString("state"))
        assertEquals("Xenova/bge-reranker-base:cbd4c47f870c4bb77534e06b8853de9c6e958b82:int8:v1",result.getJSONObject("ranking").getString("model"))
        assertTrue(result.getJSONObject("ranking").getInt("candidates") in 1..16)
        if(unified)assertEquals("TEXT_SLOTS_VISUAL_ANCHORED",result.getString("policy"))
        val hits=result.getJSONArray("items")
        assertTrue((0 until hits.length()).any { hits.getJSONObject(it).getLong("fragmentId")==id && hits.getJSONObject(it).getJSONObject("match").getLong("startMs")==expected })
        val channels=linkedSetOf<String>()
        if(unified) {
            val selected=(0 until hits.length()).map{hits.getJSONObject(it)}.first {
                it.getLong("fragmentId")==id && it.getJSONObject("match").getLong("startMs")==expected
            }
            assertEquals("TRANSCRIPT",selected.getJSONObject("match").getString("sourceKind"))
            val evidence=selected.getJSONArray("evidence")
            assertTrue((0 until evidence.length()).any {
                val source=evidence.getJSONObject(it)
                source.getString("channel")=="HYBRID" && listOf("sourceKind","chunkOrdinal","sourceOrdinal","startMs","endMs","text").all { field ->
                    source.getJSONObject("match").opt(field)==selected.getJSONObject("match").opt(field)
                }
            })
            for(i in 0 until hits.length()) {
                val sources=hits.getJSONObject(i).getJSONArray("evidence")
                for(j in 0 until sources.length())channels.add(sources.getJSONObject(j).getString("channel"))
            }
        }
        ui.onNodeWithTag("nav_HOME").performClick();wait("home_search");ui.onNodeWithTag("home_search").performClick();wait("search_query")
        ui.onNodeWithTag("search_query").performTextInput(query)
        click(if(unified)"search_unified" else "search_segments")
        click(if(unified)"rank_unified_rerank" else "rank_rerank");click("search_submit")
        wait("search_ranking_status");ui.onNodeWithTag("search_list").performScrollToNode(hasTestTag("search_ranking_status"))
        ui.onNodeWithTag("search_ranking_status").assertTextContains("本地重排序已应用",substring=true)
        if(unified)ui.onNodeWithTag("search_ranking_status").assertTextContains("有文字的候选时间点",substring=true)
        fun shot(name:String) {
            val i=InstrumentationRegistry.getInstrumentation();var image:android.graphics.Bitmap?=null
            ui.waitUntil(10000) {
                if(i.uiAutomation.rootInActiveWindow?.packageName?.toString()!=app.packageName) false
                else {
                    val candidate=i.uiAutomation.takeScreenshot()
                    if(candidate!=null && i.uiAutomation.rootInActiveWindow?.packageName?.toString()==app.packageName) { image=candidate;true }
                    else { candidate?.recycle();false }
                }
            }
            val accepted=requireNotNull(image);File(app.filesDir,name).outputStream().use { accepted.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) };accepted.recycle()
        }
        shot("rerank-live-result.png")
        // The button includes the original END time too; identify the real video and start,
        // rather than incorrectly requiring a label with only half of the displayed interval.
        val button=hasTestTag("play_match_$id") and hasText("播放片段 · ${timestamp(expected)}",substring=true)
        val list=ui.onNodeWithTag("search_list");list.performScrollToNode(button)
        val node=ui.onAllNodes(button).onFirst().performScrollTo()
        repeat(5) {
            val glass=ui.onNodeWithTag("liquid_tabs").fetchSemanticsNode().boundsInRoot
            val bounds=node.fetchSemanticsNode().boundsInRoot
            if(bounds.bottom>=glass.top-16f)list.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy){it(0f,bounds.bottom-glass.top+40f)}
        }
        node.assertIsDisplayed().performClick();wait("detail_page");wait("video_surface")
        fun find(v:View):VideoView? { if(v is VideoView)return v;if(v is ViewGroup)for(i in 0 until v.childCount)find(v.getChildAt(i))?.let{return it};return null }
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        fun sample():Triple<Int,Int,Boolean>? { var v:Triple<Int,Int,Boolean>?=null;instrumentation.runOnMainSync{find(ui.activity.window.decorView)?.let{v=Triple(it.duration,it.currentPosition,it.isPlaying)}};return v }
        var first:Triple<Int,Int,Boolean>?=null
        ui.waitUntil(120000){sample()?.let{v->(v.third && v.second.toLong() in expected..expected+3500).also{if(it)first=v}}==true}
        val started=requireNotNull(first);var advanced:Triple<Int,Int,Boolean>?=null
        ui.waitUntil(30000){sample()?.let{v->(v.third && v.second>=started.second+700 && v.second.toLong()<=expected+5000).also{if(it)advanced=v}}==true}
        val last=requireNotNull(advanced);assertTrue(last.first>0)
        var ratio=0.0;var framePosition=-1
        ui.waitUntil(10000) {
            val position=sample()
            if(position==null || !position.third || position.second.toLong() !in expected..expected+5000) false
            else {
                val frame=android.graphics.Bitmap.createBitmap(128,128,android.graphics.Bitmap.Config.ARGB_8888)
                val latch=java.util.concurrent.CountDownLatch(1);var copied=-1
                instrumentation.runOnMainSync { android.view.PixelCopy.request(requireNotNull(find(ui.activity.window.decorView)),frame,{code->copied=code;latch.countDown()},android.os.Handler(android.os.Looper.getMainLooper())) }
                val done=latch.await(2,java.util.concurrent.TimeUnit.SECONDS);var bright=0;var total=0
                if(done && copied==android.view.PixelCopy.SUCCESS)for(y in 0 until 128 step 2)for(x in 0 until 128 step 2){total++;val color=frame.getPixel(x,y);if(android.graphics.Color.red(color)>24 || android.graphics.Color.green(color)>24 || android.graphics.Color.blue(color)>24)bright++}
                val observed=if(total==0)0.0 else bright.toDouble()/total;val after=sample()
                val accepted=observed in 0.03..0.90 && after!=null && after.third && after.second.toLong() in expected..expected+5000
                if(accepted) { ratio=observed;framePosition=after!!.second;File(app.filesDir,"rerank-live-surface.png").outputStream().use{frame.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)} }
                if(done)frame.recycle();accepted
            }
        }
        shot("rerank-live-playback.png")
        val proof=JSONObject().put("fragmentId",id).put("targetMs",expected).put("firstMs",started.second)
            .put("advancedMs",last.second).put("durationMs",last.first).put("surfaceRatio",ratio).put("surfacePositionMs",framePosition).put("ranking",result.getJSONObject("ranking"))
            .put("searchMode",mode).put("policy",result.opt("policy")).put("channels",org.json.JSONArray(channels.toList()))
        File(app.filesDir,"rerank-live-device.json").writeText(proof.toString())
        instrumentation.sendStatus(0,Bundle().apply { putString("rerankEvidence","REAL_RERANK_DEVICE_OK target=$expected first=${started.second} advanced=${last.second} surface=$ratio") })
    }
}
