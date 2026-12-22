package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.review.CardDraftStore
import com.fragpicker.android.feature.review.ReviewPendingStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.time.Instant
import java.time.Duration
import java.util.UUID

/** Real app UI/HTTP/auth/MySQL/FSRS. Teaching content is a seeded fixture, not a cloud/video-quality claim. */
class ReviewDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    @Test fun createsFromSavedSourceReviewsOnceAndPersistsRealFsrsSchedule(){
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        fun waitFor(tag:String)=ui.waitUntil(45_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ReviewPendingStore.clearAll(ui.activity.applicationContext)
        ui.onNodeWithTag("login_username").performTextInput("android_fixture")
        ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!")
        ui.onNodeWithTag("login_submit").performScrollTo().performClick();waitFor("home_search")
        val app=ui.activity.application as FragPickerApplication
        val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun get(path:String)=runBlocking{api.request("GET",path)}
        fun post(path:String,body:JSONObject)=runBlocking{api.request("POST",path,body)}
        val hit=post("/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0)
        val video=hit.getLong("fragmentId")
        val segment=post("/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","真实复习联调来源"))
        val segmentId=segment.getLong("id")
        assertEquals(0,get("/api/v1/reviews/cards").getJSONArray("items").length())
        ui.onNodeWithTag("home_search").performClick();ui.onNodeWithTag("search_query").performTextInput("导数");ui.onNodeWithTag("search_submit").performClick()
        ui.waitUntil(45_000){ui.onAllNodesWithText(hit.getString("title")).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText(hit.getString("title")).performScrollTo().performClick();waitFor("detail_tab_3")
        ui.onNodeWithTag("detail_tab_3").performScrollTo().performClick();waitFor("create_review_$segmentId")
        ui.onNodeWithTag("create_review_$segmentId").performScrollTo().performClick()
        ui.onNodeWithTag("review_create_question").performTextInput("导数描述什么？")
        ui.onNodeWithTag("review_create_answer").performTextInput("函数的瞬时变化率。")
        ui.onNodeWithTag("review_create_submit").performClick()
        ui.waitUntil(30_000){ui.onAllNodesWithTag("review_create_submit").fetchSemanticsNodes().isEmpty()}
        val card=get("/api/v1/reviews/cards").getJSONArray("items").getJSONObject(0);val id=card.getLong("id")
        assertEquals(segmentId,card.getLong("segmentId"));assertEquals(video,card.getLong("fragmentId"));assertEquals("导数描述什么？",card.getString("question"))
        assertEquals("NEW",get("/api/v1/reviews/cards/$id/state").getString("state"))
        assertNull(CardDraftStore(ui.activity.applicationContext,api.userId,api.baseUrl).read())
        ui.runOnUiThread{ui.activity.onBackPressedDispatcher.onBackPressed()};waitFor("nav_SETTINGS")
        ui.onNodeWithTag("nav_SETTINGS").performClick();waitFor("settings_review");ui.onNodeWithTag("settings_review").performScrollTo().performClick();waitFor("review_question")
        ui.onNodeWithTag("review_question").assertTextEquals("导数描述什么？");ui.onNodeWithTag("review_answer").assertDoesNotExist()
        ui.onNodeWithText("回看来源片段").performScrollTo().performClick();waitFor("detail_tab_3")
        // Actual detail navigation is asserted; private OSS/media playback is deliberately not claimed.
        ui.runOnUiThread{ui.activity.onBackPressedDispatcher.onBackPressed()};waitFor("review_question")
        ui.onNodeWithTag("review_reveal").performScrollTo().performClick();ui.onNodeWithTag("review_answer").assertTextEquals("函数的瞬时变化率。")
        ui.onNodeWithTag("review_rate_GOOD").performScrollTo().performClick();waitFor("review_receipt")
        val state=get("/api/v1/reviews/cards/$id/state");assertEquals(1,state.getInt("reviewCount"));assertEquals("JAVA_FSRS_1.0.0_DEFAULT_V1",state.getString("algorithmVersion"))
        assertEquals(600L,Duration.between(Instant.parse(state.getString("lastReviewAt")),Instant.parse(state.getString("dueAt"))).seconds)
        val events=get("/api/v1/reviews/cards/$id/events").getJSONArray("items");assertEquals(1,events.length());val event=events.getJSONObject(0)
        val replay=post("/api/v1/reviews/cards/$id/events",JSONObject().put("eventId",event.getString("eventId")).put("cardRevision",card.getLong("revision")).put("rating","GOOD"))
        assertTrue(replay.getBoolean("reused"));assertEquals(1,replay.getJSONObject("current").getInt("reviewCount"))
        assertEquals(0,get("/api/v1/reviews/due").getJSONArray("items").length())
        assertNull(ReviewPendingStore(ui.activity.applicationContext,api.userId,api.baseUrl).read())
        ui.activityRule.scenario.recreate();waitFor("review_empty");assertEquals(1,get("/api/v1/reviews/cards/$id/events").getJSONArray("items").length())
        assertEquals(0,get("/api/v1/usage/records").getJSONArray("items").length())
        // Foreign account cannot read or mutate this card, even with known stable identifiers.
        runBlocking{app.authRepository.logout();val foreign=app.authRepository.login("android_foreign","Android-fixture-123!")
            val denied=JsonApi(app.authRepository,foreign.id)
            try{denied.request("GET","/api/v1/reviews/cards/$id");fail("Foreign card exposed")}catch(e:com.fragpicker.android.core.auth.AuthApiFailure){assertEquals(404,e.status)}
            app.authRepository.logout();app.authRepository.login("android_fixture","Android-fixture-123!")
        }
        ui.onNodeWithTag("review_manage").performScrollTo().performClick();waitFor("card_edit_$id")
        ui.onNodeWithTag("card_edit_$id").performScrollTo().performClick()
        ui.onNodeWithTag("card_edit_question").performTextReplacement("修改后的导数问题")
        ui.onNodeWithTag("card_edit_save").performClick();ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("card_question_$id") and hasText("修改后的导数问题")).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("card_question_$id").assertTextEquals("修改后的导数问题")
        assertEquals("NEW",get("/api/v1/reviews/cards/$id/state").getString("state"))
        assertEquals(0,get("/api/v1/reviews/cards/$id/state").getInt("reviewCount"))
        assertEquals(1,get("/api/v1/reviews/cards/$id/events").getJSONArray("items").length())
        ui.onNodeWithTag("card_delete_$id").performScrollTo().performClick()
        assertEquals(1,get("/api/v1/reviews/cards").getJSONArray("items").length())
        ui.onNodeWithTag("card_delete_confirm").performClick();waitFor("cards_empty")
        assertEquals(0,get("/api/v1/reviews/cards").getJSONArray("items").length())
        assertEquals(segmentId,get("/api/v1/segments/$segmentId").getJSONObject("segment").getLong("id"))
        try{get("/api/v1/reviews/cards/$id/state");fail("Deleted review state survived")}catch(e:com.fragpicker.android.core.auth.AuthApiFailure){assertEquals(404,e.status)}
    }
}
