package com.fragpicker.android

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.feature.review.*
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.awaitCancellation
import org.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FeynmanScreenTest {
    @get:Rule val ui=createComposeRule()
    // Wait for async content and IME-driven viewport changes, not a fixed sleep or a whole-test retry.
    private fun scroll(tag:String){ui.waitUntil(10_000){runCatching{ui.onNodeWithTag("feynman_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun click(tag:String){scroll(tag);ui.onNodeWithTag(tag).assertIsEnabled().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick){it()}}
    private fun type(){scroll("feynman_input");ui.onNodeWithTag("feynman_input").performTextInput(FeynmanFixtures.learner)}
    private fun preview(){type();click("feynman_preview");scroll("feynman_quote");ui.onNodeWithTag("feynman_quote").assertExists()}
    @Test fun textEvidenceAndFeeConsentPrecedeJournaledSubmitAndExactSourcePlayback(){
        var pending:FeynmanPending?=null;var submitted=false;var writes=0;var destination:VideoDestination?=null
        val client=FeynmanClient{m,p,b,k->when{
            p.endsWith("capabilities")->FeynmanFixtures.capability(true)
            p.endsWith("preview")->FeynmanFixtures.preview(b!!.getString("learnerText"))
            m=="POST"->{assertEquals("SUBMIT",pending!!.kind);assertEquals(k,pending!!.key);assertEquals(FeynmanFixtures.learner,b!!.getString("learnerText"));writes++;submitted=true;FeynmanFixtures.job()}
            p.contains("jobs?")->FeynmanFixtures.page(if(submitted)"SUCCEEDED" else null)
            else->FeynmanFixtures.detail()
        }}
        ui.setContent{MaterialTheme{FeynmanScreen(client,5,{pending},{pending=it},{},{destination=it})}}
        preview();scroll("feynman_submit");ui.onNodeWithTag("feynman_submit").assertIsNotEnabled();assertEquals(0,writes)
        click("feynman_consent");click("feynman_submit");scroll("feynman_feedback_covered_0");ui.onNodeWithTag("feynman_feedback_covered_0").assertTextEquals("复述与原文相关，请回看核对条件。");assertEquals(1,writes);assertNull(pending)
        click("feynman_play_covered_0");assertEquals(VideoDestination(4,0,1000),destination)
    }
    @Test fun editingExplanationInvalidatesPreviewAndConsentWithoutAnyWrite(){
        var writes=0;var previews=0;val client=FeynmanClient{m,p,b,_->when{p.endsWith("capabilities")->FeynmanFixtures.capability(true);p.endsWith("preview")->{previews++;FeynmanFixtures.preview(b!!.getString("learnerText"))};m=="POST"->{writes++;FeynmanFixtures.job()};else->FeynmanFixtures.page()}}
        ui.setContent{MaterialTheme{FeynmanScreen(client,5,{null},{},{},{})}};preview();click("feynman_consent");scroll("feynman_input");ui.onNodeWithTag("feynman_input").performTextReplacement(FeynmanFixtures.learner+"补充")
        click("feynman_preview");scroll("feynman_submit");ui.onNodeWithTag("feynman_submit").assertIsNotEnabled();assertEquals(2,previews);assertEquals(0,writes)
    }
    @Test fun sourcePickerDoesNotSendTextOrCreateTasksUntilUserRequestsPreview(){
        var previews=0;var writes=0;val client=FeynmanClient{m,p,b,_->when{p.endsWith("capabilities")->FeynmanFixtures.capability(true);p=="/api/v1/segments"->JSONObject().put("items",JSONArray().put(JSONObject().put("id",5).put("note","导数片段"))).put("nextBefore",JSONObject.NULL);p.endsWith("preview")->{previews++;FeynmanFixtures.preview(b!!.getString("learnerText"))};m=="POST"->{writes++;FeynmanFixtures.job()};else->FeynmanFixtures.page()}}
        ui.setContent{MaterialTheme{FeynmanScreen(client,null,{null},{},{},{})}};click("feynman_choose_source");ui.onNodeWithTag("feynman_source_5").performClick();assertEquals(0,previews);preview();assertEquals(1,previews);assertEquals(0,writes)
    }
    @Test fun unknownAcknowledgementSurvivesRecreationAndOnlyExplicitRetryReusesOriginalKey(){
        var pending:FeynmanPending?=null;var epoch by mutableIntStateOf(0);val keys=mutableListOf<String?>();var done=false
        val client=FeynmanClient{m,p,b,k->when{p.endsWith("capabilities")->FeynmanFixtures.capability(true);p.endsWith("preview")->FeynmanFixtures.preview(b!!.getString("learnerText"));m=="POST"->{keys+=k;if(keys.size==1)throw java.io.IOException("fixture lost acknowledgement");done=true;FeynmanFixtures.job()};p.contains("jobs?")->FeynmanFixtures.page(if(done)"SUCCEEDED" else null);else->FeynmanFixtures.detail()}}
        ui.setContent{MaterialTheme{key(epoch){FeynmanScreen(client,5,{pending},{pending=it},{},{})}}};preview();click("feynman_consent");click("feynman_submit");scroll("feynman_pending");assertEquals(1,keys.size);val first=pending!!.key
        ui.runOnIdle{epoch++};scroll("feynman_pending");assertEquals(1,keys.size);click("feynman_retry");scroll("feynman_feedback_covered_0");assertEquals(listOf(first,first),keys);assertNull(pending)
    }
    @Test fun cancellationRequiresDialogConfirmationAndKeepsVersionedIntent(){
        var pending:FeynmanPending?=null;var state="PENDING";var writes=0
        val client=FeynmanClient{m,p,b,_->when{p.endsWith("capabilities")->FeynmanFixtures.capability(true);m=="POST"->{assertEquals("CANCEL",pending!!.kind);assertEquals(2,b!!.getInt("expectedRevision"));writes++;state="CANCELLED";FeynmanFixtures.job(state)};p.contains("jobs?")->FeynmanFixtures.page(state);else->FeynmanFixtures.detail(state)}}
        ui.setContent{MaterialTheme{FeynmanScreen(client,null,{pending},{pending=it},{},{})}};click("feynman_cancel_7");assertEquals(0,writes);ui.onNodeWithTag("feynman_cancel_confirm").performClick();scroll("feynman_notice");ui.onNodeWithTag("feynman_notice").assertTextContains("取消已确认",substring=true);assertEquals(1,writes);assertNull(pending)
    }
    @Test fun disabledFeatureAndStaleFeedbackDoNotPermitNewWritesOrShowOldAdvice(){
        var writes=0;val client=FeynmanClient{m,p,b,_->when{p.endsWith("capabilities")->FeynmanFixtures.capability(false);p.endsWith("preview")->FeynmanFixtures.preview(b!!.getString("learnerText"),false);m=="POST"->{writes++;FeynmanFixtures.job()};p.contains("jobs?")->FeynmanFixtures.page("SUCCEEDED");else->FeynmanFixtures.detail(evidence="STALE")}}
        ui.setContent{MaterialTheme{FeynmanScreen(client,5,{null},{},{},{})}};preview();scroll("feynman_submit");ui.onNodeWithTag("feynman_submit").assertIsNotEnabled();click("feynman_job_7");scroll("feynman_stale");ui.onNodeWithTag("feynman_stale").assertExists();ui.onNodeWithTag("feynman_feedback_covered_0").assertDoesNotExist();assertEquals(0,writes)
    }
    @Test fun corruptJournalBlocksWritesUntilAnExplicitLocalClear(){
        var cleared=false;var writes=0;val client=FeynmanClient{m,p,_,_->if(p.endsWith("capabilities"))FeynmanFixtures.capability(true) else{if(m=="POST")writes++;FeynmanFixtures.page()}}
        ui.setContent{MaterialTheme{FeynmanScreen(client,5,{error("corrupt private journal")},{assertNull(it);cleared=true},{},{})}}
        scroll("feynman_pending");ui.onNodeWithTag("feynman_retry").assertDoesNotExist();click("feynman_discard");assertFalse(cleared);ui.onNodeWithTag("feynman_discard_confirm").performClick();scroll("feynman_input");ui.onNodeWithTag("feynman_input").assertIsEnabled();assertTrue(cleared);assertEquals(0,writes)
    }
    @Test fun ownerChangeCancelsSuspendedOldWriteAndDoesNotReplayOrExposeOldJournal(){
        var owner by mutableLongStateOf(1);val journals=mutableMapOf<Long,FeynmanPending?>();var writes=0;var cancelled=false
        ui.setContent{val current=owner;val client=remember(current){FeynmanClient{m,p,b,_->when{p.endsWith("capabilities")->FeynmanFixtures.capability(true);p.endsWith("preview")->FeynmanFixtures.preview(b!!.getString("learnerText"));m=="POST"->{writes++;try{awaitCancellation()}finally{cancelled=true}};else->FeynmanFixtures.page()}}};MaterialTheme{key(current){FeynmanScreen(client,5,{journals[current]},{journals[current]=it},{},{})}}}
        preview();click("feynman_consent");click("feynman_submit");ui.waitUntil(30_000){writes==1};ui.runOnIdle{owner=2};ui.waitUntil(30_000){cancelled};scroll("feynman_input");ui.onNodeWithTag("feynman_pending").assertDoesNotExist();assertEquals("",ui.onNodeWithTag("feynman_input").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text);assertEquals(1,writes);assertNotNull(journals[1]);assertNull(journals[2])
    }
    @Test fun darkLargeTextLayoutKeepsHistoricalInsufficientFeedbackReadableWithoutMasteryClaim(){
        val client=FeynmanClient{_,p,_,_->when{p.endsWith("capabilities")->FeynmanFixtures.capability(true);p.contains("jobs?")->FeynmanFixtures.page("SUCCEEDED");else->FeynmanFixtures.detail().put("feedback",FeynmanFixtures.result(true))}}
        ui.setContent{CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density,1.6f)){MaterialTheme(colorScheme=darkColorScheme()){FeynmanScreen(client,null,{null},{},{},{})}}};click("feynman_job_7");scroll("feynman_insufficient");ui.onNodeWithTag("feynman_insufficient").assertTextContains("不表示已经掌握",substring=true)
    }
}
