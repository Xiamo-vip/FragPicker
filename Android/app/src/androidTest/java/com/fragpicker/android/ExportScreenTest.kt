package com.fragpicker.android

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import com.fragpicker.android.feature.export.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.IOException

class ExportScreenTest {
    @get:Rule val ui=createComposeRule()
    private val journal=ExportMemoryJournal();private var exists=false;private var offline=false;private var lose=false;private var malformed=false;private var worker=true;private var state="SUCCEEDED";private var format="MARKDOWN";private var revision=3L
    private var saved:ExportMeta?=null;private var shared:ExportMeta?=null;private val writes=mutableListOf<String>();private val receipts=mutableSetOf<String>()
    private fun meta()=ExportFixtures.meta(state,format=format,revision=revision).also{if(malformed)it.put("sha256","wrong")}
    private val client=ExportClient{m,p,b->if(offline)throw IOException("offline");when{
        p.endsWith("preview")->ExportFixtures.preview(ExportSelection.read(b!!),worker)
        m=="POST"->{writes+=b.toString();if(p==EXPORTS){exists=true;format=b!!.getString("format");val key=b.getString("requestKey");val reused=!receipts.add(key);if(lose){lose=false;throw IOException("lost")};JSONObject().put("job",meta()).put("reused",reused)}else{state="CANCELLED";revision++;meta()}}
        p.startsWith("/api/v1/topics")->TopicFixtures.page(TopicFixtures.row())
        p.startsWith("/api/v1/segments")->TopicFixtures.page(TopicFixtures.segment())
        p.contains("?")->if(exists)ExportFixtures.page(meta())else ExportFixtures.page()
        else->meta()
    }}
    private fun scroll(tag:String){ui.waitUntil(20_000){runCatching{ui.onNodeWithTag("exports_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun direct(tag:String){ui.waitUntil(20_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun show(initial:ExportSelection?=null,large:Boolean=false){ui.setContent{MaterialTheme(colorScheme=if(large)darkColorScheme()else lightColorScheme()){val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,if(large)1.6f else 1f)){ExportScreen(client,journal,initial,{}, {saved=it},{shared=it})}}};scroll("exports_refresh")}
    private fun create(){click("exports_preview");click("exports_create");assertTrue(writes.isEmpty());direct("exports_confirm")}
    private fun open(){click("exports_open_9");scroll("exports_title")}
    @Test fun previewAndDialogAreReadonlyUntilConfirmThenFileDeliveryIsExplicit(){show();click("exports_preview");scroll("exports_preview_counts");assertTrue(writes.isEmpty());click("exports_create");assertTrue(writes.isEmpty());direct("exports_confirm");scroll("exports_file_info");assertEquals(1,writes.size);assertNull(saved);assertNull(shared);click("exports_save");assertEquals(9L,saved!!.id);click("exports_share");assertEquals(9L,shared!!.id)}
    @Test fun originalUuidAndBodySurviveLostReplyAndReadonlyRefresh(){lose=true;show();create();scroll("exports_pending");val p=journal.value!!;click("exports_refresh");assertEquals(1,writes.size);click("exports_retry");scroll("exports_file_info");assertEquals(2,writes.size);assertEquals(writes[0],writes[1]);assertTrue(receipts.contains(p.key));assertNull(journal.value)}
    @Test fun restoredPendingNeverAutomaticallyPosts(){journal.value=ExportFixtures.pending();format="JSON";show();scroll("exports_pending");assertTrue(writes.isEmpty());click("exports_refresh");assertTrue(writes.isEmpty());click("exports_retry");scroll("exports_file_info");assertEquals(1,writes.size)}
    @Test fun persistenceFailureStopsBeforeHttp(){journal.failWrite=true;show();create();scroll("exports_error");assertTrue(writes.isEmpty());assertNull(journal.value)}
    @Test fun acknowledgementFailureRetainsOriginalReceiptUntilExplicitReplay(){journal.failAck=true;show();create();scroll("exports_pending");assertNotNull(journal.value);ui.runOnIdle{journal.failAck=false};click("exports_retry");scroll("exports_file_info");assertEquals(writes[0],writes[1]);assertEquals(1,receipts.size)}
    @Test fun cancelledFileNeedsOwnConfirmationAndDoesNotEraseUserSavedCopy(){exists=true;show();open();click("exports_cancel");assertTrue(writes.isEmpty());direct("exports_confirm");ui.waitUntil(20000){runCatching{ui.onNodeWithTag("exports_state").assertTextContains("已取消",substring=true);true}.getOrDefault(false)};scroll("exports_state");ui.onNodeWithTag("exports_state").assertTextContains("已取消",substring=true);ui.onNodeWithTag("exports_save").assertDoesNotExist();assertTrue(writes.single().contains("expectedRevision"))}
    @Test fun offlineOrMalformedRefreshHidesOldDownloadButtons(){exists=true;show();open();scroll("exports_save");ui.runOnIdle{offline=true};click("exports_refresh");scroll("exports_error");ui.onNodeWithTag("exports_save").assertDoesNotExist();ui.runOnIdle{offline=false;malformed=true};click("exports_refresh");scroll("exports_error");ui.onNodeWithTag("exports_share").assertDoesNotExist()}
    @Test fun corruptJournalBlocksWritesButDoesNotHideOwnedHistory(){exists=true;journal.corrupt=true;show();scroll("exports_pending");open();scroll("exports_save");ui.onNodeWithTag("exports_save").assertIsNotEnabled();click("exports_discard");direct("exports_discard_confirm");scroll("exports_save");ui.onNodeWithTag("exports_save").assertIsEnabled();assertTrue(writes.isEmpty())}
    @Test fun topicAndSegmentPickersSelectRealIdsAndScopeChangeClearsOldPreview(){show();click("exports_scope_TOPIC");click("exports_choices");click("exports_choice_7");click("exports_preview");scroll("exports_preview_counts");assertTrue(writes.isEmpty());click("exports_scope_SEGMENTS");click("exports_choices");click("exports_choice_5");click("exports_preview");scroll("exports_preview_counts");click("exports_create");direct("exports_confirm");scroll("exports_file_info");val s=JSONObject(writes.single()).getJSONObject("selection");assertEquals("SEGMENTS",s.getString("scope"));assertEquals(5,s.getJSONArray("ids").getInt(0))}
    @Test fun darkLargeFontAndDisabledWorkerStillExplainQueueAndImages(){worker=false;show(ExportSelection("VIDEO",listOf(4)),true);click("exports_images");click("exports_preview");scroll("exports_worker");ui.onNodeWithTag("exports_worker").assertTextContains("等待恢复",substring=true);click("exports_create");assertTrue(writes.isEmpty());direct("exports_confirm");scroll("exports_file_info");assertTrue(JSONObject(writes.single()).getJSONObject("selection").getBoolean("includeImages"))}
}
