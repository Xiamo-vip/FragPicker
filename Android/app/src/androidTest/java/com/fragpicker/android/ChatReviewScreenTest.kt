package com.fragpicker.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.feature.review.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ChatReviewScreenTest {
    @get:Rule val ui=createComposeRule()
    @Test fun explicitConsentEditedSaveJournalAndStudyNavigation(){
        var stored:ChatReviewPending?=null;var posts=0;var saved=false;var study=false
        val client=ChatReviewClient{m,_,b->if(m=="GET")ChatReviewFixtures.view(saved=if(saved)9 else null) else{
            posts++;assertNotNull(stored);assertEquals(stored!!.payload,b.toString());assertEquals("审核后的问题",b!!.getJSONObject("editedDraft").getString("question"));saved=true;ChatReviewFixtures.receipt(stored!!)}}
        ui.setContent{MaterialTheme{ChatReviewScreen(client,7,42,{stored},{stored=it},{},{},{study=true})}}
        ui.onNodeWithTag("chat_review_edit_0").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").assertIsNotEnabled();assertEquals(0,posts)
        ui.onNodeWithTag("generation_edit_question").performTextReplacement("审核后的问题");ui.onNodeWithTag("generation_approve_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").performClick()
        ui.onNodeWithTag("chat_review_notice").performScrollTo().assertTextContains("卡片 9 已保存",substring=true);assertNull(stored);assertEquals(1,posts)
        ui.onNodeWithTag("chat_review_saved_0").performScrollTo().assertExists();ui.onNodeWithTag("chat_review_edit_0").assertDoesNotExist()
        ui.onNodeWithTag("chat_review_study").performScrollTo().performClick();assertTrue(study)
    }
    @Test fun restartRecoveryDoesNotPostUntilExplicitRetryAndKeepsUuidAfterFailure(){
        val p=ChatReviewFixtures.pending();var stored:ChatReviewPending?=p;val sent=mutableListOf<String>()
        val client=ChatReviewClient{m,_,b->if(m=="GET")ChatReviewFixtures.view() else{sent+=b.toString();throw java.io.IOException("response lost")}}
        ui.setContent{MaterialTheme{ChatReviewScreen(client,7,42,{ChatReviewPending.read(stored!!.json())},{stored=it},{},{},{})}}
        ui.onNodeWithTag("chat_review_pending").assertExists();assertTrue(sent.isEmpty());ui.onNodeWithTag("chat_review_edit_0").performScrollTo().assertIsNotEnabled()
        repeat(2){ui.onNodeWithTag("chat_review_retry").performScrollTo().performClick();ui.onNodeWithTag("chat_review_error").assertExists()}
        assertEquals(listOf(p.payload,p.payload),sent);assertEquals(p,stored)
    }
    @Test fun journalFailurePreventsPostAndLeavesEditorForCorrection(){
        var posts=0;val client=ChatReviewClient{m,_,_->if(m=="POST"){posts++;error("unexpected post")}else ChatReviewFixtures.view()}
        ui.setContent{MaterialTheme{ChatReviewScreen(client,7,42,{null},{throw java.io.IOException("disk full fixture")},{},{},{})}}
        ui.onNodeWithTag("chat_review_edit_0").performScrollTo().performClick();ui.onNodeWithTag("generation_approve_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").performClick()
        ui.onNodeWithTag("generation_operation_error").performScrollTo().assertExists();assertEquals(0,posts);ui.onNodeWithTag("generation_approve").assertExists()
    }
    @Test fun staleDataIsNotEditableAndDoesNotOfferPlayback(){
        var posts=0;var video=0L
        val client=ChatReviewClient{m,_,_->if(m=="POST")posts++;ChatReviewFixtures.view(status="STALE")}
        ui.setContent{MaterialTheme{ChatReviewScreen(client,7,42,{null},{},{},{video=it.fragmentId},{})}}
        ui.onNodeWithTag("chat_review_unavailable").assertExists();ui.onNodeWithTag("chat_review_edit_0").assertDoesNotExist();assertEquals(0,posts);assertEquals(0L,video)
    }
    @Test fun discardOnlyClearsLocalJournalAfterExplicitConfirmation(){
        var stored:ChatReviewPending?=ChatReviewFixtures.pending();var posts=0
        val client=ChatReviewClient{m,_,_->if(m=="POST")posts++;ChatReviewFixtures.view(saved=9)}
        ui.setContent{MaterialTheme{ChatReviewScreen(client,7,42,{stored},{stored=it},{},{},{})}}
        ui.onNodeWithTag("chat_review_discard").performScrollTo().performClick();assertNotNull(stored);assertEquals(0,posts)
        ui.onNodeWithTag("chat_review_discard_confirm").performClick();ui.onNodeWithTag("chat_review_pending").assertDoesNotExist();assertNull(stored);assertEquals(0,posts)
    }
    @Test fun sixKindsCanBeEditedAndConfirmedWithBoundProvenance(){
        // Shared editor exercised for image/code/choice/boolean/cloze too; no synthetic job provenance.
        var index by androidx.compose.runtime.mutableIntStateOf(0);val sent=mutableListOf<ChatReviewPending>();var pending:ChatReviewPending?=null
        val client=ChatReviewClient{m,_,_->if(m=="GET")ChatReviewFixtures.view(ChatReviewFixtures.kinds[index]) else{sent+=pending!!;ChatReviewFixtures.receipt(pending!!)}}
        ui.setContent{MaterialTheme{androidx.compose.runtime.key(index){ChatReviewScreen(client,7,42,{null},{pending=it},{},{},{})}}}
        for(i in ChatReviewFixtures.kinds.indices){
            ui.runOnIdle{index=i};ui.onNodeWithTag("chat_review_edit_0").performScrollTo().performClick()
            ui.onNodeWithTag("generation_approve").assertIsNotEnabled();ui.onNodeWithTag("generation_approve_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").performClick()
            ui.onNodeWithTag("chat_review_notice").performScrollTo().assertExists();assertEquals(ChatReviewFixtures.kinds[i],sent.last().body().getJSONObject("editedDraft").getString("kind"))
        };assertEquals(6,sent.size)
    }
    @Test fun currentPlaybackUsesOwnedVideoAndExactOriginalInterval(){
        var dest:com.fragpicker.android.core.ui.VideoDestination?=null;var posts=0
        val client=ChatReviewClient{m,_,_->if(m=="POST")posts++;ChatReviewFixtures.view()}
        ui.setContent{MaterialTheme{ChatReviewScreen(client,7,42,{null},{},{},{dest=it},{})}}
        ui.onNodeWithTag("chat_review_play").performScrollTo().performClick();assertEquals(4L,dest!!.fragmentId);assertEquals(0L,dest!!.startMs);assertEquals(5000L,dest!!.endMs);assertEquals(0,posts)
    }
    @Test fun anotherMessagePendingIntentIsNotOverwrittenOrAutoSubmitted(){
        var stored:ChatReviewPending?=ChatReviewFixtures.pending();var posts=0;val paths=mutableListOf<String>()
        val client=ChatReviewClient{m,p,_->paths+=p;if(m=="POST")posts++;ChatReviewFixtures.view()}
        ui.setContent{MaterialTheme{ChatReviewScreen(client,8,43,{stored},{stored=it},{},{},{})}}
        ui.onNodeWithTag("chat_review_edit_0").performScrollTo().assertIsNotEnabled();assertEquals(0,posts)
        ui.onNodeWithTag("chat_review_pending_source").performScrollTo().performClick();ui.waitForIdle();assertEquals(chatReviewPath(7,42),paths.last());assertEquals(42L,stored!!.turn)
    }

}
