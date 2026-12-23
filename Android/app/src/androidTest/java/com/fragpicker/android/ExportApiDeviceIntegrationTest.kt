package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.auth.AuthApiFailure
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.util.UUID

/** Actual packaged backend/default export worker/MySQL/auth, not an Android export UI acceptance test. */
class ExportApiDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun clean()=cleanupRealSession()
    @Test fun actualPackagedWorkerExportsOwnedKnowledgeAndCancelsStoredFile(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        ui.waitUntil(30_000){ui.onAllNodesWithTag("home_actions").fetchSemanticsNodes().isNotEmpty()}
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.request(m,p,b)}
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","可携带中文知识笔记")).getLong("id")
        val selection=JSONObject().put("scope","VIDEO").put("ids",JSONArray().put(video)).put("includeImages",false)
        val preview=call("POST","/api/v1/exports/preview",selection);assertTrue(preview.getBoolean("workerEnabled"));assertFalse(preview.getBoolean("modelInvoked"));assertEquals(0,call("GET","/api/v1/exports").getJSONArray("items").length())
        val request=JSONObject().put("requestKey",UUID.randomUUID().toString()).put("selection",selection).put("format","JSON").put("expectedFingerprint",preview.getString("inputFingerprint")).put("confirmed",true)
        val id=call("POST","/api/v1/exports",request).getJSONObject("job").getLong("id")
        ui.waitUntil(60_000){call("GET","/api/v1/exports/$id").getString("state") !in setOf("PENDING","RUNNING")}
        val ready=call("GET","/api/v1/exports/$id");assertEquals("SUCCEEDED",ready.getString("state"));assertEquals(64,ready.getString("sha256").length)
        val file=call("GET","/api/v1/exports/$id/file");assertEquals("PORTABLE_KNOWLEDGE_V1",file.getString("version"));val content=file.getJSONArray("videos").getJSONObject(0);assertEquals(video,content.getLong("id"));assertEquals(segment,content.getJSONArray("segments").getJSONObject(0).getLong("id"));assertTrue(file.toString().contains("可携带中文知识笔记"));assertFalse(file.toString().contains("leaseToken"));assertTrue(file.getJSONObject("assetsBase64").length()==0)
        val replay=call("POST","/api/v1/exports",request);assertTrue(replay.getBoolean("reused"));assertEquals(id,replay.getJSONObject("job").getLong("id"));assertEquals(1,call("GET","/api/v1/exports").getJSONArray("items").length())
        call("POST","/api/v1/exports/$id/cancel",JSONObject().put("expectedRevision",ready.getLong("revision")).put("confirmed",true));assertEquals("CANCELLED",call("GET","/api/v1/exports/$id").getString("state"))
        try{call("GET","/api/v1/exports/$id/file");fail("Cancelled artifact must not be downloadable")}catch(e:AuthApiFailure){assertEquals(409,e.status)}
        assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"))
    }
}
