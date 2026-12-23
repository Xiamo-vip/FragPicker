package com.fragpicker.android

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.action.*
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class ActionScreenTest {
    @get:Rule val ui=createComposeRule()
    private val journal=ActionMemoryJournal();private val writes=mutableListOf<ActionPending>();private var exists=false;private var revision=1L;private var done=false;private var stale=false;private var local=false;private var enabled=true
    private var afterWrite:suspend(ActionPending)->Unit={}
    private val client=ActionClient{m,p,_->when{
        p.endsWith("capabilities")->ActionFixtures.caps(enabled)
        p.endsWith("/progress")->ActionFixtures.counts()
        p.endsWith("/suggestions/preview")->ActionFixtures.draft()
        p.endsWith("/preview")->ActionFixtures.source()
        p.startsWith("/api/v1/segments")->ActionFixtures.page(JSONObject().put("id",7).put("note","项目练习"))
        m=="GET" && p.contains("?")->if(exists)ActionFixtures.page(ActionFixtures.task(revision,done,local)) else ActionFixtures.page()
        m=="GET"->ActionFixtures.detail(revision,done,stale,local)
        else->{val op=journal.read()!!;writes+=op;when(op.kind){"CREATE"->exists=true;"APPROVE"->{exists=true;local=true};"STATUS"->{done=op.body().getBoolean("completed");revision++};"EDIT"->revision++;"SOURCE"->{stale=false;revision++};"DELETE"->exists=false};afterWrite(op);if(op.kind=="DELETE")JSONObject() else JSONObject().put("reused",false).put("applied",true).put("receiptRevision",revision).put("detail",ActionFixtures.detail(revision,done,stale,local))}
    }}
    private fun scroll(tag:String){ui.waitUntil(30_000){runCatching{ui.onNodeWithTag("actions_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun direct(tag:String){ui.waitUntil(30_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun fill(tag:String,value:String){scroll(tag);ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString(value))}}
    private fun show(play:(VideoDestination)->Unit={}){ui.setContent{MaterialTheme{ActionScreen(client,journal,7,{},play)}};click("actions_refresh")}
    private fun new(){click("actions_new");scroll("actions_form");fill("actions_title_input","练习创建项目")}
    private fun save(){new();click("actions_save");assertTrue(writes.isEmpty());direct("actions_confirm");scroll("actions_title")}
    @Test fun manualCreationKeepsEvidenceDateAndRequiresExplicitConfirmation(){show();new();fill("actions_description","核对环境再实践");fill("actions_due","2027-01-01");click("actions_save");assertTrue(writes.isEmpty());direct("actions_confirm");scroll("actions_title");assertEquals("CREATE",writes.single().kind);assertEquals("2027-01-01",writes.single().body().getString("dueDate"));assertNull(journal.value)}
    @Test fun readonlyLocalCandidatesOnlyFillDraftAndNeverAutoCreate(){show();new();click("actions_suggest");scroll("actions_quote_0");ui.onNodeWithTag("actions_quote_0").assertTextContains("先创建一个项目。",substring=true);click("actions_pick_0");assertTrue(writes.isEmpty());click("actions_save");assertTrue(writes.isEmpty());direct("actions_confirm");scroll("actions_title");assertEquals("APPROVE",writes.single().kind);assertEquals("c".repeat(64),writes.single().body().getString("candidateFingerprint"))}
    @Test fun completeRequiresResultAndReopenAndDeleteHaveIndependentConfirmations(){show();save();click("actions_complete");scroll("actions_error");assertEquals(1,writes.size);fill("actions_result","实际练习已完成");click("actions_complete");assertEquals(1,writes.size);direct("actions_confirm");scroll("actions_status");ui.onNodeWithTag("actions_status").assertTextContains("已完成",substring=true);click("actions_complete");direct("actions_confirm");scroll("actions_status");ui.onNodeWithTag("actions_status").assertTextContains("待实践",substring=true);click("actions_delete");direct("actions_confirm");scroll("actions_empty");assertEquals(listOf("CREATE","STATUS","STATUS","DELETE"),writes.map{it.kind})}
    @Test fun editsDateDescriptionAndResultAreConfirmedWithoutCompletion(){exists=true;show();click("actions_open_9");fill("actions_title_input","修改后的练习");fill("actions_description","补充条件");fill("actions_due","");fill("actions_result","实践中的观察");click("actions_edit");assertTrue(writes.isEmpty());direct("actions_confirm");scroll("actions_notice");assertEquals("EDIT",writes.single().kind);assertTrue(writes.single().body().isNull("dueDate"));assertFalse(done)}
    @Test fun sourcePlaybackKeepsVideoAndExactSelectedRange(){var target:VideoDestination?=null;show{target=it};new();click("actions_play");assertEquals(VideoDestination(4,1000,2000),target);assertTrue(writes.isEmpty())}
    @Test fun staleSourcesHideOldQuotesAndNeedExplicitReconfirmationBeforeCompletion(){exists=true;stale=true;show();click("actions_open_9");scroll("actions_stale");scroll("actions_complete");ui.onNodeWithTag("actions_complete").assertIsNotEnabled();ui.onNodeWithTag("actions_evidence_0").assertDoesNotExist();click("actions_rebind_preview");scroll("actions_evidence_0");assertTrue(writes.isEmpty());click("actions_rebind");assertTrue(writes.isEmpty());direct("actions_confirm");scroll("actions_complete");ui.onNodeWithTag("actions_complete").assertIsEnabled();assertEquals("SOURCE",writes.single().kind)}
    @Test fun lostAckSurvivesRecreationWithoutAutomaticRetryOrNewUuid(){var epoch by mutableIntStateOf(0);afterWrite={if(writes.size==1)throw java.io.IOException("lost ack")};ui.setContent{MaterialTheme{key(epoch){ActionScreen(client,journal,7,{},{})}}};new();click("actions_save");direct("actions_confirm");ui.waitUntil(30_000){writes.size==1 && journal.value!=null};val p=journal.value!!;direct("actions_cancel");ui.runOnIdle{epoch++};scroll("actions_pending");assertEquals(1,writes.size);click("actions_retry");scroll("actions_title");assertEquals(p,writes[1]);assertNull(journal.value)}
    @Test fun conflictNeverRebasesPendingAndDiscardDoesNotUndoServer(){journal.value=ActionPending.create(ActionSource.read(ActionFixtures.source()),"练习创建项目","",null);afterWrite={throw AuthApiFailure(409,"ACTION_SOURCE_CHANGED")};show();val original=journal.value;assertTrue(writes.isEmpty());click("actions_retry");scroll("actions_error");assertEquals(original,journal.value);click("actions_discard");direct("actions_discard_confirm");assertNull(journal.value);assertEquals(1,writes.size)}
    @Test fun corruptJournalAndDurableWriteFailurePreventNetworkWrites(){journal.broken=true;show();scroll("actions_new");ui.onNodeWithTag("actions_new").assertIsNotEnabled();click("actions_discard");direct("actions_discard_confirm");journal.failPut=true;new();click("actions_save");direct("actions_confirm");direct("actions_cancel");scroll("actions_error");assertTrue(writes.isEmpty());assertNull(journal.value)}
    @Test fun disabledSuggestionsStillAllowManualTasks(){enabled=false;show();new();scroll("actions_suggest");ui.onNodeWithTag("actions_suggest").assertIsNotEnabled();click("actions_save");direct("actions_confirm");scroll("actions_title");assertEquals("CREATE",writes.single().kind)}
    @Test fun ownerSwitchCancelsMutationAndKeepsPrivateJournalScoped(){var owner by mutableIntStateOf(1);var cancelled=false;val other=ActionMemoryJournal();afterWrite={try{awaitCancellation()}finally{cancelled=true}};ui.setContent{MaterialTheme{key(owner){ActionScreen(if(owner==1)client else ActionClient{_,p,_->when{p.endsWith("progress")->ActionFixtures.counts();p.endsWith("capabilities")->ActionFixtures.caps();else->ActionFixtures.page()}},if(owner==1)journal else other,7,{},{})}}};new();click("actions_save");direct("actions_confirm");ui.waitUntil(30_000){writes.size==1};ui.runOnIdle{owner=2};ui.waitUntil(30_000){cancelled};scroll("actions_empty");assertNotNull(journal.value);assertNull(other.value)}
    @Test fun darkLargeFontAndOfflineStatesRemainScrollableWithoutFakeData(){var offline=false;val c=ActionClient{_,p,_->if(offline)throw java.io.IOException("offline") else when{p.endsWith("progress")->ActionFixtures.counts();p.endsWith("capabilities")->ActionFixtures.caps();else->ActionFixtures.page()}};ui.setContent{MaterialTheme(colorScheme=darkColorScheme()){val density=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(density.density,1.6f)){ActionScreen(c,journal,null,{},{})}}};scroll("actions_empty");ui.runOnIdle{offline=true};click("actions_refresh");scroll("actions_error");ui.onNodeWithTag("actions_empty").assertDoesNotExist();assertTrue(writes.isEmpty())}
    @Test fun globalCreationUsesSavedSegmentPickerNotTypedUserId(){ui.setContent{MaterialTheme{ActionScreen(client,journal,null,{},{})}};click("actions_new");direct("actions_choice_7");scroll("actions_form");assertTrue(writes.isEmpty());scroll("actions_source");ui.onNodeWithTag("actions_source").assertTextContains("片段 7",substring=true)}
}
