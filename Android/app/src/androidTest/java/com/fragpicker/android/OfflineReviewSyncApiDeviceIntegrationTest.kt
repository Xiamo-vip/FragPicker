package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.time.*
import java.util.UUID

/** Actual packaged backend/SDK/auth/MySQL/FSRS API gate; not an offline Room/airplane-mode UI acceptance test. */
class OfflineReviewSyncApiDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun clean()=cleanupRealSession()
    @Test fun lateBatchSharesOnlineLedgerReplaysOnceAndReconcilesEditedDeletedCards(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        ui.waitUntil(30000){ui.onAllNodesWithTag("home_actions").fetchSemanticsNodes().isNotEmpty()}
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.request(m,p,b)}
        val version="OFFLINE_REVIEW_SYNC_V1";val algorithm="JAVA_FSRS_1.0.0_DEFAULT_V1";val path="/api/v1/sync/reviews"
        fun request(field:String,values:JSONArray)=JSONObject().put("version",version).put(field,values)
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","离线评分同步验收来源")).getLong("id")
        val card=call("POST","/api/v1/reviews/cards",JSONObject().put("segmentId",segment).put("requestId",UUID.randomUUID().toString()).put("question","导数描述什么？").put("answer","函数的瞬时变化率。" )).getJSONObject("detail").getJSONObject("card")
        val id=card.getLong("id");val start=LocalDateTime.parse(card.getString("updatedAt")).toInstant(ZoneOffset.UTC).plusMillis(1)
        fun event(rating:String,at:Instant)=JSONObject().put("eventId",UUID.randomUUID().toString()).put("cardId",id).put("cardRevision",1).put("rating",rating).put("reviewedAt",at.toString()).put("algorithmVersion",algorithm)
        val early=event("GOOD",start);val middle=event("HARD",start.plusMillis(1));val online=event("EASY",start.plusMillis(2))
        call("POST","/api/v1/reviews/cards/$id/events",JSONObject().put("eventId",online.getString("eventId")).put("cardRevision",1).put("rating","EASY").put("reviewedAt",online.getString("reviewedAt")))
        val original=request("events",JSONArray().put(middle).put(early)).toString()
        val first=call("POST",path,JSONObject(original));assertEquals(version,first.getString("version"));assertEquals("APPLIED",first.getJSONArray("results").getJSONObject(0).getString("status"));assertEquals(3,first.getJSONObject("snapshot").getJSONArray("cards").getJSONObject(0).getJSONObject("memory").getInt("reviewCount"))
        ui.activityRule.scenario.recreate();ui.waitUntil(30000){ui.onAllNodesWithTag("home_actions").fetchSemanticsNodes().isNotEmpty()}
        val replay=call("POST",path,JSONObject(original));for(i in 0..1){val item=replay.getJSONArray("results").getJSONObject(i);assertEquals("REUSED",item.getString("status"));assertTrue(item.getBoolean("acknowledged"));assertFalse(item.getBoolean("retryable"))}
        assertEquals(3,call("GET","/api/v1/reviews/cards/$id/events").getJSONArray("items").length());assertEquals(3,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"))
        val statuses=call("POST","$path/receipts",request("eventIds",JSONArray().put(early.getString("eventId")).put(UUID.randomUUID().toString()))).getJSONArray("items");assertEquals("APPLIED",statuses.getJSONObject(0).getString("status"));assertEquals(early.getString("reviewedAt"),statuses.getJSONObject(0).getJSONObject("receipt").getString("clientReviewedAt"));assertEquals("UNKNOWN",statuses.getJSONObject(1).getString("status"));assertTrue(statuses.getJSONObject(1).isNull("receipt"))
        val changed=JSONObject(early.toString()).put("rating","AGAIN");val conflict=call("POST",path,request("events",JSONArray().put(changed)));assertEquals("REVIEW_EVENT_CHANGED",conflict.getJSONArray("results").getJSONObject(0).getString("errorCode"));assertFalse(conflict.getJSONArray("results").getJSONObject(0).getBoolean("acknowledged"))
        call("PUT","/api/v1/reviews/cards/$id",JSONObject().put("revision",1).put("question","修改后的题目").put("answer","修改后的答案"))
        val oldReplay=call("POST",path,JSONObject(original));assertEquals("REUSED",oldReplay.getJSONArray("results").getJSONObject(0).getString("status"));val current=oldReplay.getJSONObject("snapshot").getJSONArray("cards").getJSONObject(0);assertEquals(2,current.getInt("cardRevision"));assertEquals(0,current.getJSONObject("memory").getInt("reviewCount"))
        val pending=event("GOOD",start.plusMillis(3));val stale=call("POST",path,request("events",JSONArray().put(pending)));assertEquals("REVIEW_CARD_CHANGED",stale.getJSONArray("results").getJSONObject(0).getString("errorCode"))
        call("DELETE","/api/v1/reviews/cards/$id?revision=2")
        val deleted=call("POST",path,JSONObject(original));assertEquals("UNAVAILABLE",deleted.getJSONArray("results").getJSONObject(0).getString("status"));assertEquals("UNAVAILABLE",deleted.getJSONObject("snapshot").getJSONArray("cards").getJSONObject(0).getString("availability"))
        val removed=call("POST","$path/receipts",request("eventIds",JSONArray().put(early.getString("eventId"))));assertEquals("UNKNOWN",removed.getJSONArray("items").getJSONObject(0).getString("status"))
        val empty=call("POST","$path/state",request("cardIds",JSONArray().put(id).put(Long.MAX_VALUE)));for(i in 0..1){val item=empty.getJSONArray("cards").getJSONObject(i);assertEquals("UNAVAILABLE",item.getString("availability"));assertTrue(item.isNull("memory"));assertTrue(item.isNull("cardRevision"))}
        assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"))
    }
}
