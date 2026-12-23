package com.fragpicker.android

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.action.*
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class ActionAiScreenTest {
    @get:Rule val ui=createComposeRule()
    private val journal=ActionAiMemoryJournal();private val writes=mutableListOf<ActionAiPending>()
    private var exists=false;private var enabled=true;private var stale=false;private var state="SUCCEEDED";private var empty=false;private var offline=false
    private var afterWrite:suspend(ActionAiPending)->Unit={}
    private val client=ActionAiClient{m,p,b,_->
        if(offline)throw java.io.IOException("offline")
        when{
            p.endsWith("capabilities")->ActionAiFixtures.caps(enabled)
            p.endsWith("preview")->ActionAiFixtures.preview(b!!.getString("goal"),enabled)
            p.startsWith("/api/v1/segments")->ActionFixtures.page(JSONObject().put("id",7).put("note","来源片段"))
            m=="GET" && p.contains("?")->if(exists)ActionAiFixtures.page(ActionAiFixtures.job(state)) else ActionAiFixtures.page()
            m=="GET"->ActionAiFixtures.detail(if(stale)"STALE" else if(state=="SUCCEEDED")"CURRENT" else "NOT_CHECKED",state,empty)
            else->{val op=journal.read()!!;writes+=op;afterWrite(op);when(op.kind){"APPROVE"->ActionAiFixtures.receipt(b!!);"CANCEL"->{state="CANCELLED";ActionAiFixtures.job("CANCELLED")};else->{exists=true;ActionAiFixtures.job(state)}}}
        }
    }
    private fun scroll(tag:String){ui.waitUntil(30_000){runCatching{ui.onNodeWithTag("action_ai_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun direct(tag:String){ui.waitUntil(30_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun fill(tag:String,value:String,editor:Boolean=false){if(editor)ui.onNodeWithTag("action_ai_editor").performScrollToNode(hasTestTag(tag)) else scroll(tag);ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString(value))}}
    private fun editorClick(tag:String){ui.onNodeWithTag("action_ai_editor").performScrollToNode(hasTestTag(tag));direct(tag)}
    private fun show(segment:Long?=7,play:(VideoDestination)->Unit={},open:(Long)->Unit={}){ui.setContent{MaterialTheme{ActionAiScreen(client,journal,segment,{},play,open)}};click("action_ai_refresh")}
    private fun preview(){click("action_ai_preview");scroll("action_ai_submit")}
    private fun generate(){preview();click("action_ai_consent");click("action_ai_submit");scroll("action_ai_quote_0")}
    @Test fun twoConfirmationsAndEditableConditionsCreateOnlyOpenTask(){show();preview();ui.onNodeWithTag("action_ai_submit").assertIsNotEnabled();assertTrue(writes.isEmpty());click("action_ai_consent");click("action_ai_submit");scroll("action_ai_quote_0");assertEquals(listOf("SUBMIT"),writes.map{it.kind});click("action_ai_edit_0");ui.onNodeWithTag("action_ai_approve").assertIsNotEnabled();fill("action_ai_title","我确认的练习",true);fill("action_ai_due","2027-01-01",true);editorClick("action_ai_approve_consent");direct("action_ai_approve");scroll("action_ai_open_0");assertEquals(listOf("SUBMIT","APPROVE"),writes.map{it.kind});assertTrue(writes.last().body().getString("editedDescription").contains("适用条件"));assertEquals("我确认的练习",writes.last().body().getString("editedTitle"));assertNull(journal.value)}
    @Test fun sourceAndGoalChangesInvalidateQuoteAndGenerationConsent(){show();preview();click("action_ai_consent");fill("action_ai_goal","练习新方向");ui.onNodeWithTag("action_ai_submit").assertDoesNotExist();preview();ui.onNodeWithTag("action_ai_submit").assertIsNotEnabled();click("action_ai_choose");direct("action_ai_choice_7");ui.onNodeWithTag("action_ai_source_0").assertDoesNotExist();assertTrue(writes.isEmpty())}
    @Test fun historyAndRecreationNeverAutomaticallySubmit(){exists=true;var epoch by mutableIntStateOf(0);ui.setContent{MaterialTheme{key(epoch){ActionAiScreen(client,journal,7,{},{},{})}}};click("action_ai_job_11");scroll("action_ai_quote_0");ui.runOnIdle{epoch++};click("action_ai_job_11");scroll("action_ai_quote_0");assertTrue(writes.isEmpty())}
    @Test fun lostAcknowledgementKeepsSameUuidAndBodyUntilExplicitRetry(){var epoch by mutableIntStateOf(0);afterWrite={if(writes.size==1){exists=true;throw java.io.IOException("lost ack")}};ui.setContent{MaterialTheme{key(epoch){ActionAiScreen(client,journal,7,{},{},{})}}};preview();click("action_ai_consent");click("action_ai_submit");scroll("action_ai_pending");val p=journal.value!!;ui.runOnIdle{epoch++};scroll("action_ai_pending");assertEquals(1,writes.size);click("action_ai_retry");scroll("action_ai_quote_0");assertEquals(p,writes[1]);assertNull(journal.value)}
    @Test fun staleSourceHidesQuotesAndDisablesApproval(){exists=true;show();click("action_ai_job_11");scroll("action_ai_quote_0");ui.runOnIdle{stale=true};click("action_ai_refresh");scroll("action_ai_evidence_status");ui.onNodeWithTag("action_ai_quote_0").assertDoesNotExist();ui.onNodeWithTag("action_ai_edit_0").assertDoesNotExist();assertTrue(writes.isEmpty())}
    @Test fun disabledGenerationKeepsReadOnlyHistoryAndPricePreview(){enabled=false;exists=true;show();preview();click("action_ai_consent");scroll("action_ai_submit");ui.onNodeWithTag("action_ai_submit").assertIsNotEnabled();click("action_ai_job_11");scroll("action_ai_quote_0");assertTrue(writes.isEmpty())}
    @Test fun corruptJournalAndFailedPersistencePreventNetworkWrites(){journal.broken=true;show();preview();ui.onNodeWithTag("action_ai_submit").assertIsNotEnabled();click("action_ai_discard");direct("action_ai_discard_confirm");journal.failPut=true;preview();click("action_ai_consent");click("action_ai_submit");scroll("action_ai_error");assertTrue(writes.isEmpty());assertNull(journal.value)}
    @Test fun conflictRetainsOriginalIntentAndDiscardDoesNotMutateServer(){journal.value=ActionAiPending.submit(ActionAiPreview.read(ActionAiFixtures.preview(),""));afterWrite={throw AuthApiFailure(409,"ACTION_SOURCE_CHANGED")};show();val p=journal.value;assertTrue(writes.isEmpty());click("action_ai_retry");scroll("action_ai_error");assertEquals(p,journal.value);click("action_ai_discard");direct("action_ai_discard_confirm");assertNull(journal.value);assertEquals(1,writes.size)}
    @Test fun cancellationRequiresOwnConfirmationAndPersistsVersion(){exists=true;state="PENDING";show();click("action_ai_job_11");click("action_ai_cancel_job");assertTrue(writes.isEmpty());direct("action_ai_cancel_confirm");scroll("action_ai_status");ui.onNodeWithTag("action_ai_status").assertTextContains("已取消",substring=true);assertEquals("CANCEL",writes.single().kind);assertEquals(2,writes.single().body().getInt("expectedRevision"))}
    @Test fun emptyAndUnknownResultsDoNotInventSuggestionsOrRetry(){exists=true;empty=true;show();click("action_ai_job_11");scroll("action_ai_no_suggestion");ui.runOnIdle{state="UNKNOWN"};click("action_ai_refresh");scroll("action_ai_status");ui.onNodeWithTag("action_ai_status").assertTextContains("不自动重发",substring=true);ui.onNodeWithTag("action_ai_edit_0").assertDoesNotExist();assertTrue(writes.isEmpty())}
    @Test fun playbackAndSavedTaskNavigationUseActualIds(){var target:VideoDestination?=null;var task:Long?=null;show(play={target=it},open={task=it});generate();click("action_ai_play_0");assertEquals(VideoDestination(4,0,3000),target);click("action_ai_edit_0");editorClick("action_ai_approve_consent");direct("action_ai_approve");click("action_ai_open_0");assertEquals(9L,task);assertEquals(2,writes.size)}
    @Test fun editedFieldsResetSecondConsentAndInvalidDateDoesNotWrite(){show();generate();click("action_ai_edit_0");editorClick("action_ai_approve_consent");fill("action_ai_due","bad-date",true);ui.onNodeWithTag("action_ai_approve").assertIsNotEnabled();editorClick("action_ai_approve_consent");direct("action_ai_approve");assertEquals(1,writes.size);direct("action_ai_editor_close")}
    @Test fun ownerSwitchCancelsInFlightAndKeepsOldJournalPrivate(){var owner by mutableIntStateOf(1);var cancelled=false;val other=ActionAiMemoryJournal();afterWrite={try{awaitCancellation()}finally{cancelled=true}};ui.setContent{MaterialTheme{key(owner){ActionAiScreen(client,if(owner==1)journal else other,7,{},{},{})}}};preview();click("action_ai_consent");click("action_ai_submit");ui.waitUntil(30_000){writes.size==1};ui.runOnIdle{owner=2};ui.waitUntil(30_000){cancelled};scroll("action_ai_empty");assertNotNull(journal.value);assertNull(other.value)}
    @Test fun darkLargeFontOfflineAndGlobalPickerStayHonestAndScrollable(){ui.setContent{MaterialTheme(colorScheme=darkColorScheme()){val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,1.6f)){ActionAiScreen(client,journal,null,{},{},{})}}};click("action_ai_choose");direct("action_ai_choice_7");preview();scroll("action_ai_source_0");ui.runOnIdle{offline=true};click("action_ai_refresh");scroll("action_ai_error");ui.onNodeWithTag("action_ai_empty").assertDoesNotExist();assertTrue(writes.isEmpty())}
    @Test fun bottomNavigationInsetKeepsLastApprovalButtonReachable(){
        exists=true
        ui.setContent{MaterialTheme{CompositionLocalProvider(LocalNavigationInset provides 140.dp){ActionAiScreen(client,journal,7,{},{},{})}}}
        click("action_ai_job_11");scroll("action_ai_edit_0")
        assertTrue(ui.onRoot().fetchSemanticsNode().boundsInRoot.bottom-ui.onNodeWithTag("action_ai_list").fetchSemanticsNode().boundsInRoot.bottom>100f)
        // Real touch scroll and click rather than invoking the semantics action under an overlay.
        repeat(3){ui.onNodeWithTag("action_ai_list").performTouchInput{swipeUp()}}
        ui.onNodeWithTag("action_ai_edit_0").assertIsDisplayed().performClick()
        ui.onNodeWithTag("action_ai_approve").assertIsNotEnabled();assertTrue(writes.isEmpty())
    }

}
