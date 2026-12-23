package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.offline.*
import kotlinx.coroutines.*
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.util.UUID

/** Actual WorkManager + packaged backend + MySQL + HTTP/Room/FTS, not cold-start airplane-mode acceptance. */
class OfflineDownloadDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun clean()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(120000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun scroll(tag:String){ui.waitUntil(30000){runCatching{ui.onNodeWithTag("offline_screen").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun click(tag:String){scroll(tag);ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    @Test fun confirmedTopicDownloadsThroughRealWorkerAndSourceDeletionRevokesLocalContent(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_actions")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.request(m,p,b)}
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","离线真实下载的中文笔记")).getLong("id")
        val topic=call("POST","/api/v1/topics",JSONObject().put("requestKey",UUID.randomUUID().toString()).put("name","本机学习专题").put("description","实际下载验证")).getLong("id")
        call("PUT","/api/v1/topics/$topic/fragments/$video",JSONObject().put("revision",1))
        ui.onNodeWithTag("nav_SETTINGS").performClick();wait("settings_offline");ui.onNodeWithTag("settings_offline").performScrollTo().performClick();wait("offline_screen")
        click("offline_choose_topic");scroll("offline_wifi");ui.onNodeWithTag("offline_wifi").performClick();ui.onNodeWithTag("offline_images").performClick();click("offline_topic_$topic");wait("offline_confirm_download")
        assertEquals(0,call("GET",OFFLINE_API).getJSONArray("items").length())
        ui.onNodeWithTag("offline_confirm_download").performClick()
        val library=OfflineLibrary(app,api.userId,api.baseUrl);val journal=OfflineDownloads(app,api.userId,api.baseUrl)
        ui.waitUntil(120000){runBlocking(Dispatchers.IO){journal.tasks().any{it.state in setOf("COMPLETE","FAILED")}}}
        val tasks=journal.tasks();assertEquals("Actual task: $tasks", "COMPLETE",tasks.single().state)
        val cached=runBlocking(Dispatchers.IO){library.packages().single()};assertEquals(topic,cached.topicId);assertEquals(1,call("GET",OFFLINE_API).getJSONArray("items").length())
        click("offline_read_${cached.id}");ui.onNodeWithTag("offline_search").performTextReplacement("离线真实")
        ui.waitUntil(30000){ui.onAllNodes(hasText("离线真实下载的中文笔记",substring=true)).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("离线真实下载的中文笔记",substring=true).performClick();wait("offline_reader_body");ui.onNodeWithTag("offline_reader_body").assertTextContains("离线真实下载的中文笔记",substring=true)
        ui.onNodeWithTag("offline_reader_close").performClick();ui.onNodeWithTag("offline_back").performClick()
        ui.activityRule.scenario.recreate();wait("offline_screen");scroll("offline_read_${cached.id}")
        call("PUT","/api/v1/segments/$segment",JSONObject().put("revision",1).put("note","服务器已更新原始笔记"))
        click("offline_check_sources")
        ui.waitUntil(30000){runBlocking(Dispatchers.IO){library.packages().isEmpty()}}
        assertTrue(runBlocking(Dispatchers.IO){library.search("离线真实").isEmpty()} )
        assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"))
    }
}
