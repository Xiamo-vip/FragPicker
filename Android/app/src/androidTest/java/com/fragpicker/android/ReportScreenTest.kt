package com.fragpicker.android

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.report.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.IOException
import java.time.LocalDate

class ReportScreenTest {
    @get:Rule val ui=createComposeRule()
    private val journal=ReportMemoryJournal();private var exists=false;private var rev=1L;private var state="SUCCEEDED";private var stale=false;private var offline=false;private var malformed=false;private var loseReply=false;private var worker=true
    private val writes=mutableListOf<String>();private val receipts=mutableMapOf<String,Long>();private var played:VideoDestination?=null
    private val client=ReportClient{m,p,b->
        if(offline)throw IOException("fixture offline")
        when{
            m=="POST"->{val body=b!!;val key=body.getString("requestKey");writes+=body.toString();val reused=receipts.containsKey(key);val receipt=receipts[key]?: (body.getLong("expectedRevision")+1).also{receipts[key]=it};exists=true
                val result=ReportFixtures.meta(receipt,if(p.endsWith("cancel"))"CANCELLED" else "PENDING");rev=if(p.endsWith("cancel"))receipt else receipt+2;state=if(p.endsWith("cancel"))"CANCELLED" else "SUCCEEDED";stale=false
                if(loseReply){loseReply=false;throw IOException("reply lost")}
                JSONObject().put("report",if(reused)ReportFixtures.meta(rev,state) else result).put("receiptRevision",receipt).put("reused",reused)}
            p.endsWith("capabilities")->ReportFixtures.caps(worker)
            p.contains("/lookup?")->ReportFixtures.lookup(if(exists)ReportFixtures.meta(rev,state) else null)
            p.contains("?")->if(exists && p.contains("period=WEEK"))ReportFixtures.page(ReportFixtures.meta(rev,state)) else ReportFixtures.page()
            else->ReportFixtures.detail(rev,state,if(stale)"STALE" else if(state=="SUCCEEDED")"CURRENT" else "NOT_READY").also{if(malformed)it.getJSONObject("facts").getJSONObject("counts").put("reviewEvents",999)}
        }
    }
    private fun wait(tag:String){ui.waitUntil(15_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun scroll(tag:String){ui.waitUntil(15_000){runCatching{ui.onNodeWithTag("reports_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun direct(tag:String){ui.waitUntil(15_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun show(large:Boolean=false){ui.setContent{MaterialTheme(colorScheme=if(large)darkColorScheme() else lightColorScheme()){val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,if(large)1.6f else 1f)){ReportScreen(client,journal,{},{played=it})}}};wait("reports_refresh")}
    private fun lookup(){scroll("reports_date");ui.onNodeWithTag("reports_date").performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString("2024-01-01"))};click("reports_lookup");scroll("reports_window")}
    private fun open(){click("reports_open_9");scroll("reports_title")}
    @Test fun explicitLookupAndConfirmationGenerateThenShowRealMeanings(){show();lookup();click("reports_build");assertTrue(writes.isEmpty());direct("reports_confirm");scroll("reports_collections");assertEquals(1,writes.size);assertNull(journal.value);ui.onNodeWithTag("reports_collections").assertTextContains("片段 1",substring=true);scroll("reports_ratios");ui.onNodeWithTag("reports_ratios").assertTextContains("不是语义",substring=true)}
    @Test fun cancelIsSeparateConfirmationAndDoesNotShowZeroFacts(){exists=true;state="RUNNING";show();open();click("reports_cancel");assertTrue(writes.isEmpty());direct("reports_confirm");scroll("reports_state");ui.onNodeWithTag("reports_state").assertTextContains("已取消",substring=true);ui.onNodeWithTag("reports_collections").assertDoesNotExist();assertEquals(1,writes.size)}
    @Test fun lostReplyKeepsOriginalUuidAndRetryUsesSamePayload(){loseReply=true;show();lookup();click("reports_build");direct("reports_confirm");scroll("reports_pending");assertNotNull(journal.value);assertEquals(1,writes.size);click("reports_refresh");assertEquals(1,writes.size);click("reports_retry");scroll("reports_collections");assertEquals(2,writes.size);assertEquals(writes[0],writes[1]);assertNull(journal.value)}
    @Test fun restoredPendingIsReadOnlyUntilExplicitRetry(){journal.value=ReportPending.build(ReportLookup.read(ReportFixtures.lookup(),"WEEK",LocalDate.of(2024,1,1)));show();scroll("reports_pending");assertTrue(writes.isEmpty());click("reports_refresh");assertTrue(writes.isEmpty());click("reports_retry");scroll("reports_collections");assertEquals(1,writes.size)}
    @Test fun corruptJournalBlocksReplacementButAllowsExistingReportReads(){journal.corrupt=true;exists=true;show();scroll("reports_pending");open();scroll("reports_collections");scroll("reports_rebuild");ui.onNodeWithTag("reports_rebuild").assertIsNotEnabled();assertTrue(writes.isEmpty());click("reports_discard");direct("reports_discard_confirm");scroll("reports_rebuild");ui.onNodeWithTag("reports_rebuild").assertIsEnabled()}
    @Test fun localPersistenceFailureNeverSendsHttpMutation(){journal.failWrite=true;show();lookup();click("reports_build");direct("reports_confirm");scroll("reports_error");assertTrue(writes.isEmpty());assertNull(journal.value)}
    @Test fun offlineRefreshRemovesPreviouslyVisibleFactsAndDoesNotFakeEmpty(){exists=true;show();open();scroll("reports_collections");ui.runOnIdle{offline=true};click("reports_refresh");scroll("reports_error");ui.onNodeWithTag("reports_collections").assertDoesNotExist();ui.onNodeWithTag("reports_empty").assertDoesNotExist();assertTrue(writes.isEmpty())}
    @Test fun staleOrMalformedFactsAreHiddenNotMixedWithOldTotals(){exists=true;show();open();scroll("reports_collections");ui.runOnIdle{stale=true};click("reports_refresh");scroll("reports_basis");ui.onNodeWithTag("reports_collections").assertDoesNotExist();ui.runOnIdle{stale=false;malformed=true};click("reports_refresh");scroll("reports_error");ui.onNodeWithTag("reports_collections").assertDoesNotExist()}
    @Test fun darkLargeFontShowsUnavailableMetricsAndSourceOpensActualVideo(){exists=true;worker=false;show(true);open();scroll("reports_unavailable");ui.onNodeWithTag("reports_unavailable").assertTextContains("不推算",substring=true);click("reports_video_3");assertEquals(3L,played!!.fragmentId);assertTrue(writes.isEmpty());scroll("reports_worker");ui.onNodeWithTag("reports_worker").assertTextContains("已关闭",substring=true)}
    @Test fun invalidDateAndPeriodNavigationDoNotWrite(){show();click("reports_kind_MONTH");scroll("reports_empty");click("reports_kind_YEAR");scroll("reports_date");ui.onNodeWithTag("reports_date").performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString("not-a-date"))};click("reports_lookup");scroll("reports_error");assertTrue(writes.isEmpty())}
}
