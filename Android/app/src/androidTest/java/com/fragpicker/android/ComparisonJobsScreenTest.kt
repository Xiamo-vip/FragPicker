package com.fragpicker.android

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.*
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.claims.*
import kotlinx.coroutines.*
import org.json.*
import org.junit.*
import org.junit.Assert.*
import java.io.IOException

class ComparisonJobsScreenTest {
    @get:Rule val ui=createComposeRule()
    private fun waitFor(tag: String)=ui.waitUntil(30_000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun click(tag: String) { waitFor("compare_list");ui.onNodeWithTag("compare_list").performScrollToNode(hasTestTag(tag));ui.onNodeWithTag(tag).performClick() }
    private fun searchRows()=JSONObject().put("items",JSONArray(listOf(JSONObject().put("fragmentId",7).put("title","甲视频").put("author","甲作者"),JSONObject().put("fragmentId",8).put("title","乙视频").put("author","乙作者"))))
    private fun pickAndPreview() { click("compare_query");ui.onNodeWithTag("compare_query").performTextInput("导数");click("compare_search");waitFor("compare_search_ready");click("compare_pick_8");click("compare_preview");ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("compare_preview") and hasText("证据已预览，可刷新")).fetchSemanticsNodes().isNotEmpty()} }
    @Test fun selectingPreviewingAndDismissingConfirmationNeverCallsCreateThenAcceptsExactlyOnce() {
        var pending: String?=null;var selected: Long?=null;var writes=0;var current=ct()
        ui.setContent { ComparisonJobsScreen(1,7,{method,path,_,key-> when { path.endsWith("preview")->cpv();path.contains("/relations/")->claimFixture(id=21);path.startsWith("/api/v1/claims/compare?")->JSONObject().put("items",JSONArray(listOf(claimFixture(id=21)))).put("nextAfter",JSONObject.NULL).put("notExhaustive",true).put("automaticComparisonEnabled",false);method=="POST"->{writes++;assertNotNull(key);assertNotNull(pending);current=ct(state="SUCCEEDED",call="RESPONSE_SAVED",revision=4);current};path.contains("?")->cpage();else->cd(current) } },{searchRows()},{pending},{pending=it},{selected},{selected=it.id},{},{}) }
        pickAndPreview();assertEquals(0,writes);click("compare_review");ui.onNodeWithTag("compare_dismiss").performClick();assertEquals(0,writes)
        click("compare_review");ui.onNodeWithTag("compare_accept").performClick();waitFor("compare_summary");ui.waitUntil(30_000){writes==1 && selected==1L}
        click("compare_status");ui.onNodeWithTag("compare_status").assertTextEquals("比较已完成");assertNull(pending)
        click("compare_relation_21");waitFor("claims_kind");ui.onNodeWithTag("claims_kind").assertTextEquals("互补")
    }
    @Test fun disabledAndMissingEvidenceDoNotOfferSubmission() {
        var writes=0
        ui.setContent { ComparisonJobsScreen(1,7,{method,path,_,_->if(path.endsWith("preview")) { val i=ci();i.getJSONArray("claims").remove(1);cpv(false,i) } else { if(method=="POST")writes++;cpage() } },{searchRows()},{null},{},{null},{},{},{}) }
        pickAndPreview();ui.onNodeWithTag("compare_list").performScrollToNode(hasTestTag("compare_disabled"));ui.onNodeWithTag("compare_disabled").assertExists()
        ui.onNodeWithTag("compare_list").performScrollToNode(hasTestTag("compare_missing"));ui.onNodeWithTag("compare_missing").assertTextContains("视频 #8",substring=true)
        ui.onNodeWithTag("compare_list").performScrollToNode(hasTestTag("compare_review"));ui.onNodeWithTag("compare_review").assertIsNotEnabled();assertEquals(0,writes)
    }
    @Test fun changedSelectionInvalidatesPreviewAndDoesNotReuseOldConfirmation() {
        ui.setContent { ComparisonJobsScreen(1,7,{_,path,_,_->if(path.endsWith("preview"))cpv() else cpage()},{searchRows()},{null},{},{null},{},{},{}) }
        pickAndPreview();click("compare_selected_8");ui.onNodeWithTag("compare_review").assertDoesNotExist();ui.onNodeWithTag("compare_preview").assertIsNotEnabled()
    }
    @Test fun lostCreateAcknowledgementRestoresPendingAndNeedsExplicitSameRequestRetry() {
        val restoration=StateRestorationTester(ui);var pending: String?=null;val keys=mutableListOf<String?>();var recover=false
        restoration.setContent { ComparisonJobsScreen(1,7,{method,path,_,key->when {path.endsWith("preview")->cpv();method=="POST"->{keys+=key;if(!recover)throw IOException("ack lost");ct()};path.contains("?")->cpage(ct());else->cd()}},{searchRows()},{pending},{pending=it},{null},{},{},{}) }
        pickAndPreview();click("compare_review");ui.onNodeWithTag("compare_accept").performClick();waitFor("compare_pending");assertEquals(1,keys.size)
        restoration.emulateSavedInstanceStateRestore();waitFor("compare_pending");assertEquals(1,keys.size)
        recover=true;click("compare_retry");assertEquals(1,keys.size);ui.onNodeWithTag("compare_accept").performClick();ui.waitUntil(30_000){keys.size==2 && pending==null};assertEquals(keys[0],keys[1])
    }
    @Test fun cancelRequiresExplicitConfirmationAndPreservesPossibleCharges() {
        var pending: String?=null;var row=ct(state="RUNNING",call="STARTED",revision=2);var writes=0
        ui.setContent { ComparisonJobsScreen(1,7,{method,path,body,_->if(method=="POST"){writes++;assertEquals(2L,body!!.getLong("expectedRevision"));row=ct(state="CANCELLED",call="STARTED",revision=3);row}else if(path.contains("?"))cpage(row) else cd(row)},{searchRows()},{pending},{pending=it},{1},{},{},{}) }
        waitFor("compare_summary");click("compare_cancel");assertEquals(0,writes);ui.onNodeWithTag("compare_control_accept").performClick();ui.waitUntil(30_000){writes==1 && pending==null}
        ui.onNodeWithTag("compare_list").performScrollToNode(hasTestTag("compare_status"));ui.onNodeWithTag("compare_status").assertTextEquals("已取消")
        ui.onNodeWithText("调用已准入，可能已产生费用；具体用量请查看模型用量。").assertExists()
    }
    @Test fun pendingControlReadsWithoutPostingAndUserCanLeaveWithJournalIntact() {
        var pending: String?=ComparisonControl(1,1,1,"cancel",null).saved();var writes=0;var closed=false
        ui.setContent { ComparisonJobsScreen(1,7,{method,path,_,_->if(method=="POST")writes++;if(path.contains("?"))cpage(ct()) else cd()},{searchRows()},{pending},{pending=it},{1},{},{closed=true},{}) }
        waitFor("compare_pending");click("compare_reconcile");assertEquals(0,writes);assertNotNull(pending)
        ui.onNodeWithTag("compare_back").performClick();ui.onNodeWithTag("compare_leave").performClick();assertTrue(closed);assertNotNull(pending)
    }
    @Test fun emptySuccessfulReportAndStaleInputAreExplainedWithoutFabricatedNoConflict() {
        var played: VideoDestination?=null;val d=cd(ct(state="SUCCEEDED",call="RESPONSE_SAVED"),true);d.getJSONObject("report").put("assessments",JSONArray()).put("relations",JSONArray())
        ui.setContent { ComparisonJobsScreen(1,7,{_,path,_,_->if(path.contains("?"))cpage(d.getJSONObject("task")) else d},{searchRows()},{null},{},{1},{},{},{played=it}) }
        waitFor("compare_summary");click("compare_no_relations");ui.onNodeWithTag("compare_no_relations").assertTextContains("不代表",substring=true)
        click("compare_stale");ui.onNodeWithTag("compare_stale").assertExists();click("compare_video_11");assertEquals(VideoDestination(7),played)
    }
    @Test fun narrowScreenKeepsFullEvidenceAndBottomActionsScrollable() {
        ui.setContent { androidx.compose.material3.MaterialTheme(colorScheme=androidx.compose.material3.darkColorScheme()) { androidx.compose.foundation.layout.Box(Modifier.width(300.dp)) { ComparisonJobsScreen(1,7,{_,path,_,_->if(path.endsWith("preview"))cpv() else cpage()},{searchRows()},{null},{},{null},{},{},{}) } } }
        pickAndPreview();click("compare_review");ui.onNodeWithTag("compare_accept").assertIsDisplayed();ui.onNodeWithTag("compare_dismiss").performClick()
    }
    @Test fun corruptPendingNeverTriggersWriteAndExplicitAbandonClearsIt() {
        var pending: String?="corrupt";var writes=0
        ui.setContent { ComparisonJobsScreen(1,7,{method,_,_,_->if(method=="POST")writes++;cpage()},{searchRows()},{pending},{pending=it},{null},{},{},{}) }
        waitFor("compare_pending");ui.onNodeWithTag("compare_retry").assertDoesNotExist();click("compare_abandon");ui.waitUntil(30_000){pending==null};assertEquals(0,writes)
    }
    @Test fun durableJournalIsScopedByOwnerAndBackendAndLogoutClearsIt()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val isolated=object:android.content.ContextWrapper(context){val suffix=java.util.UUID.randomUUID().toString();override fun getApplicationContext():android.content.Context=this
            override fun getSharedPreferences(name:String,mode:Int)=super.getSharedPreferences("$name-ui-$suffix",mode)}
        val a=ComparisonPendingStore(isolated,1,"http://localhost:18080");val b=ComparisonPendingStore(isolated,2,"http://localhost:18080");val other=ComparisonPendingStore(isolated,1,"http://localhost:18081")
        val c=ComparisonCommand.confirmed(1,ComparisonPreview.read(cpv(),CVIDEOS));a.save(c.saved());a.receipt(ComparisonTask.read(ct()))
        assertEquals(c.saved(),ComparisonPendingStore(isolated,1,"http://localhost:18080").read());assertNull(b.read());assertNull(other.read());assertEquals(1L,a.selected())
        assertTrue(runCatching { b.save(c.saved()) }.isFailure)
        val auth=AuthRepository(AuthApi("http://localhost:18080"),SessionVault(isolated)){ComparisonPendingStore.clearAll(isolated)};auth.logout();assertNull(a.read());assertNull(a.selected())
    }
    @Test fun foregroundPollingStopsOnBackgroundAndNeverWritesOnResume() {
        class Owner:androidx.lifecycle.LifecycleOwner { val registry=androidx.lifecycle.LifecycleRegistry(this);override val lifecycle:androidx.lifecycle.Lifecycle get()=registry }
        val owner=Owner();val gets=java.util.concurrent.atomic.AtomicInteger();val posts=java.util.concurrent.atomic.AtomicInteger()
        ui.setContent { CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) { ComparisonJobsScreen(1,7,{method,path,_,_->
            if(method=="POST")posts.incrementAndGet() else gets.incrementAndGet();if(path.contains("?"))cpage(ct(state="RUNNING",call="STARTED")) else cd(ct(state="RUNNING",call="STARTED"))
        },{searchRows()},{null},{},{1},{},{},{}) } }
        ui.runOnIdle { owner.registry.currentState=androidx.lifecycle.Lifecycle.State.RESUMED }
        ui.waitUntil(15000) { gets.get()>=3 };ui.runOnIdle { owner.registry.currentState=androidx.lifecycle.Lifecycle.State.CREATED }
        val before=gets.get();Thread.sleep(3000);assertEquals(before,gets.get());assertEquals(0,posts.get())
        ui.runOnIdle { owner.registry.currentState=androidx.lifecycle.Lifecycle.State.RESUMED };ui.waitUntil(15000) { gets.get()>before };assertEquals(0,posts.get())
        ui.runOnIdle { owner.registry.currentState=androidx.lifecycle.Lifecycle.State.DESTROYED }
    }
    @Test fun failedIntentPersistenceStopsNetworkSubmissionAndExplainsStorageFailure() {
        var writes=0
        ui.setContent { ComparisonJobsScreen(1,7,{method,path,_,_->if(path.endsWith("preview"))cpv() else {if(method=="POST")writes++;cpage()}},{searchRows()},{null},{if(it!=null)throw ComparisonJournalFailure()},{null},{},{},{}) }
        pickAndPreview();click("compare_review");ui.onNodeWithTag("compare_accept").performClick();waitFor("compare_error")
        ui.onNodeWithTag("compare_error").assertTextContains("存储空间",substring=true);assertEquals(0,writes)
    }
    @Test fun failedReceiptPersistenceRetainsOriginalRequestAndDoesNotRetryAutomatically() {
        var pending: String?=null;var writes=0
        ui.setContent { ComparisonJobsScreen(1,7,{method,path,_,_->if(path.endsWith("preview"))cpv() else if(method=="POST"){writes++;ct()}else cpage()},{searchRows()},{pending},{pending=it},{null},{throw ComparisonJournalFailure()},{},{}) }
        pickAndPreview();click("compare_review");ui.onNodeWithTag("compare_accept").performClick();waitFor("compare_pending")
        assertEquals(1,writes);assertNotNull(pending);ui.onNodeWithTag("compare_error").assertTextContains("存储空间",substring=true)
    }
}
