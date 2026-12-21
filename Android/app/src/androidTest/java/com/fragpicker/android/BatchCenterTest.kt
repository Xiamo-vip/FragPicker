package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.feature.backfill.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException

private fun batchData(id: Long=1,state: String="DRAFT",revision: Long=0,q: Int=1,s: Int=0,f: Int=0,k: Int=0,c: Int=0,expired: Boolean=false) = JSONObject()
    .put("id",id).put("kind","INDEX").put("state",state).put("revision",revision).put("fromDate","2026-10-06").put("toDate","2026-10-06")
    .put("counts",JSONObject().put("total",q+s+f+k+c).put("queued",q).put("active",0).put("succeeded",s).put("failed",f).put("skipped",k).put("cancelled",c))
    .put("estimatedAdditionalCloudCost",0).put("estimatedDurationSeconds",JSONObject.NULL).put("previewExpired",expired).put("expiresAt","2026-10-06T04:15:00")
private fun batchItem(n: Int=1,state: String="QUEUED",video: Long?=9) = JSONObject().put("ordinal",n)
    .put("fragmentId",video ?: JSONObject.NULL).put("title","测试资料 $n").put("state",state).put("attempt",0).put("taskId",JSONObject.NULL).put("reason",JSONObject.NULL)
private fun batchPage(vararg values: JSONObject,next: Long?=null) = JSONObject().put("items",JSONArray(values.toList())).put("nextAfter",next ?: JSONObject.NULL)

class BatchCenterTest {
    @get:Rule val ui = createComposeRule()
    private fun scroll(tag: String) { ui.onNodeWithTag("batch_list").performScrollToNode(hasTestTag(tag)) }
    private fun click(tag: String) { scroll(tag);ui.onNodeWithTag(tag).performClick();ui.waitForIdle() }
    private fun open(id: Long=1) = click("batch_view_$id")
    private fun accept() { ui.onNodeWithTag("batch_accept").performClick();ui.waitForIdle() }
    private fun dates(from: String="2026-10-06",to: String="2026-10-06") {
        scroll("batch_from");ui.onNodeWithTag("batch_from").performTextReplacement(from)
        scroll("batch_to");ui.onNodeWithTag("batch_to").performTextReplacement(to)
    }

    @Test fun validatesDatesUsesCalendarAndNeverStartsBeforeConfirmation() {
        var b=batchData();val posts=mutableListOf<String>()
        ui.setContent { BatchCenter(1,{ method,path,body,_ ->
            when {
                method=="POST" -> { posts+=path
                    if(path.endsWith("/previews")) {assertEquals("2026-10-06",body!!.getString("fromDate"));assertEquals("2026-10-06",body.getString("toDate"))}
                    else {assertEquals("DRAFT",body!!.getString("expectedState"));b=batchData(state="PENDING",revision=1)};b }
                path.contains("/items?") -> batchPage(batchItem())
                path.contains('?') -> batchPage()
                else -> b
            }
        },{},{}) }
        dates("2026-02-30");click("batch_preview");assertTrue(posts.isEmpty());ui.onNodeWithTag("batch_error").assertExists()
        dates();click("batch_calendar");ui.onNodeWithTag("batch_date_picker").assertExists()
        ui.onNodeWithTag("batch_calendar_accept").performClick();click("batch_preview")
        ui.onNodeWithTag("batch_state").assertTextEquals("仅预览，尚未开始");assertEquals(1,posts.size)
        click("batch_confirm");assertEquals(1,posts.size);accept()
        ui.onNodeWithTag("batch_state").assertTextEquals("等待处理");assertEquals(2,posts.size)
    }
    @Test fun pauseResumeCancelCarryConfirmedStateAndRevision() {
        var b=batchData(state="RUNNING",revision=4);val actions=mutableListOf<String>()
        ui.setContent { BatchCenter(1,{ method,path,body,_ ->
            if(method=="POST") {
                assertEquals(b.getString("state"),body!!.getString("expectedState"));assertEquals(b.getLong("revision"),body.getLong("expectedRevision"))
                val action=path.substringAfterLast('/');actions+=action
                b=batchData(state=when(action){"pause"->"PAUSED";"resume"->"PENDING";else->"CANCELLED"},revision=b.getLong("revision")+1);b
            } else when { path.contains("/items?")->batchPage(batchItem());path.contains('?')->batchPage(b);else->b }
        },{},{}) }
        open();for(action in listOf("pause","resume","cancel")){click("batch_$action");accept()}
        assertEquals(listOf("pause","resume","cancel"),actions)
        ui.onNodeWithTag("batch_state").assertTextEquals("已取消")
    }
    @Test fun lostPreviewResponseRestoresWithoutReplayAndUsesSameUuid() {
        val restore=StateRestorationTester(ui);val keys=mutableListOf<String?>()
        var result=batchData()
        restore.setContent { BatchCenter(1,{ method,path,body,key ->
            if(method=="POST") {keys+=key;if(keys.size==1)throw IOException("response lost")
                // Another device may already have confirmed the same retained batch.
                result=batchData(state="PENDING",revision=1).put("fromDate",body!!.getString("fromDate")).put("toDate",body.getString("toDate"));result}
            else when{path.contains("/items?")->batchPage(batchItem());path.contains('?')->batchPage();else->result}
        },{},{}) }
        click("batch_preview");assertEquals(1,keys.size)
        restore.emulateSavedInstanceStateRestore();ui.waitForIdle();assertEquals(1,keys.size)
        click("batch_repeat");assertEquals(2,keys.size);assertEquals(keys[0],keys[1]);assertNotNull(java.util.UUID.fromString(keys[0]))
        ui.onNodeWithTag("batch_state").assertTextEquals("等待处理")
        ui.onNodeWithTag("batch_notice").assertTextEquals("已找回原批次：等待处理，没有另建批次。")
    }
    @Test fun staleVersionBlocksRetryUntilDiscardAndFreshConfirmation() {
        var b=batchData(state="RUNNING",revision=1);var writes=0
        ui.setContent { BatchCenter(1,{method,path,body,_ ->
            if(method=="POST") {writes++;if(writes==1){b=batchData(state="RUNNING",revision=2);throw AuthApiFailure(409,"BATCH_CHANGED")}
                assertEquals(2L,body!!.getLong("expectedRevision"));b=batchData(state="PAUSED",revision=3);b}
            else when{path.contains("/items?")->batchPage(batchItem());path.contains('?')->batchPage(b);else->b}
        },{},{}) }
        open();click("batch_pause");accept();scroll("batch_repeat");ui.onNodeWithTag("batch_repeat").assertIsNotEnabled()
        click("batch_discard");assertEquals(1,writes)
        click("batch_pause");accept();assertEquals(2,writes);ui.onNodeWithTag("batch_state").assertTextEquals("已暂停")
    }
    @Test fun expiredPreviewCannotConfirmAndDeletedSourceCannotOpen() {
        val b=batchData(q=0,k=1,expired=true)
        ui.setContent { BatchCenter(1,{_,path,_,_->when {path.contains("/items?")->batchPage(batchItem(video=null,state="SKIPPED"));path.contains('?')->batchPage(b);else->b}},{},{fail("Deleted source opened")}) }
        open();scroll("batch_confirm");ui.onNodeWithTag("batch_confirm").assertIsNotEnabled()
        scroll("batch_source_1");ui.onNodeWithTag("batch_source_1").assertIsNotEnabled();ui.onNodeWithText("1. 资料已删除").assertExists()
    }
    @Test fun retriesOnlyFailedOrdinalAndOpensOwnedSource() {
        var b=batchData(state="COMPLETED_WITH_ERRORS",revision=7,q=0,s=1,f=1);var pathWritten="";var opened=0L
        ui.setContent { BatchCenter(1,{method,path,body,_->
            if(method=="POST"){pathWritten=path;assertEquals(7L,body!!.getLong("expectedRevision"));b=batchData(state="PENDING",revision=8,q=1,s=1);b}
            else when{path.contains("/items?")->batchPage(batchItem(1,"SUCCEEDED",11),batchItem(2,"FAILED",12));path.contains('?')->batchPage(b);else->b}
        },{},{opened=it}) }
        open();ui.onNodeWithTag("batch_retry_1").assertDoesNotExist();click("batch_retry_2");accept()
        assertEquals("$INDEX_BATCHES/1/items/2/retry",pathWritten)
        click("batch_source_1");assertEquals(11L,opened)
    }
    @Test fun creatingNewerPreviewDoesNotSkipUnloadedHistory() {
        val paths=mutableListOf<String>();var created=batchData(90)
        ui.setContent { BatchCenter(1,{method,path,body,_->
            if(method=="POST"){created=batchData(90).put("fromDate",body!!.getString("fromDate")).put("toDate",body.getString("toDate"));created}
            else when {
                path.contains("/items?")->batchPage(batchItem())
                path.contains('?')->{paths+=path;if(path.contains("after=0&"))batchPage(batchData(1,"COMPLETED",q=0,s=1),next=1)else batchPage(batchData(2,"COMPLETED",q=0,s=1))}
                else->created
            }
        },{},{}) }
        click("batch_preview");ui.onNodeWithTag("batch_back").performClick();click("batch_more")
        assertTrue(paths.any{it.contains("after=1&")});scroll("batch_row_2");ui.onNodeWithTag("batch_row_2").assertExists()
    }
    @Test fun pagesFixedItemsAndOpensLastSource() {
        val b=batchData(q=21);var opened=0L
        ui.setContent { BatchCenter(1,{_,path,_,_->when{
            path.contains("/items?")->if(path.contains("after=0&"))batchPage(*(1..20).map{batchItem(it,video=100L+it)}.toTypedArray(),next=20)else batchPage(batchItem(21,video=121))
            path.contains('?')->batchPage(b);else->b
        }},{},{opened=it}) }
        open();click("batch_items_more");click("batch_source_21");assertEquals(121L,opened)
    }
    @Test fun offlineReadCanRefreshAndMetadataBackoffIsVisible() {
        var reads=0
        val b=batchData(state="PENDING").put("errorCode","BATCH_INTERNAL_ERROR").put("nextAttemptAt","2026-10-06T04:00:30")
        ui.setContent { BatchCenter(1,{_,path,_,_->if(++reads==1)throw IOException("offline")else when{path.contains("/items?")->batchPage(batchItem());path.contains('?')->batchPage(b);else->b}},{},{}) }
        ui.onNodeWithTag("batch_error").assertExists();ui.onNodeWithTag("batch_empty").assertDoesNotExist()
        ui.onNodeWithTag("batch_refresh").performClick();open()
        scroll("batch_state");ui.onNodeWithText("批次错误：BATCH_INTERNAL_ERROR").assertExists()
        ui.onNodeWithText("下次调度检查：10-06 12:00:30 北京时间").assertExists()
    }
    @Test fun foregroundPollsButBackgroundNeverPollsOrWrites() {
        val owner=object:androidx.lifecycle.LifecycleOwner{val registry=androidx.lifecycle.LifecycleRegistry(this);override val lifecycle:androidx.lifecycle.Lifecycle get()=registry}
        ui.runOnUiThread{owner.registry.currentState=androidx.lifecycle.Lifecycle.State.STARTED}
        val reads=java.util.concurrent.atomic.AtomicInteger();var writes=0;val b=batchData(state="RUNNING")
        ui.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) {
            BatchCenter(1,{method,path,_,_->if(method=="POST"){writes++;b}else{reads.incrementAndGet();if(path.contains('?')){if(path.contains("after=0&"))batchPage(b)else batchPage()}else b}},{},{})
        } }
        ui.waitUntil(10_000){reads.get()>=3};ui.runOnUiThread{owner.registry.currentState=androidx.lifecycle.Lifecycle.State.CREATED};ui.waitForIdle()
        val stopped=reads.get();Thread.sleep(5_500);assertEquals(stopped,reads.get());assertEquals(0,writes)
    }
    @Test fun accountChangeCancelsPendingPreviewAndDoesNotReplay() {
        val owner=androidx.compose.runtime.mutableLongStateOf(1);val started=java.util.concurrent.atomic.AtomicInteger();val cancelled=java.util.concurrent.atomic.AtomicInteger();var otherWrites=0
        ui.setContent { val account=owner.longValue;BatchCenter(account,{method,_,_,_->
            if(method=="GET")batchPage()else if(account==1L){started.incrementAndGet();try{kotlinx.coroutines.awaitCancellation()}finally{cancelled.incrementAndGet()}}
            else{otherWrites++;batchData()}
        },{},{}) }
        click("batch_preview");ui.waitUntil(5_000){started.get()==1};ui.runOnIdle{owner.longValue=2};ui.waitUntil(5_000){cancelled.get()==1}
        ui.onNodeWithTag("batch_repeat").assertDoesNotExist();scroll("batch_preview");ui.onNodeWithTag("batch_preview").assertIsEnabled();assertEquals(0,otherWrites)
    }
    @Test fun validatesCountsCostPagingDatesAndOperationSlots() {
        assertThrows(IllegalArgumentException::class.java){IndexBatch.read(batchData().put("estimatedAdditionalCloudCost",0.5))}
        assertThrows(IllegalArgumentException::class.java){IndexBatch.read(batchData().apply{getJSONObject("counts").put("total",9)})}
        assertThrows(IllegalArgumentException::class.java){dateRange("2026-10-07","2026-10-06")}
        assertThrows(IllegalArgumentException::class.java){BatchOperation.read(BatchOperation("retry",1,"RUNNING",0,0).json())}
        val history=BatchHistory();history.merge(IndexBatch.read(batchData(revision=3)));history.merge(IndexBatch.read(batchData(revision=1)));assertEquals(3L,history.rows.single().revision)
        assertThrows(IllegalArgumentException::class.java){history.page(batchPage(batchData(),next=2),0)}
        val rows=BatchItems();assertThrows(IllegalArgumentException::class.java){rows.page(batchPage(batchItem(2)),0)};assertEquals(0,rows.cursor)
        assertEquals("10-06 12:00:00 北京时间",beijingTime("2026-10-06T04:00:00"))
    }
}
