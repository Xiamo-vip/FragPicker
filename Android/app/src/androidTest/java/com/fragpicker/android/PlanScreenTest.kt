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
import com.fragpicker.android.feature.plan.*
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class PlanScreenTest {
    @get:Rule val ui=createComposeRule()
    private val journal=PlanMemoryJournal();private val writes=mutableListOf<PlanPending>();private var exists=false;private var revision=1L;private var done=false;private var stale=false;private var quiz=false
    private var afterWrite:suspend(PlanPending)->Unit={}
    private val client=PlanClient{m,p,_->when{
        p.endsWith("/preview")->PlanFixtures.draft(quiz)
        p.startsWith("/api/v1/reviews/")->PlanFixtures.card()
        m=="GET" && p.contains("?")->if(exists)PlanFixtures.page(PlanFixtures.summary(revision=revision,completed=if(done)1 else 0,total=if(quiz)5 else 4)) else PlanFixtures.page()
        m=="GET"->PlanFixtures.detail(revision=revision,done=done,stale=stale,quiz=quiz)
        else->{val op=journal.read()!!;writes+=op;when(op.kind){"CREATE"->exists=true;"COMPLETE"->{done=op.body().getBoolean("completed");revision++};"DELETE"->exists=false};afterWrite(op);if(op.kind=="DELETE")JSONObject() else JSONObject().put("reused",false).put("applied",true).put("detail",PlanFixtures.detail(revision=revision,done=done,quiz=quiz))}
    }}
    private fun scroll(tag:String){ui.waitUntil(30_000){runCatching{ui.onNodeWithTag("plans_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun direct(tag:String){ui.waitUntil(30_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun fill(tag:String,text:String){ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString(text))}}
    private fun show(play:(VideoDestination)->Unit={}){ui.setContent{MaterialTheme{PlanScreen(client,journal,12,{},play)}};click("plans_refresh")}
    private fun preview(){click("plans_new");scroll("plans_goal");fill("plans_goal",PlanFixtures.request().goal);scroll("plans_start");fill("plans_start","2026-12-25");click("plans_preview");scroll("plans_draft")}
    private fun save(){preview();click("plans_save");assertTrue(writes.isEmpty());direct("plans_confirm");scroll("plans_title")}
    @Test fun readonlyPreviewRequiresExplicitConfirmationAndShowsRealBudgetAndGaps(){show();preview();assertTrue(writes.isEmpty());scroll("plans_day_1");ui.onNodeWithTag("plans_day_1").assertTextContains("预计 90 秒 / 上限 1200 秒",substring=true);scroll("plans_issue_0");ui.onNodeWithTag("plans_issue_0").assertTextContains("不补造视频",substring=true);click("plans_save");assertTrue(writes.isEmpty());direct("plans_confirm");scroll("plans_title");assertEquals("CREATE",writes.single().kind);assertNull(journal.value)}
    @Test fun completionUndoAndDeletionHaveSeparateConfirmationAndDoNotBecomeReviewScores(){show();save();click("plans_complete_100");assertEquals(1,writes.size);direct("plans_confirm");scroll("plans_progress");ui.onNodeWithTag("plans_progress").assertTextContains("1/4",substring=true);click("plans_complete_100");direct("plans_confirm");scroll("plans_progress");ui.onNodeWithTag("plans_progress").assertTextContains("0/4",substring=true);click("plans_delete");assertEquals(3,writes.size);direct("plans_confirm");scroll("plans_empty");assertEquals(listOf("CREATE","COMPLETE","COMPLETE","DELETE"),writes.map{it.kind});assertEquals(2L,writes[2].body().getLong("revision"))}
    @Test fun sourcePlaybackUsesOriginalVideoAndExactMilliseconds(){var target:VideoDestination?=null;show{target=it};preview();click("plans_play_0");assertEquals(VideoDestination(4,1234,3456),target);assertTrue(writes.isEmpty())}
    @Test fun lostAcknowledgementSurvivesRecreationWithoutAutomaticRetryOrNewUuid(){var epoch by mutableIntStateOf(0);afterWrite={if(writes.size==1)throw java.io.IOException("lost ack")};ui.setContent{MaterialTheme{key(epoch){PlanScreen(client,journal,12,{},{})}}};preview();click("plans_save");direct("plans_confirm");ui.waitUntil(30_000){journal.value!=null && writes.size==1};val p=journal.value!!;ui.onNodeWithText("取消").performSemanticsAction(SemanticsActions.OnClick){it()};ui.runOnIdle{epoch++};scroll("plans_pending");assertEquals(1,writes.size);click("plans_retry");scroll("plans_title");assertEquals(p,writes[1]);assertNull(journal.value)}
    @Test fun conflictNeverRebasesOriginalIntentAndDiscardOnlyClearsLocalRecord(){journal.value=PlanPending.create(PlanDraft.read(PlanFixtures.draft()));afterWrite={throw AuthApiFailure(409,"PLAN_SOURCES_CHANGED")};show();val original=journal.value;assertTrue(writes.isEmpty());click("plans_retry");scroll("plans_error");assertEquals(original,journal.value);click("plans_refresh");assertEquals(1,writes.size);click("plans_discard");direct("plans_discard_confirm");assertNull(journal.value);assertEquals(1,writes.size)}
    @Test fun corruptedJournalAndDurableWriteFailureBothPreventNewNetworkWrites(){journal.broken=true;show();scroll("plans_new");ui.onNodeWithTag("plans_new").assertIsNotEnabled();click("plans_discard");direct("plans_discard_confirm");journal.failPut=true;preview();click("plans_save");direct("plans_confirm");ui.waitUntil(30_000){ui.onAllNodesWithText("操作未完成，请重试。").fetchSemanticsNodes().isNotEmpty()};assertTrue(writes.isEmpty());assertNull(journal.value)}
    @Test fun staleSourcesHideQuotesAndBlockCompletionButStillAllowConfirmedDeletion(){exists=true;stale=true;show();click("plans_open_7");scroll("plans_stale");ui.onNodeWithTag("plans_draft").assertDoesNotExist();ui.onNodeWithTag("plans_complete_100").assertDoesNotExist();click("plans_delete");assertTrue(writes.isEmpty());direct("plans_confirm");scroll("plans_empty")}
    @Test fun referenceQuizRevealsCurrentAnswerWithoutSavingAnyProgressOrScore(){quiz=true;show();preview();click("plans_quiz_2");ui.onNodeWithTag("plans_quiz_answer").assertDoesNotExist();direct("plans_quiz_reveal");ui.onNodeWithTag("plans_quiz_answer").assertTextEquals("内存");assertTrue(writes.isEmpty())}
    @Test fun ownerSwitchCancelsOldMutationAndNeverCarriesPrivateDraftToNewAccount(){var owner by mutableIntStateOf(1);var cancelled=false;val other=PlanMemoryJournal();afterWrite={try{awaitCancellation()}finally{cancelled=true}};ui.setContent{MaterialTheme{key(owner){PlanScreen(if(owner==1)client else PlanClient{_,_,_->PlanFixtures.page()},if(owner==1)journal else other,12,{},{})}}};preview();click("plans_save");direct("plans_confirm");ui.waitUntil(30_000){writes.size==1};ui.runOnIdle{owner=2};ui.waitUntil(30_000){cancelled};scroll("plans_empty");assertNotNull(journal.value);assertNull(other.value);ui.onNodeWithTag("plans_draft").assertDoesNotExist()}
    @Test fun darkLargeTextEmptyAndOfflineStatesRemainScrollableAndNeverFabricatePlans(){var offline=false;val c=PlanClient{_,_,_->if(offline)throw java.io.IOException("offline") else PlanFixtures.page()};ui.setContent{MaterialTheme(colorScheme=darkColorScheme()){val density=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(density.density,1.6f)){PlanScreen(c,journal,12,{},{})}}};scroll("plans_empty");ui.runOnIdle{offline=true};click("plans_refresh");scroll("plans_error");ui.onNodeWithTag("plans_empty").assertDoesNotExist();assertTrue(writes.isEmpty())}
    @Test fun longEvidenceIsExpandableWithoutHidingPlaybackOrSubmittingAnything(){
        val original="较长的原始转写。".repeat(50);val c=PlanClient{_,path,_->if(path.endsWith("/preview"))PlanFixtures.draft().also{it.getJSONArray("materials").getJSONObject(0).getJSONArray("evidence").getJSONObject(0).put("text",original)} else PlanFixtures.page()}
        ui.setContent{MaterialTheme{PlanScreen(c,journal,12,{},{})}};preview();click("plans_evidence_0");ui.onNodeWithTag("plans_evidence_full_0").assertTextContains(original,substring=true);direct("plans_evidence_close");click("plans_play_0");assertTrue(writes.isEmpty())
    }

    @Test fun topicVideoPickerIsReadOnlyAndPreservesExplicitSelectedScope(){
        val requests=mutableListOf<PlanRequest>();val c=PlanClient{_,path,body->when{path.contains("/fragments?")->if(path.contains("before=4"))TopicFixtures.page(TopicFixtures.video(3)) else TopicFixtures.page(TopicFixtures.video(),before=4);path.endsWith("/preview")->PlanFixtures.draft().also{val r=PlanRequest.read(body!!);requests+=r;it.put("request",r.json())};else->PlanFixtures.page()}}
        ui.setContent{MaterialTheme{PlanScreen(c,journal,12,{},{})}};click("plans_new");fill("plans_goal",PlanFixtures.request().goal);scroll("plans_start");fill("plans_start","2026-12-25");click("plans_choose_videos");direct("plans_choice_4");direct("plans_choices_more");direct("plans_choice_3");direct("plans_choices_apply");click("plans_preview");scroll("plans_draft");assertEquals(listOf(3L,4L),requests.single().videos);assertTrue(writes.isEmpty())
    }

}
