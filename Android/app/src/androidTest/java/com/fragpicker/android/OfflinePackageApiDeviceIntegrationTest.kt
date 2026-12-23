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
import java.security.MessageDigest

/** Packaged worker/auth/MySQL/HTTP resume gate. Not Room, WorkManager or airplane-mode acceptance. */
class OfflinePackageApiDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun clean()=cleanupRealSession()
    @Test fun buildsConfirmedTopicDownloadsVerifiedResumableResourcesAndReceivesRevocation(){
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        ui.waitUntil(30000){ui.onAllNodesWithTag("home_actions").fetchSemanticsNodes().isNotEmpty()}
        val app=ui.activity.application as FragPickerApplication
        val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.request(m,p,b)}
        val path="/api/v1/offline-packages";val version="OFFLINE_TOPIC_V1"
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","离线专题中文笔记")).getLong("id")
        val topic=call("POST","/api/v1/topics",JSONObject().put("requestKey",UUID.randomUUID().toString()).put("name","离线验收专题").put("description","核心学习资料")).getLong("id")
        call("PUT","/api/v1/topics/$topic/fragments/$video",JSONObject().put("revision",1))
        val selection=JSONObject().put("topicId",topic).put("includeImages",false)
        val preview=call("POST","$path/preview",selection)
        assertTrue(preview.getBoolean("workerEnabled"));assertFalse(preview.getBoolean("modelInvoked"));assertEquals(0,call("GET",path).getJSONArray("items").length())
        val request=JSONObject().put("version",version).put("requestKey",UUID.randomUUID().toString()).put("selection",selection).put("expectedFingerprint",preview.getString("inputFingerprint")).put("confirmed",true)
        val id=call("POST",path,request).getJSONObject("job").getLong("id")
        ui.waitUntil(60000){call("GET","$path/$id").getString("state") !in setOf("PENDING","RUNNING")}
        val ready=call("GET","$path/$id");assertEquals("READY",ready.getString("state"))
        val manifest=call("GET","$path/$id/manifest");assertEquals(version,manifest.getString("version"));assertFalse(manifest.getBoolean("includesVideoClips"));assertFalse(manifest.getBoolean("includesImages"))
        val descriptor=manifest.getJSONArray("resources").getJSONObject(0);assertEquals("DOCUMENT",descriptor.getString("kind"));val hash=descriptor.getString("sha256");val size=descriptor.getInt("sizeBytes");assertTrue(size>32)
        fun part(start:Int,end:Int):ByteArray=runBlocking{api.auth.authorized(api.userId){bearer->
            val c=api.connection("$path/$id/resources/$hash",bearer)
            try{c.setRequestProperty("Range","bytes=$start-$end");c.setRequestProperty("If-Match","\"$hash\"");assertEquals(206,c.responseCode);assertEquals("\"$hash\"",c.getHeaderField("ETag"));assertEquals("bytes $start-$end/$size",c.getHeaderField("Content-Range"));c.inputStream.use{it.readBytes()}}finally{c.disconnect()}
        }}
        val first=part(0,31)
        ui.activityRule.scenario.recreate();ui.waitUntil(30000){ui.onAllNodesWithTag("home_actions").fetchSemanticsNodes().isNotEmpty()}
        val bytes=first+part(32,size-1);assertEquals(size,bytes.size)
        val actual=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)};assertEquals(hash,actual)
        val doc=JSONObject(bytes.toString(Charsets.UTF_8));assertEquals(version,doc.getString("version"));assertTrue(doc.toString().contains("离线专题中文笔记"));assertFalse(doc.toString().contains("leaseToken"))
        val delta=call("POST","$path/$id/delta",JSONObject().put("version",version).put("knownResources",JSONArray().put(hash)));assertEquals(0,delta.getJSONArray("download").length());assertEquals(1,delta.getJSONArray("reuse").length());assertEquals(0,delta.getInt("downloadBytes"))
        assertTrue(call("POST",path,request).getBoolean("reused"))
        val before=call("GET","/api/v1/sync/offline-packages").getLong("highWatermark")
        call("PUT","/api/v1/segments/$segment",JSONObject().put("revision",1).put("note","更新后的资料"))
        assertEquals("INVALIDATED",call("GET","$path/$id").getString("state"))
        val changes=call("GET","/api/v1/sync/offline-packages?after=$before").getJSONArray("items");assertTrue(changes.length()>0);assertEquals("INVALIDATED",changes.getJSONObject(changes.length()-1).getString("state"))
        try{call("GET","$path/$id/resources/$hash");fail("Revoked resource must not be downloadable")}catch(e:AuthApiFailure){assertEquals(410,e.status)}
        assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"))
    }
}
