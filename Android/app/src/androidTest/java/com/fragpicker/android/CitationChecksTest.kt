package com.fragpicker.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.core.theme.*
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.chat.CitationChecks
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CitationChecksTest {
    @get:Rule val ui = createComposeRule()

    @Test fun distinguishesTwoIntervalsOnSameVideoAndHidesInvalidReplay() {
        val turn = JSONObject("""{"turnId":3,"cards":[
            {"fragmentId":42,"videoMediaPath":"/v","match":{"chunkOrdinal":7,"sourceKind":"OCR","text":"操作步骤","startMs":5000}},
            {"fragmentId":42,"videoMediaPath":"/v","match":{"chunkOrdinal":0,"sourceKind":"TRANSCRIPT","text":"语音内容","startMs":0,"endMs":1250}}
        ],"evidenceReview":{"method":"EXTRACTIVE_V1","checks":[
            {"marker":"[资料42#0]","claim":"语音内容","status":"SUPPORTED","cardIndex":1},
            {"marker":"[资料42#7]","status":"PARTIALLY_SUPPORTED","cardIndex":0},
            {"marker":"[资料42#0]","status":"CONFLICTING","cardIndex":1},
            {"marker":"[资料42#7]","status":"INSUFFICIENT","cardIndex":0},
            {"marker":"[资料42#9]","status":"SUPPORTED","cardIndex":0},
            {"marker":"[资料46#1]","status":"INSUFFICIENT","reason":"SOURCE_MISSING"}
        ]}}""")
        val opened = mutableListOf<VideoDestination>()
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.DARK) {
                Column(Modifier.statusBarsPadding().verticalScroll(rememberScrollState())) {
                    CitationChecks(turn) { opened.add(it) }
                }
            }
        }
        ui.onNodeWithTag("checks_3").assertTextContains("5 条待核对", substring = true).performClick()
        listOf("有直接依据", "仅部分表述有依据", "措辞相反", "原文依据不足", "来源不可用", "来源不可用")
            .forEachIndexed { i, label -> ui.onNodeWithTag("check_3_$i").assertTextContains(label, substring = true) }
        for (i in 0..1) ui.onNodeWithTag("check_3_${i}_play").performScrollTo().performClick()
        for (i in 4..5) ui.onNodeWithTag("check_3_${i}_play").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf(VideoDestination(42, 0, 1250, "语音内容"), VideoDestination(42, 5000, null, "操作步骤")), opened)
        }
        ui.onNodeWithTag("checks_3").performScrollTo().performClick()
        ui.onNodeWithTag("check_3_0").assertDoesNotExist()
    }

    @Test fun imageCandidatesNeverBecomeDirectProofEvenInOlderSnapshots() {
        val turn=JSONObject("""{"turnId":4,"cards":[{"fragmentId":42,"videoMediaPath":"/v","match":{"chunkOrdinal":61600,"sourceKind":"IMAGE_SIMILARITY","text":"分屏画面","startMs":61600}}],"evidenceReview":{"method":"EXTRACTIVE_V1","checks":[{"marker":"[资料42#61600]","status":"SUPPORTED","cardIndex":0}]}}""")
        val opened=mutableListOf<VideoDestination>()
        ui.setContent { FragmentsPickerTheme(ThemeMode.LIGHT) { Column(Modifier.statusBarsPadding().verticalScroll(rememberScrollState())) { CitationChecks(turn){opened.add(it)} } } }
        ui.onNodeWithTag("checks_4").assertTextContains("1 条待核对",substring=true).performClick()
        ui.onNodeWithTag("check_4_0").assertTextContains("相似画面候选，非事实依据",substring=true)
        ui.onNodeWithText("有直接依据",substring=true).assertDoesNotExist()
        ui.onNodeWithTag("check_4_0_play").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(listOf(VideoDestination(42,61600,null,"分屏画面")),opened) }
    }

    @Test fun legacyAndUncitedAnswersShowNoBadge() {
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.LIGHT) {
                CitationChecks(JSONObject("""{"turnId":1}""")) {}
                CitationChecks(JSONObject("""{"turnId":2,"evidenceReview":{"method":"EXTRACTIVE_V1","checks":[]}}""")) {}
            }
        }
        ui.onNodeWithTag("checks_1").assertDoesNotExist()
        ui.onNodeWithTag("checks_2").assertDoesNotExist()
    }
}

class CitationHistoryIntegrationTest {
    @get:Rule val ui = androidx.compose.ui.test.junit4.createAndroidComposeRule<MainActivity>()
    @org.junit.After fun cleanup() = cleanupRealSession()

    @Test fun opensSavedTranscriptCheckFromHistoryAndNavigatesToSource() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("realBackend") == "true" && args.getString("knowledgeFixture") == "true")
        fun waitFor(matcher: SemanticsMatcher) = ui.waitUntil(30_000) {
            ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
        waitFor(hasTestTag("login_username") and isEnabled())
        ui.onNodeWithTag("login_username").performTextInput("android_fixture")
        ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!")
        ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        waitFor(hasTestTag("nav_CHAT"))
        ui.onNodeWithTag("nav_CHAT").performClick()
        waitFor(hasContentDescription("历史对话"))
        ui.onNodeWithContentDescription("历史对话").performClick()
        val session = hasText("核对导数原文", substring = true)
        waitFor(session)
        ui.onNode(session).performClick()
        val review = hasText("1 条原文匹配", substring = true)
        waitFor(review)
        ui.onNode(review).performScrollTo().performClick()
        ui.onNodeWithText("有直接依据", substring = true).assertExists()
        ui.onNodeWithText("语音转写：导数描述函数的瞬时变化率", substring = true).assertExists()
        ui.onNodeWithText("回看依据 · 00:00 – 00:03").performScrollTo().performClick()
        waitFor(hasTestTag("detail_page"))
        ui.onNodeWithTag("detail_page").performScrollToNode(hasText("命中片段 · 00:00", substring = true))
        ui.onNodeWithText("其他人的秘密数学课程").assertDoesNotExist()
    }
}
