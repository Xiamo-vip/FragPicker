package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.offline.*
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.time.*
import java.util.UUID

/** Packaged backend, real auth/HTTP/MySQL/FSRS and old strict manifest reader. Not offline grading UI. */
class SyncIdentityApiDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun clean()=cleanupRealSession()
    @Test fun packageIdentityFencesBoundReviewWritesAndPreservesLegacyPayloads(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        ui.waitUntil(30000){ui.onAllNodesWithTag("home_actions").fetchSemanticsNodes().isNotEmpty()}
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.request(m,p,b)}
        fun bound(path:String,body:JSONObject,expected:String)=runBlocking{api.auth.authorized(api.userId){bearer->val c=api.connection(path,bearer);try{c.requestMethod="POST";c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("X-FragPicker-Instance",expected);c.outputStream.use{it.write(body.toString().toByteArray())};val status=c.responseCode;val j=JSONObject((if(status in 200..299)c.inputStream else c.errorStream).bufferedReader(Charsets.UTF_8).use{it.readText()});assertEquals("no-store",c.getHeaderField("Cache-Control"));if(status !in 200..299)throw AuthApiFailure(status,j.getString("code"));j}finally{c.disconnect()}}}
        val identity=call("GET","/api/v1/sync/identity");assertEquals("SERVER_IDENTITY_V1",identity.getString("version"));val instance=identity.getString("instanceId");assertEquals(instance,UUID.fromString(instance).toString())
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","实例绑定的离线评分来源")).getLong("id")
        val card=call("POST","/api/v1/reviews/cards",JSONObject().put("segmentId",segment).put("requestId",UUID.randomUUID().toString()).put("question","导数是什么？").put("answer","函数的瞬时变化率。" )).getJSONObject("detail").getJSONObject("card")
        val topic=call("POST","/api/v1/topics",JSONObject().put("requestKey",UUID.randomUUID().toString()).put("name","实例绑定专题").put("description","协议验收")).getLong("id")
        call("PUT","/api/v1/topics/$topic/fragments/$video",JSONObject().put("revision",1))
        val selection=JSONObject().put("topicId",topic).put("includeImages",false);val preview=call("POST","$OFFLINE_API/preview",selection)
        val created=call("POST",OFFLINE_API,JSONObject().put("version",OFFLINE_VERSION).put("requestKey",UUID.randomUUID().toString()).put("selection",selection).put("expectedFingerprint",preview.getString("inputFingerprint")).put("confirmed",true)).getJSONObject("job")
        assertEquals(instance,created.getString("serverInstanceId"));val id=created.getLong("id")
        ui.waitUntil(60000){call("GET","$OFFLINE_API/$id").getString("state") !in setOf("PENDING","RUNNING")}
        val ready=call("GET","$OFFLINE_API/$id");assertEquals(instance,ready.getString("serverInstanceId"));assertEquals("READY",ready.getString("state"))
        val meta=OfflineRemote.read(ready);val bytes=java.io.ByteArrayOutputStream();runBlocking{OfflineHttp(api).transfer("$OFFLINE_API/$id/manifest",meta.sha!!,meta.manifestBytes!!,"application/json",0){b,n->bytes.write(b,0,n)}}
        OfflineManifest.read(meta.receipt(),bytes.toByteArray());assertFalse(JSONObject(bytes.toString("UTF-8")).has("serverInstanceId"))
        val event=JSONObject().put("eventId",UUID.randomUUID().toString()).put("cardId",card.getLong("id")).put("cardRevision",1).put("rating","GOOD").put("reviewedAt",LocalDateTime.parse(card.getString("updatedAt")).toInstant(ZoneOffset.UTC).plusMillis(1).toString()).put("algorithmVersion",OFFLINE_ALGORITHM)
        val batch=JSONObject().put("version",OFFLINE_REVIEW_VERSION).put("events",JSONArray().put(event));val path="/api/v1/sync/reviews";val wrong=UUID.randomUUID().toString()
        try{bound(path,batch,wrong);fail("Different instance must not write")}catch(e:AuthApiFailure){assertEquals(409,e.status);assertEquals("SYNC_INSTANCE_CHANGED",e.code)}
        assertEquals(0,call("GET","/api/v1/reviews/cards/${card.getLong("id")}/events").getJSONArray("items").length())
        assertEquals("APPLIED",bound(path,batch,instance).getJSONArray("results").getJSONObject(0).getString("status"))
        assertEquals("REUSED",bound(path,batch,instance).getJSONArray("results").getJSONObject(0).getString("status"))
        assertEquals("REUSED",call("POST",path,batch).getJSONArray("results").getJSONObject(0).getString("status"))
        for((p,b) in listOf("$path/state" to JSONObject().put("version",OFFLINE_REVIEW_VERSION).put("cardIds",JSONArray().put(card.getLong("id"))),"$path/receipts" to JSONObject().put("version",OFFLINE_REVIEW_VERSION).put("eventIds",JSONArray().put(event.getString("eventId"))))){try{bound(p,b,wrong);fail("Different instance must not read reconciled state")}catch(e:AuthApiFailure){assertEquals(409,e.status)}}
        assertEquals(1,call("GET","/api/v1/reviews/cards/${card.getLong("id")}/events").getJSONArray("items").length())
        assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length())
    }
}
