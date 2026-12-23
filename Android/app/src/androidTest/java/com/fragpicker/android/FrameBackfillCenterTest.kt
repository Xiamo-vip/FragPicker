package com.fragpicker.android

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.fragpicker.android.feature.backfill.*
import com.fragpicker.android.core.auth.AuthApiFailure
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException

private val FRAME = UpgradeKind.FRAME
private fun frameTask(id: Long=1, video: Long=9, state: String="PENDING", revision: Long=1, done: Int=0) =
    JSONObject().put("id",id).put("fragmentId",video).put("modelVersion","chinese-clip:v1")
        .put("state",state).put("revision",revision).put("completedFrames",done).put("totalFrames",2)
private fun framePage(vararg tasks: JSONObject, next: Long?=null) = JSONObject()
    .put("items",org.json.JSONArray(tasks.toList())).put("nextAfter",next ?: JSONObject.NULL)

class FrameBackfillCenterTest {
    @get:Rule val ui = createComposeRule()
    private fun openFrames() {
        ui.onNodeWithTag("backfill_list").performScrollToNode(hasTestTag("backfill_frames"))
        ui.onNodeWithTag("backfill_frames").performClick(); ui.waitForIdle()
    }
    private fun click(tag: String) {
        ui.onNodeWithTag("frame_upgrade_list").performScrollToNode(hasTestTag(tag))
        ui.onNodeWithTag(tag).performClick()
    }
    private fun confirm() { ui.onNodeWithTag("frame_upgrade_confirm").performClick(); ui.waitForIdle() }

    @Test fun requiresConfirmationAndCancelDoesNotPost() {
        var posts=0;var opened=0L
        ui.setContent { BackfillCenter(1,{method,path,body,key ->
            if(method=="GET") framePage() else {
                posts++;assertEquals(FRAME.path,path);assertTrue(body!!.getBoolean("confirmed"))
                assertEquals(9L,body.getLong("fragmentId"));assertEquals(2,body.length())
                assertNotNull(java.util.UUID.fromString(key));frameTask()
            }
        },{}, {opened=it},9,"测试资料") }
        openFrames();click("frame_upgrade_create");assertEquals(0,posts)
        ui.onNodeWithText("暂不操作").performClick();assertEquals(0,posts)
        click("frame_upgrade_create");confirm();assertEquals(1,posts)
        click("frame_upgrade_open_1");assertEquals(9L,opened)
    }

    @Test fun pauseResumeAndCancelUseFrameRevisionContract() {
        var current=frameTask(state="RUNNING",revision=4);val writes=mutableListOf<String>()
        ui.setContent { BackfillCenter(1,{method,path,body,_ ->
            if(!path.startsWith(FRAME.path)) framePage()
            else if(method=="GET") { if(path.contains('?')) framePage(current) else current }
            else {
                assertEquals(1,body!!.length());assertEquals(current.getLong("revision"),body.getLong("expectedRevision"))
                val action=path.substringAfterLast('/');writes+=action
                current=frameTask(state=when(action){"pause"->"PAUSED";"resume"->"PENDING";else->"CANCELLED"},revision=current.getLong("revision")+1)
                current
            }
        },{},{}) }
        openFrames()
        for(action in listOf("pause","resume","cancel")){click("frame_upgrade_${action}_1");confirm()}
        assertEquals(listOf("pause","resume","cancel"),writes)
    }

    @Test fun retriesRemainingFramesWithoutCreatingAnotherTask() {
        var writes=0;var current=frameTask(state="FAILED",revision=6,done=1)
        ui.setContent { BackfillCenter(1,{method,path,body,key ->
            if(!path.startsWith(FRAME.path)) framePage()
            else if(method=="GET") {if(path.contains('?')) framePage(current) else current}
            else { writes++;assertEquals("${FRAME.path}/1/retry",path);assertNull(key)
                assertEquals(6L,body!!.getLong("expectedRevision"));assertFalse(body.has("fragmentId"))
                current=frameTask(revision=7,done=1);current }
        },{},{}) }
        openFrames();click("frame_upgrade_retry_1");confirm();assertEquals(1,writes)
        ui.onNodeWithText("已处理 1 / 2 张关键帧").assertExists()
    }

    @Test fun ambiguousCreateRestoresOnlyIntentAndKeepsSameKey() {
        val restore=StateRestorationTester(ui);val keys=mutableListOf<String?>()
        restore.setContent { BackfillCenter(1,{method,path,body,key ->
            if(method=="GET") framePage() else {
                assertEquals(FRAME.path,path);assertTrue(body!!.getBoolean("confirmed"));keys+=key
                if(keys.size==1)throw IOException("response lost")
                frameTask()
            }
        },{},{},9) }
        openFrames();click("frame_upgrade_create");confirm();assertEquals(1,keys.size)
        restore.emulateSavedInstanceStateRestore();ui.waitForIdle();assertEquals(1,keys.size)
        click("frame_upgrade_retry");assertEquals(2,keys.size);assertEquals(keys[0],keys[1])
    }

    @Test fun staleRevisionRequiresRefreshAndFreshConfirmation() {
        var current=frameTask(state="RUNNING");var writes=0
        ui.setContent { BackfillCenter(1,{method,path,body,_ ->
            if(!path.startsWith(FRAME.path)) framePage()
            else if(method=="GET") {if(path.contains('?')) framePage(current) else current}
            else {writes++;if(writes==1){current=frameTask(state="RUNNING",revision=2);throw AuthApiFailure(409,"FRAME_UPGRADE_CHANGED")}
                assertEquals(2L,body!!.getLong("expectedRevision"));current=frameTask(state="PAUSED",revision=3);current}
        },{},{}) }
        openFrames();click("frame_upgrade_pause_1");confirm()
        ui.onNodeWithTag("frame_upgrade_list").performScrollToNode(hasTestTag("frame_upgrade_retry"))
        ui.onNodeWithTag("frame_upgrade_retry").assertIsNotEnabled()
        click("frame_upgrade_discard");assertEquals(1,writes)
        click("frame_upgrade_pause_1");confirm();assertEquals(2,writes)
    }

    @Test fun parsersAreKindBoundedAndPreserveHistoryCursor() {
        val task=frameTask(id=Long.MAX_VALUE,video=Long.MAX_VALUE)
        assertEquals(Long.MAX_VALUE,IndexTask.read(task,FRAME).id)
        for(bad in listOf(frameTask().put("completedFrames",3),frameTask().put("totalFrames",61),
            frameTask().put("revision",0),frameTask().put("id",1.5),frameTask(state="SUCCEEDED")))
            assertThrows(IllegalArgumentException::class.java){IndexTask.read(bad,FRAME)}
        val list=IndexTaskList(FRAME);list.page(framePage(frameTask(),next=1),0)
        list.merge(IndexTask.read(frameTask(id=90),FRAME));assertEquals(1L,list.cursor)
        list.page(framePage(frameTask(id=2)),1);assertEquals(listOf(1L,2L,90L),list.rows.map{it.id})
        val operation=IndexOperation("retry",9,1,"FAILED",2,kind=FRAME)
        assertEquals(operation,IndexOperation.read(operation.json()))
        assertThrows(IllegalArgumentException::class.java){IndexOperation.read(operation.json().replace("FRAME","INDEX"))}
    }

    @Test fun controlTokenSurvivesProgressDuringConfirmationButRefreshesAfterUserAction() {
        var current=frameTask(state="RUNNING").put("controlRevision",1L);var posts=0
        ui.setContent { BackfillCenter(1,{method,path,body,_ ->
            if(!path.startsWith(FRAME.path)) framePage()
            else if(method=="GET") {if(path.contains('?')) framePage(current) else current}
            else {
                posts++
                assertEquals(current.getLong("controlRevision"),body!!.getLong("expectedControlRevision"))
                if(posts==1){assertEquals(1L,body.getLong("expectedRevision"));assertEquals(5L,current.getLong("revision"))}
                current=frameTask(state=if(posts==1)"PAUSED" else "PENDING",revision=current.getLong("revision")+1)
                    .put("controlRevision",posts+1L)
                current
            }
        },{},{}) }
        openFrames();click("frame_upgrade_pause_1")
        ui.runOnIdle { current=frameTask(state="RUNNING",revision=5).put("controlRevision",1L) }
        confirm();click("frame_upgrade_resume_1");confirm();assertEquals(2,posts)
        val operation=IndexOperation("pause",9,1,"RUNNING",7,kind=FRAME,controlRevision=3)
        assertEquals(operation,IndexOperation.read(operation.json()))
        assertEquals(3L,operation.body().getLong("expectedControlRevision"))
    }

    @Test fun changingAccountCancelsOldWriteAndDoesNotReplayIt() {
        val owner=mutableLongStateOf(1);var started=0;var cancelled=0;var foreign=0
        ui.setContent { val account=owner.longValue
            BackfillCenter(account,{method,_,_,_ ->
                if(method=="GET") framePage()
                else if(account==1L){started++;try{kotlinx.coroutines.awaitCancellation()}finally{cancelled++}}
                else{foreign++;frameTask()}
            },{},{},9)
        }
        openFrames();click("frame_upgrade_create");confirm()
        ui.waitUntil(5000){started==1};ui.runOnIdle{owner.longValue=2};ui.waitUntil(5000){cancelled==1}
        ui.onNodeWithTag("frame_upgrade_retry").assertDoesNotExist();assertEquals(0,foreign)
        openFrames();ui.onNodeWithTag("frame_upgrade_retry").assertDoesNotExist()
    }
}
