package com.fragpicker.android

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import com.fragpicker.android.feature.chat.ChatEvent
import com.fragpicker.android.feature.report.*
import kotlinx.coroutines.flow.flow
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.IOException

class ReportAnalysisScreenTest {
    @get:Rule val ui=createComposeRule()
    private val journal=AnalysisMemoryJournal();private var status="CURRENT";private var enabled=true;private var offline=false;private var lose=false;private var draft=false;private var failed=false;private var usage=0
    private val posts=mutableListOf<String>();private val streams=mutableListOf<String>();private val reads=mutableListOf<String>()
    private val client=ReportAnalysisClient({m,p,b,k->if(offline)throw IOException("offline");if(m=="POST"){posts+="$k:$b";AnalysisFixtures.session()}else{reads+=p;if(p.endsWith("preview"))AnalysisFixtures.preview(status,enabled) else AnalysisFixtures.turn(if(failed)"FAILED" else "COMPLETED")}}, {s,k,b->flow{streams+="$s:$k:$b";if(lose)throw IOException("lost response");emit(ChatEvent("accepted",JSONObject().put("sessionId",s).put("turnId",4).put("state","RUNNING").put("replayed",false)));if(draft){emit(ChatEvent("delta",JSONObject().put("text","untrusted")));return@flow};emit(ChatEvent("done",AnalysisFixtures.turn(if(failed)"FAILED" else "COMPLETED")))}})
    private fun scroll(tag:String){ui.waitUntil(15_000){runCatching{ui.onNodeWithTag("analysis_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun direct(tag:String){ui.waitUntil(15_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun show(large:Boolean=false){ui.setContent{MaterialTheme(colorScheme=if(large)darkColorScheme() else lightColorScheme()){val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,if(large)1.6f else 1f)){ReportAnalysisScreen(9,client,journal,{}, {usage++})}}};scroll("analysis_refresh")}
    private fun confirm(){click("analysis_consent");click("analysis_start");assertTrue(streams.isEmpty());direct("analysis_confirm")}
    @Test fun previewIsReadonlyAndSeparateConfirmationProducesSingleBoundResult(){show();scroll("analysis_price");ui.onNodeWithTag("analysis_price").assertTextContains("1.00000001",substring=true);scroll("analysis_start");ui.onNodeWithTag("analysis_start").assertIsNotEnabled();assertTrue(posts.isEmpty());confirm();scroll("analysis_answer");assertEquals(1,posts.size);assertEquals(1,streams.size);assertNull(journal.value);assertNotNull(journal.previous)}
    @Test fun restoredUnknownOutcomeNeverAutosendsAndRetryKeepsOriginalBody(){lose=true;show();confirm();scroll("analysis_pending");val original=journal.value!!;assertNull(original.turn);click("analysis_refresh");assertEquals(1,streams.size);ui.runOnIdle{lose=false};click("analysis_retry");scroll("analysis_answer");assertEquals(1,posts.size);assertEquals(2,streams.size);assertEquals(streams[0],streams[1])}
    @Test fun knownReceiptRecoversWithGetOnly(){journal.value=AnalysisFixtures.pending().copy(session=3,turn=4);show();scroll("analysis_answer");assertTrue(posts.isEmpty());assertTrue(streams.isEmpty());assertTrue(reads.contains("/api/v1/chat/sessions/3/messages/4"));click("analysis_refresh");scroll("analysis_answer");assertTrue(streams.isEmpty())}
    @Test fun persistenceFailurePrecedesEveryWrite(){journal.failWrite=true;show();confirm();scroll("analysis_error");assertTrue(posts.isEmpty());assertTrue(streams.isEmpty())}
    @Test fun rawDraftHiddenAndKnownReceiptRetained(){
        draft=true;show();confirm()
        scroll("analysis_error")
        assertEquals(4L,journal.value!!.turn)
        ui.onNodeWithTag("analysis_answer").assertDoesNotExist()
        ui.onNodeWithText("untrusted").assertDoesNotExist()
        ui.runOnIdle{draft=false}
        click("analysis_refresh")
        scroll("analysis_answer")
        assertEquals(1,streams.size)
    }
    @Test fun staleAndOfflineRefreshHidePreviouslyReturnedAnswer(){journal.previous=AnalysisLast(AnalysisFixtures.pending().copy(session=3,turn=4),"COMPLETED");show();scroll("analysis_answer");ui.runOnIdle{status="STALE"};click("analysis_refresh");scroll("analysis_stale");ui.onNodeWithTag("analysis_answer").assertDoesNotExist();scroll("analysis_start");ui.onNodeWithTag("analysis_start").assertIsNotEnabled();ui.runOnIdle{offline=true};click("analysis_refresh");scroll("analysis_error");ui.onNodeWithTag("analysis_answer").assertDoesNotExist();assertTrue(streams.isEmpty())}
    @Test fun failureTerminalRequiresNewConsentAndNoDraft(){failed=true;show();confirm();scroll("analysis_failed");assertNull(journal.value);assertEquals("FAILED",journal.previous!!.state);ui.onNodeWithTag("analysis_answer").assertDoesNotExist();scroll("analysis_start");ui.onNodeWithTag("analysis_start").assertIsNotEnabled()}
    @Test fun corruptJournalBlocksNewSubmitButExplicitCleanupRecovers(){journal.corrupt=true;show();scroll("analysis_pending");assertTrue(posts.isEmpty());click("analysis_discard");direct("analysis_discard_confirm");click("analysis_refresh");scroll("analysis_start");assertTrue(streams.isEmpty())}
    @Test fun disabledProviderAndLargeDarkFontRemainReadonly(){enabled=false;show(true);scroll("analysis_unavailable");ui.onNodeWithTag("analysis_unavailable").assertTextContains("CHAT_DISABLED",substring=true);scroll("analysis_start");ui.onNodeWithTag("analysis_start").assertIsNotEnabled();click("analysis_usage");assertEquals(1,usage);assertTrue(posts.isEmpty())}
    @Test fun anotherReportsUnknownRequestCannotBeOverwritten(){journal.value=AnalysisFixtures.pending().copy(report=10);show();scroll("analysis_pending");scroll("analysis_retry");ui.onNodeWithTag("analysis_retry").assertIsNotEnabled();ui.onNodeWithTag("analysis_start").assertDoesNotExist();assertTrue(posts.isEmpty())}
}
