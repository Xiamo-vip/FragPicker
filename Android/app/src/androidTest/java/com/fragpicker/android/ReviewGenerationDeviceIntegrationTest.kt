package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.review.ReviewGenerationStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

/** Actual app -> HTTP auth/API -> MySQL -> scheduled worker -> SDK loopback fixture -> approval -> FSRS. */
class ReviewGenerationDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    @Test fun confirmsGeneratesEditsApprovesAndReviewsWithoutDuplicateProviderCall(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        fun wait(tag:String)=ui.waitUntil(60_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_search")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun get(p:String)=runBlocking{api.requestExact("GET",p)}
        fun post(p:String,b:JSONObject)=runBlocking{api.request("POST",p,b)}
        val hit=post("/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0)
        val segment=post("/api/v1/segments",JSONObject().put("fragmentId",hit.getLong("fragmentId")).put("startMs",0).put("endMs",1000).put("note","出题学习闭环来源"));val id=segment.getLong("id")
        ui.onNodeWithTag("home_search").performClick();ui.onNodeWithTag("search_query").performTextInput("导数");ui.onNodeWithTag("search_submit").performClick()
        ui.waitUntil(45_000){ui.onAllNodesWithText(hit.getString("title")).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithText(hit.getString("title")).performScrollTo().performClick();wait("detail_tab_3");ui.onNodeWithTag("detail_tab_3").performScrollTo().performClick();wait("generate_review_$id")
        ui.onNodeWithTag("generate_review_$id").performScrollTo().performClick();wait("generation_consent")
        assertEquals(0,get("/api/v1/reviews/drafts/jobs").getJSONArray("items").length());assertEquals(0,get("/api/v1/usage/records").getJSONArray("items").length())
        ui.onNodeWithTag("generation_submit").performScrollTo().assertIsNotEnabled();ui.onNodeWithTag("generation_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_submit").performScrollTo().performClick();wait("generation_review_0")
        ui.onNodeWithTag("generation_review_0").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").assertIsNotEnabled();ui.onNodeWithTag("generation_edit_question").performTextReplacement("审核后的导数问题")
        ui.onNodeWithTag("generation_approve_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").performClick();wait("generation_notice")
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("generation_notice") and hasText("卡片",substring=true)).fetchSemanticsNodes().isNotEmpty()}
        val card=get("/api/v1/reviews/cards").getJSONArray("items").getJSONObject(0);val cardId=card.getLong("id");assertEquals("AI_REVIEWED",card.getString("origin"));assertEquals("审核后的导数问题",card.getString("question"));assertEquals(id,card.getLong("segmentId"));assertEquals("NEW",get("/api/v1/reviews/cards/$cardId/state").getString("state"))
        assertNull(ReviewGenerationStore(ui.activity.applicationContext,api.userId,api.baseUrl).read());assertEquals(1,get("/api/v1/reviews/drafts/jobs").getJSONArray("items").length())
        val usage=get("/api/v1/usage/records").getJSONArray("items");assertEquals(1,usage.length());assertEquals("REVIEW_GENERATE",usage.getJSONObject(0).getString("purpose"));assertEquals("REPORTED",usage.getJSONObject(0).getString("state"));assertEquals(100,usage.getJSONObject(0).getInt("inputTokens"));assertEquals(20,usage.getJSONObject(0).getInt("outputTokens"))
        ui.activityRule.scenario.recreate();wait("generation_state");assertEquals(1,get("/api/v1/reviews/cards").getJSONArray("items").length());assertEquals(1,get("/api/v1/usage/records").getJSONArray("items").length());ui.onNodeWithTag("generation_review_0").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithText("返回").performClick();ui.runOnUiThread{ui.activity.onBackPressedDispatcher.onBackPressed()};wait("nav_SETTINGS");ui.onNodeWithTag("nav_SETTINGS").performClick();wait("settings_review");ui.onNodeWithTag("settings_review").performScrollTo().performClick();wait("review_question")
        ui.onNodeWithTag("review_question").assertTextEquals("审核后的导数问题");ui.onNodeWithTag("review_reveal").performScrollTo().performClick();ui.onNodeWithTag("review_rate_GOOD").performScrollTo().performClick();wait("review_receipt");assertEquals(1,get("/api/v1/reviews/cards/$cardId/state").getInt("reviewCount"))
        assertEquals(1,get("/api/v1/usage/records").getJSONArray("items").length())
    }
}
