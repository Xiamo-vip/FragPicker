package com.fragpicker.android

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.fragpicker.android.feature.claims.*
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.*
import org.json.*
import org.junit.*
import org.junit.Assert.*
import java.io.IOException

private const val QUOTE="当函数可导时，可以计算瞬时变化率，例如切线斜率。"
internal fun claimFixture(id: Long = 1, revision: Long = 1, kind: String = "COMPLEMENTARY", modified: Boolean = false, hidden: Boolean = false, reviewed: Boolean = false, explanation: String = "两侧提供互补的解释，仍需核对适用条件。", stale: Boolean = false): JSONObject {
    fun words()=JSONObject().put("topic","导数与变化率").put("conclusion","可以计算瞬时变化率").put("conditions",JSONArray(listOf("当函数可导时"))).put("examples",JSONArray(listOf("例如切线斜率"))).put("sourceKind","TRANSCRIPT").put("sourceOrdinal",0).put("quote",QUOTE)
    fun view(c: Long,v: Long)=JSONObject().put("id",c).put("fragmentId",v).put("title",if(v==7L) "甲视频" else "乙视频").put("author",if(v==7L) "甲作者" else "乙作者")
        .put("content",words()).put("revision",1).put("hidden",false).put("supportStatus","NOT_ASSESSED")
        .put("evidence",JSONObject().put("status",if(stale) "STALE" else "CURRENT").put("timeStatus","WITHIN_DURATION").put("sourceKind","TRANSCRIPT").put("sourceOrdinal",0).put("startMs",1000).put("endMs",1600).put("quote",QUOTE))
    fun basis(c: Long)=JSONObject().put("claimId",c).put("claimRevision",1).put("content",words()).put("startMs",1000).put("endMs",1600).put("quote",QUOTE).put("sourceHash","a".repeat(64))
    return JSONObject().put("id",id).put("a",view(11,7)).put("b",view(12,8)).put("basisA",basis(11)).put("basisB",basis(12)).put("kind",kind).put("explanation",explanation)
        .put("originalKind","COMPLEMENTARY").put("originalExplanation","原模型候选分析").put("model","fixture-not-a-live-model").put("algorithmVersion","SEMANTIC_CANDIDATE_V1")
        .put("basisStatus",if(stale) "STALE" else "CURRENT").put("userModified",modified).put("reviewedByUser",reviewed).put("hidden",hidden).put("revision",revision).put("assessmentStatus",if(modified) "USER_CORRECTED" else "MODEL_CANDIDATE")
}
private fun cp(vararg items: JSONObject, next: Long? = null)=JSONObject().put("items",JSONArray(items.toList())).put("nextAfter",next ?: JSONObject.NULL).put("automaticComparisonEnabled",false).put("notExhaustive",true)
class ClaimComparisonScreenTest {
    @get:Rule val ui=createComposeRule()
    private fun waitFor(tag: String)=ui.waitUntil(30_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
    private fun click(tag: String){waitFor("claims_list");ui.onNodeWithTag("claims_list").performScrollToNode(hasTestTag(tag));ui.onNodeWithTag(tag).performClick()}
    private fun open(){click("claims_open_1");waitFor("claims_kind")}
    @Test fun rejectsForgedBasisFractionalIdsFalseCompletenessAndWrongPagingScopes(){
        val row=ClaimRelation.read(claimFixture());assertTrue(row.playable);assertEquals(VideoDestination(7,1000,1600,QUOTE),row.a.target())
        for(mode in listOf("fraction","quote","kind","current","canonical")){
            val n=claimFixture();when(mode){"fraction"->n.put("id",1.5);"quote"->n.getJSONObject("basisA").put("quote","伪造引文");"kind"->n.put("kind","AUTHOR_WRONG");"current"->n.getJSONObject("a").getJSONObject("evidence").put("status","STALE");"canonical"->n.getJSONObject("basisB").put("claimId",11)}
            assertTrue(mode,runCatching{ClaimRelation.read(n)}.isFailure)
        }
        assertTrue(runCatching{ClaimPage.read(cp(claimFixture()).put("notExhaustive",false),7,0,null,false)}.isFailure)
        assertTrue(runCatching{ClaimPage.read(cp(claimFixture()),9,0,null,false)}.isFailure)
        assertTrue(runCatching{ClaimPage.read(cp(claimFixture(),claimFixture()),7,0,null,false)}.isFailure)
        assertTrue(runCatching{ClaimPage.read(cp(claimFixture(),next=99),7,0,null,false)}.isFailure)
        assertTrue(runCatching{ClaimPage.read(cp(claimFixture()).put("nextAfter",1.5),7,0,null,false)}.isFailure)
        val longId=9007199254740993L;assertEquals(longId,ClaimRelation.read(claimFixture(id=longId)).id)
    }
    @Test fun viewingEditingAndCancelNeverWriteUntilExplicitAcceptance(){
        var writes=0;ui.setContent{ClaimComparisonScreen(1,7,{method,path,_->if(method=="PUT") writes++;if(path.contains("/compare?")) cp(claimFixture()) else claimFixture()},{},{})}
        open();click("claims_edit");ui.onNodeWithTag("claims_edit_explanation").performTextReplacement("我的核对说明")
        ui.onNodeWithTag("claims_review").performScrollTo().performClick();ui.onNodeWithTag("claims_cancel").performClick();assertEquals(0,writes)
    }
    @Test fun confirmsRevisionAndBothOriginalQuotesAndNavigatesExactInterval(){
        var writes=0;var saved=claimFixture();var played: VideoDestination?=null
        ui.setContent{ClaimComparisonScreen(1,7,{method,path,body->if(method=="PUT"){
            writes++;assertEquals(1L,body!!.getLong("expectedRevision"));saved=claimFixture(revision=2,modified=true,kind=body.getString("kind"),explanation=body.getString("explanation"),reviewed=body.getBoolean("reviewedByUser"),hidden=body.getBoolean("hidden"));saved
        }else if(path.contains("/compare?")) cp(saved) else saved},{},{played=it})}
        open();click("claims_play_0");ui.runOnIdle{assertEquals(VideoDestination(7,1000,1600,QUOTE),played)}
        click("claims_edit");ui.onNodeWithTag("claims_edit_INSUFFICIENT").performClick();ui.onNodeWithTag("claims_edit_explanation").performTextReplacement("需要补足条件")
        ui.onNodeWithTag("claims_review").performScrollTo().performClick();assertEquals(0,writes);ui.onNodeWithTag("claims_accept").performClick()
        ui.waitUntil(30_000){writes==1};ui.onNodeWithTag("claims_list").performScrollToNode(hasTestTag("claims_kind"));ui.onNodeWithTag("claims_kind").assertTextEquals("证据不足")
    }
    @Test fun staleSourcesDisablePrecisePlaybackSequenceAndReviewButKeepFullVideo(){
        var played: VideoDestination?=null;ui.setContent{ClaimComparisonScreen(1,7,{_,path,_->if(path.contains("/compare?")) cp(claimFixture(stale=true)) else claimFixture(stale=true)},{},{played=it})}
        open();ui.onNodeWithTag("claims_list").performScrollToNode(hasTestTag("claims_play_0"));ui.onNodeWithTag("claims_play_0").assertIsNotEnabled();click("claims_video_0");assertEquals(VideoDestination(7),played)
        ui.onNodeWithTag("claims_list").performScrollToNode(hasTestTag("claims_sequence"));ui.onNodeWithTag("claims_sequence").assertIsNotEnabled();click("claims_edit");ui.onNodeWithTag("claims_edit_reviewed").performScrollTo().assertIsNotEnabled()
    }
    @Test fun ambiguousCommittedWriteRestoresAndOnlyReadsToReconcile()=runBlocking{
        var pending: String?=null;var writes=0;var row=claimFixture();val callback: suspend (String,String,JSONObject?)->JSONObject={method,path,body->
            if(method=="PUT"){writes++;row=claimFixture(revision=2,modified=true,kind=body!!.getString("kind"),explanation=body.getString("explanation"));throw IOException("lost response")}
            if(path.contains("/compare?")) cp(row) else row
        }
        var state=ClaimBrowserState(1,7,callback,{pending},{pending=it});state.load(null,false);state.open(1)
        val intent=ClaimEditIntent(1,7,1,1,"INSUFFICIENT","需要更多资料",false,false);state.submit(intent);assertNotNull(pending)
        state=ClaimBrowserState(1,7,callback,{pending},{pending=it});state.load(null,false);assertEquals(1,writes);state.reconcile();assertNull(pending);assertEquals(1,writes);assertTrue(state.notice!!.contains("已生效"))
    }
    @Test fun unresolvedOriginalVersionRequiresManualRetryAndPausingRevokesRetryPermission()=runBlocking{
        var pending: String?=null;var writes=0
        val callback: suspend (String,String,JSONObject?)->JSONObject={method,path,body->if(method=="PUT"){writes++;if(writes==1)throw IOException("offline");claimFixture(revision=2,modified=true,kind=body!!.getString("kind"),explanation=body.getString("explanation"))}else if(path.contains("/compare?")) cp(claimFixture()) else claimFixture()}
        val state=ClaimBrowserState(1,7,callback,{pending},{pending=it});state.load(null,false);state.open(1);val intent=ClaimEditIntent(1,7,1,1,"INSUFFICIENT","待核对",false,false)
        state.submit(intent);state.reconcile();assertEquals(1,writes);assertTrue(state.retryAllowed);state.paused();assertFalse(state.retryAllowed);state.reconcile();state.submit(intent,true);assertEquals(2,writes);assertNull(pending)
    }
    @Test fun conflictRequiresNewReadAndCannotReplayOldRevision()=runBlocking{
        var pending: String?=null;var writes=0;var row=claimFixture()
        val state=ClaimBrowserState(1,7,{method,path,_->if(method=="PUT"){writes++;row=claimFixture(revision=2);throw AuthApiFailure(409,"CLAIM_COMPARISON_CHANGED")};if(path.contains("/compare?")) cp(row) else row},{pending},{pending=it})
        state.load(null,false);state.open(1);state.submit(ClaimEditIntent(1,7,1,1,"INSUFFICIENT","待核对",false,false));assertNull(pending);assertFalse(state.fresh);state.open(1);assertEquals(2L,state.selected!!.revision);assertEquals(1,writes)
    }
    @Test fun oldConfirmationAfterForegroundRefreshIsRejectedLocallyWithoutThrowOrWrite()=runBlocking{
        for(sourceChanged in listOf(false,true)){
            var pending: String?=null;var writes=0;var row=claimFixture()
            val state=ClaimBrowserState(1,7,{method,path,_->if(method=="PUT")writes++;if(path.contains("/compare?"))cp(row)else row},{pending},{pending=it})
            state.load(null,false);state.open(1);val intent=ClaimEditIntent(1,7,1,1,"INSUFFICIENT","旧确认内容",true,false)
            row=if(sourceChanged)claimFixture(stale=true)else claimFixture(revision=2);state.open(1);state.submit(intent)
            assertEquals(0,writes);assertNull(pending);assertFalse(state.fresh);assertTrue(state.error!!.contains("版本已更新"))
        }
    }
    @Test fun pagingPreservesRowsOnOfflineAndRechecksVideoAndKindFilters()=runBlocking{
        var fail=false;val paths=mutableListOf<String>();var pending: String?=null
        val state=ClaimBrowserState(1,7,{_,path,_->paths.add(path);if(fail)throw IOException("offline");if(path.contains("after=1"))cp(claimFixture(2))else cp(claimFixture(),next=1)},{pending},{pending=it})
        state.load(null,false);state.load(null,false,true);assertEquals(listOf(1L,2L),state.page!!.items.map{it.id});fail=true;state.load(null,false);assertFalse(state.fresh);assertEquals(2,state.page!!.items.size)
        fail=false;state.back();state.load("COMPLEMENTARY",true);assertTrue(paths.last().contains("kind=COMPLEMENTARY"));assertTrue(paths.last().contains("includeHidden=true"))
    }
    @Test fun badOrForeignSavedIntentNeverWritesAndLocalAbandonDoesNotUndoServer()=runBlocking{
        var pending: String?=ClaimEditIntent(2,7,1,1,"AGREEMENT","其他账号",false,false).saved();var writes=0
        val state=ClaimBrowserState(1,7,{method,_,_->if(method=="PUT")writes++;cp()},{pending},{pending=it});assertTrue(state.unresolved);assertNull(state.pending);state.reconcile();state.open(1);assertEquals(0,writes);state.abandon();assertNull(pending);assertTrue(state.notice!!.contains("不会撤回"))
    }
    @Test fun backgroundRefreshDoesNotReadOrWriteUntilForeground(){
        class Owner: androidx.lifecycle.LifecycleOwner{val registry=androidx.lifecycle.LifecycleRegistry(this);override val lifecycle: androidx.lifecycle.Lifecycle get()=registry}
        val lifecycle=Owner();var reads=0
        ui.setContent{CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides lifecycle){ClaimComparisonScreen(1,7,{method,_,_->assertEquals("GET",method);reads++;cp()},{},{})}}
        ui.runOnIdle{lifecycle.registry.currentState=androidx.lifecycle.Lifecycle.State.RESUMED};waitFor("claims_empty");ui.runOnIdle{lifecycle.registry.currentState=androidx.lifecycle.Lifecycle.State.CREATED};val before=reads
        ui.onNodeWithTag("claims_refresh").performClick();ui.waitForIdle();assertEquals(before,reads);ui.runOnIdle{lifecycle.registry.currentState=androidx.lifecycle.Lifecycle.State.RESUMED};ui.waitUntil(30_000){reads>before}
        ui.runOnIdle{lifecycle.registry.currentState=androidx.lifecycle.Lifecycle.State.DESTROYED}
    }
    @Test fun accountSwitchCancelsOldWriteAndNeverReplaysItsIntent(){
        val owner=mutableStateOf(1L);var writes=0;var cancelled=false
        ui.setContent{val user=owner.value;ClaimComparisonScreen(user,7,{method,path,_->if(method=="PUT"){writes++;try{awaitCancellation()}finally{cancelled=true}};if(path.contains("/compare?"))if(user==1L)cp(claimFixture())else cp() else claimFixture()},{},{})}
        open();click("claims_edit");ui.onNodeWithTag("claims_review").performScrollTo().performClick();ui.onNodeWithTag("claims_accept").performClick();ui.waitUntil(30_000){writes==1}
        ui.runOnIdle{owner.value=2};ui.waitUntil(30_000){cancelled};waitFor("claims_empty");ui.onNodeWithTag("claims_pending").assertDoesNotExist();assertEquals(1,writes)
    }
    @Test fun darkSmallWidthLargeFontKeepsEditorConfirmationReachable(){
        ui.setContent{val density=androidx.compose.ui.platform.LocalDensity.current;CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density,1.5f)){
            com.fragpicker.android.core.theme.FragmentsPickerTheme(com.fragpicker.android.core.theme.ThemeMode.DARK){androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(320.dp)){ClaimComparisonScreen(1,7,{_,path,_->if(path.contains("/compare?"))cp(claimFixture())else claimFixture()},{},{})}}
        }}
        open();click("claims_edit");ui.onNodeWithTag("claims_review").performScrollTo().performClick();ui.onNodeWithTag("claims_cancel").assertIsDisplayed()
    }
    @Test fun savedStateRestoresUncertainCommitWithoutReplayingPut(){
        val restore=StateRestorationTester(ui);var writes=0;var row=claimFixture()
        restore.setContent{ClaimComparisonScreen(1,7,{method,path,body->if(method=="PUT"){writes++;row=claimFixture(revision=2,modified=true,kind=body!!.getString("kind"),explanation=body.getString("explanation"));throw IOException("lost response")};if(path.contains("/compare?"))cp(row)else row},{},{})}
        open();click("claims_edit");ui.onNodeWithTag("claims_review").performScrollTo().performClick();ui.onNodeWithTag("claims_accept").performClick();waitFor("claims_pending")
        restore.emulateSavedInstanceStateRestore();waitFor("claims_pending");assertEquals(1,writes);click("claims_reconcile");ui.waitUntil(30_000){ui.onAllNodesWithTag("claims_pending").fetchSemanticsNodes().isEmpty()};assertEquals(1,writes)
    }

}
