package com.fragpicker.android

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.offline.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.util.UUID

/** One installed build, three actual app processes, host-controlled radios, real auth/MySQL/FSRS. */
class OfflineReviewCycleDeviceTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val phase get()=InstrumentationRegistry.getArguments().getString("offlineReviewPhase")
    private val app get()=ui.activity.application as FragPickerApplication
    private fun wait(tag:String){ui.waitUntil(120000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun scroll(tag:String){ui.waitUntil(30000){runCatching{ui.onNodeWithTag("offline_screen").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    @After fun clean(){if(phase=="SYNC")cleanupRealSession()}
    @Test fun downloadedCardSurvivesFlightModeGradingAndReconcilesOnceAfterProcessRestart(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name && phase in setOf("WRITE","OFFLINE","SYNC"))
        val prefs=app.getSharedPreferences("offline_review_cycle_fixture",Context.MODE_PRIVATE)
        if(phase=="WRITE"){
            ui.waitUntil(30000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_actions")
            val profile=runBlocking{app.authRepository.restore()!!};assertNotNull(profile.serverInstanceId);val api=JsonApi(app.authRepository,profile.id)
            fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.request(m,p,b)}
            val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
            val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","离线评分来源")).getLong("id")
            val card=call("POST","/api/v1/reviews/cards",JSONObject().put("segmentId",segment).put("requestId",UUID.randomUUID().toString()).put("question","离线复习：导数是什么？").put("answer","函数的瞬时变化率。" )).getJSONObject("detail").getJSONObject("card").getLong("id")
            val topic=call("POST","/api/v1/topics",JSONObject().put("requestKey",UUID.randomUUID().toString()).put("name","离线评分专题").put("description","真实进程与网络验收")).getLong("id");call("PUT","/api/v1/topics/$topic/fragments/$video",JSONObject().put("revision",1))
            val library=OfflineLibrary(app,api.userId,api.baseUrl);val journal=OfflineDownloads(app,api.userId,api.baseUrl)
            val preview=runBlocking{OfflineDownloadEngine(journal,library,{m,p,b->api.request(m,p,b)},OfflineHttp(api)::transfer,{block->app.authRepository.whileOwned(profile.id,block)}).preview(topic,"离线评分专题",false)}
            val task=journal.create(preview,false);OfflineScheduling.enqueue(app,journal,task)
            ui.waitUntil(120000){journal.tasks().any{it.state in setOf("COMPLETE","FAILED")}}
            assertEquals("COMPLETE",journal.tasks().single().state);val pack=library.packages().single();assertEquals(profile.serverInstanceId,pack.serverInstanceId)
            assertTrue(prefs.edit().clear().putLong("owner",profile.id).putLong("package",pack.id).putLong("card",card).commit());assertTrue(library.pending().isEmpty());return
        }
        val owner=prefs.getLong("owner",0);val pack=prefs.getLong("package",0);val card=prefs.getLong("card",0);assertTrue(owner>0 && pack>0 && card>0)
        val library=OfflineLibrary(app,owner,BuildConfig.API_BASE_URL)
        if(phase=="OFFLINE"){
            assertNull(app.getSystemService(ConnectivityManager::class.java).activeNetwork)
            ui.waitUntil(30000){ui.onAllNodes(hasTestTag("login_offline") and isEnabled()).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("login_offline").performScrollTo().performClick();wait("offline_screen")
            scroll("offline_study_$pack");ui.onNodeWithTag("offline_study_$pack").performClick()
            val row=library.rows(pack,"CARD").single{it.sourceId==card};scroll("offline_result_${row.id}");ui.onNodeWithTag("offline_result_${row.id}").performClick();wait("offline_card_reveal")
            ui.onNodeWithTag("offline_card_answer").assertDoesNotExist();ui.onNodeWithTag("offline_card_rate_GOOD").assertDoesNotExist();ui.onNodeWithTag("offline_card_reveal").performClick()
            ui.onNodeWithTag("offline_reader_scroller").performScrollToNode(hasTestTag("offline_card_rate_GOOD"));ui.waitUntil(30000){runCatching{ui.onNodeWithTag("offline_card_rate_GOOD").assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag("offline_card_rate_GOOD").performClick()
            ui.waitUntil(30000){library.pending().size==1};val event=library.pending().single();assertEquals(card,event.cardId);assertEquals("GOOD",event.rating);assertEquals(library.binding()!!.instanceId,event.serverInstanceId)
            assertTrue(prefs.edit().putString("event",event.eventId).putString("reviewedAt",event.reviewedAt).commit());ui.activityRule.scenario.recreate();wait("offline_screen");assertEquals(event,library.pending().single());assertNull(app.getSystemService(ConnectivityManager::class.java).activeNetwork);return
        }
        assertNotNull(app.getSystemService(ConnectivityManager::class.java).activeNetwork);wait("home_actions")
        val profile=runBlocking{app.authRepository.restore()!!};assertEquals(owner,profile.id);assertEquals(profile.serverInstanceId,library.binding()!!.instanceId)
        // MainActivity schedules the persistent worker automatically; this test never calls sync.run().
        ui.waitUntil(120000){library.pending().isEmpty() && library.binding()?.lastSyncedAt!=null}
        val api=JsonApi(app.authRepository,owner);val event=prefs.getString("event",null)!!
        val lookup=runBlocking{OfflineReviewHttp(api).post("/api/v1/sync/reviews/receipts",JSONObject().put("version",OFFLINE_REVIEW_VERSION).put("eventIds",org.json.JSONArray().put(event)),profile.serverInstanceId!!)}
        val receipt=lookup.getJSONArray("items").getJSONObject(0);assertEquals("APPLIED",receipt.getString("status"));assertEquals(event,receipt.getJSONObject("receipt").getString("eventId"));assertEquals(prefs.getString("reviewedAt",null),receipt.getJSONObject("receipt").getString("clientReviewedAt"))
        assertEquals(1,JSONObject(library.cardState(card)!!.payload).getJSONObject("memory").getInt("reviewCount"))
        val recap=runBlocking{api.request("GET","/api/v1/reviews/recap")};assertEquals(1,recap.getInt("todayReviewEvents"))
        runBlocking{OfflineReviewSync(library,OfflineReviewHttp(api)::post,{block->app.authRepository.whileOwned(owner,block)}).run()};assertEquals(1,runBlocking{api.request("GET","/api/v1/reviews/recap")}.getInt("todayReviewEvents"));assertTrue(library.pending().isEmpty());prefs.edit().clear().commit()
    }
}
