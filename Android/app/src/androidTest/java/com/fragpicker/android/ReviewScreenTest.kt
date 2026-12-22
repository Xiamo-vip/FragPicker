package com.fragpicker.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.review.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.UUID

class ReviewScreenTest {
    @get:Rule val compose=createComposeRule()
    private val card=StudyCard(3,4,5,1,100,1000,"复习问题","私有答案")
    private val memory=StudyMemory("NEW",Instant.parse("2024-01-01T00:00:00Z"),0,0)
    private fun queue()=StudyQueue(listOf(StudyDue(card,memory)),Instant.parse("2026-01-01T00:00:00Z"),null,null)
    @Test fun answerMustBeRevealedBeforeRatingAndSuccessfulReceiptClearsPending(){
        var pending:StudySubmission?=null;var sent=0
        compose.setContent {MaterialTheme {ReviewScreen({queue()},{queue()},{sent++;memory},{pending},{pending=it},{},{})}}
        compose.onNodeWithTag("review_question").assertIsDisplayed();compose.onNodeWithTag("review_answer").assertDoesNotExist()
        compose.onNodeWithTag("review_rate_GOOD").assertDoesNotExist()
        compose.onNodeWithTag("review_reveal").performClick();compose.onNodeWithTag("review_answer").assertTextEquals("私有答案")
        compose.onNodeWithTag("review_rate_GOOD").performScrollTo().performClick()
        compose.waitForIdle();assertEquals(1,sent);assertNull(pending);compose.onNodeWithTag("review_receipt").assertExists()
    }
    @Test fun lostResponseKeepsExactRequestForExplicitRetry(){
        var pending:StudySubmission?=null;val sent=mutableListOf<StudySubmission>()
        compose.setContent {MaterialTheme {ReviewScreen({queue()},{queue()},{sent+=it;if(sent.size==1)throw java.io.IOException();memory},{pending},{pending=it},{},{})}}
        compose.onNodeWithTag("review_reveal").performClick();compose.onNodeWithTag("review_rate_GOOD").performScrollTo().performClick()
        compose.onNodeWithTag("review_retry").performScrollTo().performClick();compose.waitForIdle()
        assertEquals(2,sent.size);assertEquals(sent[0],sent[1]);assertNull(pending)
    }
    @Test fun restoredPendingDoesNotAutomaticallySend(){
        val pending=StudySubmission(3,1,UUID.randomUUID().toString(),StudyRating.AGAIN,null);var sent=0
        compose.setContent {MaterialTheme {ReviewScreen({queue()},{queue()},{sent++;memory},{pending},{},{},{})}}
        compose.onNodeWithTag("review_retry").assertExists();compose.waitForIdle();assertEquals(0,sent)
    }
    @Test fun durableJournalScopesOwnerAndBackendAndClearsOnLogout(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        ReviewPendingStore.clearAll(ctx)
        val a=ReviewPendingStore(ctx,123,"https://fixture.invalid");val value=StudySubmission(3,1,UUID.randomUUID().toString(),StudyRating.GOOD,null)
        a.save(value);assertEquals(value,ReviewPendingStore(ctx,123,"https://fixture.invalid").read())
        assertNull(ReviewPendingStore(ctx,124,"https://fixture.invalid").read());assertNull(ReviewPendingStore(ctx,123,"https://other.invalid").read())
        ReviewPendingStore.clearAll(ctx);assertNull(a.read())
    }
}
