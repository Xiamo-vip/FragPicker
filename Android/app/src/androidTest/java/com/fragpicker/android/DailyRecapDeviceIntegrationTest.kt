package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.util.UUID

class DailyRecapDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    @Test fun homeRecapShowsOwnedDigestAndReviewUpdatesRealCountersWithoutAi(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        fun wait(tag:String)=ui.waitUntil(45_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_recap")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun get(p:String)=runBlocking{api.request("GET",p)}
        fun post(p:String,b:JSONObject)=runBlocking{api.request("POST",p,b)}
        val hit=post("/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0)
        val segment=post("/api/v1/segments",JSONObject().put("fragmentId",hit.getLong("fragmentId")).put("startMs",0).put("endMs",1000).put("note","每日回忆来源"))
        val card=post("/api/v1/reviews/cards",JSONObject().put("segmentId",segment.getLong("id")).put("requestId",UUID.randomUUID().toString()).put("question","每日回顾：导数是什么？").put("answer","瞬时变化率")).getJSONObject("detail").getJSONObject("card")
        ui.onNodeWithTag("home_recap").performScrollTo().performClick();wait("recap_counts");ui.onNodeWithTag("recap_counts").assertTextContains("待复习 1 张",substring=true);ui.onNodeWithTag("recap_point_0").assertExists()
        assertEquals("EXISTING_DIGEST_ORDER",get("/api/v1/reviews/recap").getString("highlightSelection"));assertEquals(0,get("/api/v1/usage/records").getJSONArray("items").length())
        ui.onNodeWithTag("recap_start_review").performScrollTo().performClick();wait("review_question");ui.onNodeWithTag("review_question").assertTextEquals("每日回顾：导数是什么？");ui.onNodeWithTag("review_reveal").performScrollTo().performClick();ui.onNodeWithTag("review_rate_GOOD").performScrollTo().performClick();wait("review_receipt")
        ui.onNodeWithText("返回").performClick();wait("recap_counts");ui.onNodeWithTag("recap_counts").assertTextContains("待复习 0 张 · 今日评分 1 次 / 1 张卡片",substring=true)
        ui.onNodeWithTag("recap_refresh").performScrollTo().performClick();wait("recap_counts");assertEquals(1,get("/api/v1/reviews/recap").getInt("todayReviewEvents"));ui.activityRule.scenario.recreate();wait("recap_counts");assertEquals(1,get("/api/v1/reviews/cards/${card.getLong("id")}/events").getJSONArray("items").length())
        assertEquals(0,get("/api/v1/usage/records").getJSONArray("items").length());assertFalse(get("/api/v1/reviews/recap").getBoolean("learningGoalsAvailable"))
    }
}
