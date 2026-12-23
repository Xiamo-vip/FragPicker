package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

/** Explicit real existing-account/OSS-frame acceptance; no provider fixtures or video submission. */
class FrameBackfillDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(60000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun frameClick(tag:String){
        ui.waitUntil(20000){runCatching {
            ui.onNodeWithTag("frame_upgrade_list").performScrollToNode(hasTestTag(tag))
            ui.onNodeWithTag(tag).assertIsDisplayed()
        }.isSuccess}
        ui.onNodeWithTag(tag).performClick()
    }
    @Test fun confirmsOnlyOnceAndRestoresRealFrameTaskFromUpgradeCenter(){
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend")=="true" && args.getString("class")==javaClass.name)
        val port=requireNotNull(args.getString("coreApiPort")).toInt()
        require(port in 1024..65535)
        require(BuildConfig.API_BASE_URL.trimEnd('/')=="http://10.0.2.2:$port")
        val video=requireNotNull(args.getString("coreFragment")).toLong()
        val username=requireNotNull(args.getString("coreUsername"))
        ui.waitUntil(60000){ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isNotEmpty() || ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        if(ui.onAllNodesWithTag("nav_HOME").fetchSemanticsNodes().isEmpty()){
            ui.onNodeWithTag("login_username").performTextInput(username)
            ui.onNodeWithTag("login_password").performTextInput(requireNotNull(args.getString("corePassword")))
            ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("nav_HOME")
        }
        val app=ui.activity.application as FragPickerApplication
        val user=runBlocking{app.authRepository.restore()!!}
        assertEquals(username,user.username);assertEquals(args.getString("coreInstance"),user.serverInstanceId)
        assertTrue(user.id>=requireNotNull(args.getString("coreOwnerFloor")).toLong())
        val api=JsonApi(app.authRepository,user.id)
        fun get(path:String)=runBlocking{api.request("GET",path)}
        val endpoint="/api/v1/backfills/frame-embeddings"
        val before=get(endpoint).getJSONArray("items")
        val prior=(0 until before.length()).map{before.getJSONObject(it)}.first{it.getLong("fragmentId")==video}
        ui.onNodeWithTag("nav_SETTINGS").performClick();wait("settings_upgrade")
        ui.onNodeWithTag("settings_upgrade").performScrollTo().performClick();wait("backfill_list")
        ui.onNodeWithTag("backfill_list").performScrollToNode(hasTestTag("backfill_frames"))
        ui.onNodeWithTag("backfill_frames").performClick();wait("frame_upgrade_list")
        frameClick("frame_upgrade_open_${prior.getLong("id")}");wait("detail_page")
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("detail_upgrade"))
        ui.onNodeWithTag("detail_upgrade").performClick();wait("backfill_list")
        ui.onNodeWithTag("backfill_list").performScrollToNode(hasTestTag("backfill_frames"))
        ui.onNodeWithTag("backfill_frames").performClick();wait("frame_upgrade_list")
        frameClick("frame_upgrade_create")
        assertEquals(before.length(),get(endpoint).getJSONArray("items").length())
        ui.onNodeWithText("暂不操作").performClick()
        assertEquals(before.length(),get(endpoint).getJSONArray("items").length())
        frameClick("frame_upgrade_create");ui.onNodeWithTag("frame_upgrade_confirm").performClick();wait("frame_upgrade_notice")
        val created=get(endpoint).getJSONArray("items")
        assertEquals(before.length()+1,created.length())
        val task=created.getJSONObject(created.length()-1);val id=task.getLong("id")
        assertEquals(video,task.getLong("fragmentId"));assertEquals(12,task.getInt("totalFrames"))
        assertTrue(task.getLong("controlRevision")>=1)
        frameClick("frame_upgrade_pause_$id");ui.onNodeWithTag("frame_upgrade_confirm").performClick()
        ui.waitUntil(20000){get("$endpoint/$id").getString("state")=="PAUSED"}
        ui.waitUntil(20000){ui.onAllNodes(hasTestTag("frame_upgrade_resume_$id") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        val frozen=get("$endpoint/$id").getInt("completedFrames")
        ui.activityRule.scenario.recreate();wait("frame_upgrade_list")
        assertEquals(created.length(),get(endpoint).getJSONArray("items").length())
        assertEquals("PAUSED",get("$endpoint/$id").getString("state"))
        assertEquals(frozen,get("$endpoint/$id").getInt("completedFrames"))
        ui.waitUntil(20000){runCatching {
            ui.onNodeWithTag("frame_upgrade_list").performScrollToNode(hasTestTag("frame_upgrade_task_$id"))
            ui.onNodeWithTag("frame_upgrade_task_$id").assert(hasAnyDescendant(hasText("画面搜索 · 已暂停")))
        }.isSuccess}
        val shot=requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir,"frame-upgrade-paused.png").outputStream().use {
            assertTrue(shot.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
        }
        shot.recycle()
        frameClick("frame_upgrade_resume_$id");ui.onNodeWithTag("frame_upgrade_confirm").performClick()
        ui.waitUntil(120000){get("$endpoint/$id").getString("state")=="SUCCEEDED"}
        ui.onNodeWithTag("frame_upgrade_refresh").performClick()
        ui.waitUntil(20000){runCatching {
            ui.onNodeWithTag("frame_upgrade_list").performScrollToNode(hasTestTag("frame_upgrade_task_$id"))
            ui.onNodeWithTag("frame_upgrade_task_$id").assert(hasAnyDescendant(hasText("已处理 12 / 12 张关键帧")))
        }.isSuccess}
        assertEquals("READY",get("/api/v1/fragments/$video").getString("status"))
        InstrumentationRegistry.getInstrumentation().sendStatus(2,android.os.Bundle().apply{
            putString("frameEvidence","REAL_ANDROID_FRAME_CREATE_CONFIRM_CANCEL_PAUSE_RESTORE_RESUME_COMPLETE total=12; no video submission")
        })
    }
}
