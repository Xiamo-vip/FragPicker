package com.fragpicker.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.review.*
import org.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DailyRecapTest {
    @get:Rule val ui=createComposeRule()
    private fun card()=JSONObject().put("id",7).put("fragmentId",4).put("segmentId",5).put("revision",1).put("startMs",1000).put("endMs",3000).put("question","如何理解导数？").put("answer","瞬时变化率").put("kind","QUESTION_ANSWER").put("origin","USER")
    private fun saved()=JSONObject().put("fragmentId",4).put("segmentId",5).put("startMs",1000).put("endMs",3000).put("text","历史笔记").put("collectedOn","2025-12-23")
    private fun recap()=JSONObject().put("version","DAILY_RECAP_V1").put("date","2026-12-23").put("asOf","2026-12-22T16:30:00Z").put("businessZone","Asia/Shanghai")
        .put("suggestedSeconds",180).put("interpretation","GUIDANCE_NOT_TRACKED_TIME_OR_MASTERY").put("learningGoalsAvailable",false).put("forgettingWindowStart","2026-11-24")
        .put("digestStatus","WAITING").put("digestOutdated",false).put("highlightSelection","TODAY_SAVED_SEGMENTS_NOT_IMPORTANCE_RANKED")
        .put("highlights",JSONArray().put(JSONObject().put("text","今日知识笔记").put("sources",JSONArray().put(JSONObject().put("fragmentId",4).put("segmentId",5).put("startMs",1000).put("endMs",3000)))))
        .put("dueTotal",1).put("due",JSONArray().put(JSONObject().put("card",card()).put("dueAt","2026-12-22T16:00:00Z")))
        .put("todayReviewEvents",3).put("todayReviewedCards",1).put("historical",saved()).put("historicalSelection","DAILY_SEEDED_PICK_FROM_LATEST_200_OLDER_SAVED_SEGMENTS")
        .put("anniversaries",JSONArray().put(saved())).put("frequentForgetting",JSONArray().put(JSONObject().put("card",card()).put("againCount",2).put("attempts",3).put("lastAgainAt","2026-12-22T16:20:00Z")))
    @Test fun protocolChecksBeijingDayCountsAndDoesNotInventMasteryOrGoals(){
        val r=DailyRecap.read(recap());assertEquals(1L,r.dueTotal);assertEquals(3L,r.events);assertFalse(r.toString().contains("知识笔记"))
        for(j in listOf(recap().put("dueTotal",1.5),recap().put("todayReviewedCards",4),recap().put("date","2026-12-22"),recap().put("interpretation","MASTERED"),recap().put("learningGoalsAvailable",true)))assertTrue(runCatching{DailyRecap.read(j)}.isFailure)
    }
    @Test fun futureOrUnrelatedAnniversaryAndFutureDueAreRejected(){
        val wrong=recap();wrong.getJSONArray("anniversaries").getJSONObject(0).put("collectedOn","2025-12-24");assertTrue(runCatching{DailyRecap.read(wrong)}.isFailure)
        val future=recap();future.getJSONArray("due").getJSONObject(0).put("dueAt","2027-01-01T00:00:00Z");assertTrue(runCatching{DailyRecap.read(future)}.isFailure)
    }
    @Test fun refreshIsReadOnlyAndSourceButtonUsesActualTimestamp(){
        var reads=0;var destination:VideoDestination?=null;var reviews=0
        ui.setContent{MaterialTheme{DailyRecapScreen({reads++;DailyRecap.read(recap())},{},{destination=it},{reviews++})}}
        ui.onNodeWithTag("recap_point_0").performScrollTo().assertTextEquals("今日知识笔记");assertEquals(0,reviews)
        ui.onNodeWithTag("recap_point_0_source_0").performScrollTo().performClick();assertEquals(VideoDestination(4,1000,3000),destination)
        ui.onNodeWithTag("recap_refresh").performScrollTo().performClick();ui.waitUntil{reads>=2};assertEquals(0,reviews)
        ui.onNodeWithTag("recap_start_review").performScrollTo().performClick();assertEquals(1,reviews)
    }
    @Test fun failureShowsRetryNotFakeKnowledgeOrCompletion(){
        ui.setContent{MaterialTheme{DailyRecapScreen({throw java.io.IOException("fixture")},{},{},{})}}
        ui.onNodeWithTag("recap_error").assertExists();ui.onNodeWithTag("recap_point_0").assertDoesNotExist();ui.onNodeWithTag("recap_counts").assertDoesNotExist();ui.onNodeWithTag("recap_refresh").assertIsEnabled()
    }
    @Test fun emptySectionsDoNotClaimAllKnowledgeIsMastered(){
        val raw=recap().put("highlights",JSONArray()).put("due",JSONArray()).put("dueTotal",0).put("historical",JSONObject.NULL).put("anniversaries",JSONArray()).put("frequentForgetting",JSONArray()).put("todayReviewEvents",0).put("todayReviewedCards",0)
        ui.setContent{MaterialTheme{DailyRecapScreen({DailyRecap.read(raw)},{},{},{})}}
        ui.onNodeWithTag("recap_points_empty").performScrollTo().assertExists();ui.onNodeWithTag("recap_goals_unavailable").performScrollTo().assertExists();ui.onNodeWithText("暂无达到条件的卡片，不推断已经全部掌握。").performScrollTo().assertExists()
    }
}
