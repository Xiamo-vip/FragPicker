package com.fragpicker.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.feature.review.*
import org.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReviewGenerationScreenTest {
    @get:Rule val ui=createComposeRule()
    private fun page()=JSONObject().put("items",JSONArray().put(GenerationFixtures.job())).put("nextAfter",JSONObject.NULL)
    @Test fun explicitQuoteAndPerCardApprovalAreRequiredAndEditedQuestionIsSent(){
        var pending:GenerationPending?=null;var generated=false;var posted:JSONObject?=null;var calls=0
        val client=ReviewGenerationClient{m,p,b,_->when{
            p.endsWith("/capabilities")->GenerationFixtures.capability(true)
            p.endsWith("/preview")->GenerationFixtures.preview()
            m=="POST" && p.endsWith("/jobs")-> {assertNotNull(pending);calls++;generated=true;GenerationFixtures.job("PENDING")}
            m=="POST" && p.endsWith("/cards")-> {assertNotNull(pending);posted=b;GenerationFixtures.receipt(b!!)}
            p.contains("/jobs?")->if(generated)page() else JSONObject().put("items",JSONArray()).put("nextAfter",JSONObject.NULL)
            else->GenerationFixtures.detail()
        }}
        ui.setContent{MaterialTheme{ReviewGenerationScreen(client,5,{pending},{pending=it},{},{})}}
        ui.onNodeWithTag("generation_submit").performScrollTo().assertIsNotEnabled();assertEquals(0,calls)
        ui.onNodeWithTag("generation_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_submit").performScrollTo().performClick()
        ui.onNodeWithTag("generation_review_0").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").assertIsNotEnabled()
        ui.onNodeWithTag("generation_edit_question").performTextReplacement("审核后的导数问题")
        ui.onNodeWithTag("generation_approve_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").performClick()
        ui.onNodeWithTag("generation_notice").performScrollTo().assertTextContains("卡片 9 已保存",substring=true)
        assertEquals("审核后的导数问题",posted!!.getJSONObject("editedDraft").getString("question"));assertNull(pending);assertEquals(1,calls)
    }
    @Test fun disabledCapabilityDoesNotSubmitAndStaleDraftsAreHidden(){
        var writes=0;val client=ReviewGenerationClient{m,p,_,_->if(m=="POST" && !p.endsWith("preview"))writes++
            when{p.endsWith("capabilities")->GenerationFixtures.capability(false);p.endsWith("preview")->GenerationFixtures.preview();p.contains("jobs?")->page();else->GenerationFixtures.detail("STALE")}}
        ui.setContent{MaterialTheme{ReviewGenerationScreen(client,5,{null},{},{},{})}}
        ui.onNodeWithTag("generation_disabled").assertExists();ui.onNodeWithTag("generation_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_submit").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithTag("generation_job_7").performScrollTo().performClick();ui.onNodeWithTag("generation_stale").performScrollTo().assertExists();ui.onNodeWithTag("generation_review_0").assertDoesNotExist();assertEquals(0,writes)
    }
    @Test fun pendingWriteIsOnlyReplayedByExplicitRetryWithOriginalUuid(){
        val original=GenerationPending.submit(GenerationPreview.read(GenerationFixtures.preview()));var stored:GenerationPending?=original;var writes=0;var key:String?=null
        val client=ReviewGenerationClient{m,p,_,k->when{p.endsWith("capabilities")->GenerationFixtures.capability(false);m=="POST" && p.endsWith("jobs")->{writes++;key=k;throw java.io.IOException("fixture")};p.contains("jobs?")->page();else->GenerationFixtures.detail()}}
        ui.setContent{MaterialTheme{ReviewGenerationScreen(client,null,{stored},{stored=it},{},{})}}
        ui.onNodeWithTag("generation_pending").assertExists();assertEquals(0,writes)
        ui.onNodeWithTag("generation_retry").performScrollTo().performClick();ui.onNodeWithTag("generation_error").assertExists();assertEquals(original.key,key);assertEquals(original,stored)
        ui.onNodeWithTag("generation_retry").performScrollTo().performClick();ui.waitUntil{writes==2};assertEquals(original,stored)
    }
    @Test fun journalFailurePreventsNetworkWriteAndKeepsPreview(){
        var writes=0;val client=ReviewGenerationClient{m,p,_,_->when{p.endsWith("capabilities")->GenerationFixtures.capability(true);p.endsWith("preview")->GenerationFixtures.preview();m=="POST"->{writes++;GenerationFixtures.job()};else->page()}}
        ui.setContent{MaterialTheme{ReviewGenerationScreen(client,5,{null},{throw java.io.IOException("disk fixture")},{},{})}}
        ui.onNodeWithTag("generation_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_submit").performScrollTo().performClick();ui.onNodeWithTag("generation_error").assertExists();ui.onNodeWithTag("generation_submit").assertExists();assertEquals(0,writes)
    }
    @Test fun cancellationRequiresConfirmationAndJournalsOriginalRevision(){
        var state="PENDING";var pending:GenerationPending?=null;var writes=0
        val client=ReviewGenerationClient{m,p,b,_->when{
            p.endsWith("capabilities")->GenerationFixtures.capability(true)
            m=="POST" && p.endsWith("cancel")->{assertEquals("CANCEL",pending!!.kind);assertEquals(2L,b!!.getLong("expectedRevision"));writes++;state="CANCELLED";GenerationFixtures.job(state)}
            p.contains("jobs?")->JSONObject().put("items",JSONArray().put(GenerationFixtures.job(state))).put("nextAfter",JSONObject.NULL)
            else->JSONObject().put("job",GenerationFixtures.job(state)).put("evidenceStatus","NOT_CHECKED").put("drafts",JSONObject.NULL)
        }}
        ui.setContent{MaterialTheme{ReviewGenerationScreen(client,null,{pending},{pending=it},{},{})}}
        ui.onNodeWithTag("generation_cancel_7").performScrollTo().performClick();assertEquals(0,writes)
        ui.onNodeWithTag("generation_cancel_confirm").performClick();ui.onNodeWithTag("generation_notice").performScrollTo().assertTextContains("取消已确认",substring=true);assertEquals(1,writes);assertNull(pending)
    }
    @Test fun savedSourcePickerOnlyPreviewsAndDoesNotSubmit(){
        var writes=0;val client=ReviewGenerationClient{m,p,_,_->when{
            p.endsWith("capabilities")->GenerationFixtures.capability(true)
            p=="/api/v1/segments"->JSONObject().put("items",JSONArray().put(JSONObject().put("id",5).put("note","导数片段"))).put("nextBefore",JSONObject.NULL)
            p.endsWith("preview")->GenerationFixtures.preview()
            m=="POST"->{writes++;GenerationFixtures.job()}
            else->JSONObject().put("items",JSONArray()).put("nextAfter",JSONObject.NULL)
        }}
        ui.setContent{MaterialTheme{ReviewGenerationScreen(client,null,{null},{},{},{})}}
        ui.onNodeWithTag("generation_choose_source").performScrollTo().performClick();ui.onNodeWithTag("generation_source_5").performClick();ui.onNodeWithTag("generation_quote").performScrollTo().assertExists();ui.onNodeWithTag("generation_submit").performScrollTo().assertIsNotEnabled();assertEquals(0,writes)
    }

    @Test fun choiceEditorUpdatesAnswerWithSelectedOptionAndRequiresReconfirmation(){
        val raw=GenerationFixtures.detail();val item=raw.getJSONObject("drafts").getJSONArray("items").getJSONObject(0);item.put("kind","MULTIPLE_CHOICE").put("options",JSONArray(listOf("瞬时变化率","收藏次数"))).put("correctIndex",0).put("answer","瞬时变化率")
        val detail=GenerationDetail.read(raw);var saved:String?=null
        ui.setContent{MaterialTheme{GenerationDraftEditor(detail,0,false,{},{saved=it})}}
        ui.onNodeWithTag("generation_correct_1").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").assertIsNotEnabled()
        ui.onNodeWithTag("generation_approve_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").performClick();val body=JSONObject(saved!!);assertEquals(1,body.getInt("correctIndex"));assertEquals("收藏次数",body.getString("answer"))
    }
    @Test fun codeEditorRejectsCodeThatIsNotInEvidenceBeforeSaving(){
        val raw=GenerationFixtures.detail();val item=raw.getJSONObject("drafts").getJSONArray("items").getJSONObject(0);item.put("kind","CODE_UNDERSTANDING").put("quote","int x = 1;").put("code","int x = 1;");item.getJSONObject("source").put("text","int x = 1;")
        val detail=GenerationDetail.read(raw);var calls=0
        ui.setContent{MaterialTheme{GenerationDraftEditor(detail,0,false,{},{calls++})}}
        ui.onNodeWithTag("generation_edit_code").performScrollTo().performTextReplacement("int y = 2;");ui.onNodeWithTag("generation_approve_consent").performScrollTo().performClick();ui.onNodeWithTag("generation_approve").performClick()
        ui.onNodeWithTag("generation_edit_error").performScrollTo().assertExists();assertEquals(0,calls)
    }

}
