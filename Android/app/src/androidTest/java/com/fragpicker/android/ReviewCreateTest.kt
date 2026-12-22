package com.fragpicker.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.review.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class ReviewCreateTest {
    @get:Rule val compose=createComposeRule()
    private fun receipt(d:CardDraft)=StudyCard(9,4,d.segment,1,100,1000,d.question,d.answer)
    @Test fun explicitCreateUsesSavedSegmentAndClearsOnlyAfterReceipt(){
        var pending:CardDraft?=null;var done=false
        compose.setContent{MaterialTheme{ReviewCreateDialog(7,{pending},{pending=it},{receipt(it)},{},{done=true})}}
        compose.onNodeWithTag("review_create_question").performTextInput("检索问题")
        compose.onNodeWithTag("review_create_answer").performTextInput("检索答案")
        compose.onNodeWithTag("review_create_submit").performClick();compose.waitForIdle();assertTrue(done);assertNull(pending)
    }
    @Test fun lostReceiptRetriesIdenticalCreationInsteadOfNewUuid(){
        val original=CardDraft(7,UUID.randomUUID().toString(),"原问题","原答案");var pending:CardDraft?=original;val requests=mutableListOf<CardDraft>()
        compose.setContent{MaterialTheme{ReviewCreateDialog(8,{pending},{pending=it},{requests+=it;if(requests.size==1)throw java.io.IOException();receipt(it)},{},{})}}
        compose.waitForIdle();assertTrue(requests.isEmpty())
        compose.onNodeWithTag("review_create_submit").performClick();compose.waitForIdle()
        compose.onNodeWithTag("review_create_submit").performClick();compose.waitForIdle();assertEquals(listOf(original,original),requests);assertNull(pending)
    }
    @Test fun creationJournalPersistsAndIsolatesOwnerBackendAndLogout(){
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext;CardDraftStore.clearAll(ctx)
        val d=CardDraft(3000000000,UUID.randomUUID().toString(),"问题","答案");val store=CardDraftStore(ctx,10,"https://fixture.invalid")
        store.save(d);assertEquals(d,CardDraftStore(ctx,10,"https://fixture.invalid").read());assertNull(CardDraftStore(ctx,11,"https://fixture.invalid").read());assertNull(CardDraftStore(ctx,10,"https://other.invalid").read())
        ReviewPendingStore.clearAll(ctx);assertNull(store.read());assertFalse(d.toString().contains("答案"))
    }
}
