package com.fragpicker.android

import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.action.ActionStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.util.UUID

/** Actual application and authenticated APIs against disposable MySQL. No external provider called. */
class ActionDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(60_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun direct(tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun scroll(tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag("actions_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun fill(tag:String,text:String){scroll(tag);ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString(text))}}
    @Test fun realManualAndLocalCandidatePracticeRecreationSourceReviewAndDeletion(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_actions")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun call(method:String,path:String,body:JSONObject?=null)=runBlocking{api.request(method,path,body)}
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",1000).put("endMs",2000).put("note","真实实践片段")).getLong("id")
        ui.onNodeWithTag("home_list").performScrollToNode(hasTestTag("home_actions"));direct("home_actions");wait("actions_list")
        click("actions_new");direct("actions_choice_$segment");scroll("actions_form");fill("actions_title_input","手动求导练习");fill("actions_description","在本地新建项目并记录求导结果");fill("actions_due","2027-01-01");click("actions_save")
        assertEquals(0,call("GET","/api/v1/actions").getJSONArray("items").length());direct("actions_confirm");scroll("actions_title")
        val manual=call("GET","/api/v1/actions").getJSONArray("items").getJSONObject(0).getLong("id");assertEquals("USER_CREATED",call("GET","/api/v1/actions/$manual").getJSONObject("action").getString("origin"))
        fill("actions_description","修订步骤：先核对公式再实践");fill("actions_due","2027-01-02");fill("actions_result","首次实践观察");click("actions_edit");direct("actions_confirm");scroll("actions_title")
        val edited=call("GET","/api/v1/actions/$manual").getJSONObject("action");assertEquals("2027-01-02",edited.getString("dueDate"));assertEquals("修订步骤：先核对公式再实践",edited.getString("description"));assertEquals("首次实践观察",edited.getString("resultNote"));assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length())
        fill("actions_result","已在本地完成求导练习，输出与手算一致");click("actions_complete");assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length());direct("actions_confirm");scroll("actions_status");assertEquals(1,call("GET","/api/v1/actions/events").getJSONArray("items").length())
        ui.activityRule.scenario.recreate();wait("actions_list");scroll("actions_status");ui.onNodeWithTag("actions_status").assertTextContains("已完成",substring=true);assertEquals(1,call("GET","/api/v1/actions").getJSONArray("items").length())
        click("actions_complete");direct("actions_confirm");scroll("actions_status");assertEquals(2,call("GET","/api/v1/actions/events").getJSONArray("items").length())
        // Production detail route, not a claim of decoding fixture OSS media.
        click("actions_play");wait("detail_topics");ui.onNodeWithTag("detail_page").performScrollToNode(hasText("笔记"));ui.onNodeWithText("笔记").performSemanticsAction(SemanticsActions.OnClick){it()}
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("action_segment_$segment"));direct("action_segment_$segment");wait("actions_new");click("actions_new");click("actions_suggest");scroll("actions_quote_0");capture()
        val preview=call("POST","/api/v1/actions/suggestions/preview",JSONObject().put("segmentId",segment));assertTrue(preview.getJSONArray("items").length()>0);assertFalse(preview.getBoolean("persisted"));assertEquals(1,call("GET","/api/v1/actions").getJSONArray("items").length())
        click("actions_pick_0");fill("actions_title_input","采纳候选并核对求导环境");click("actions_save");assertEquals(1,call("GET","/api/v1/actions").getJSONArray("items").length());direct("actions_confirm");scroll("actions_title")
        val local=call("GET","/api/v1/actions").getJSONArray("items").getJSONObject(0).getLong("id");assertNotEquals(manual,local);val localTask=call("GET","/api/v1/actions/$local").getJSONObject("action");assertEquals("USER_REVIEWED_LOCAL",localTask.getString("origin"));assertEquals("OPEN",localTask.getString("status"));assertEquals(2,call("GET","/api/v1/actions/events").getJSONArray("items").length())
        call("PUT","/api/v1/segments/$segment",JSONObject().put("revision",1).put("note","已修订来源，需要重新核对"));click("actions_refresh");scroll("actions_stale");assertTrue(call("GET","/api/v1/actions/$local").isNull("source"));click("actions_rebind_preview");scroll("actions_source");click("actions_rebind");direct("actions_confirm");scroll("actions_complete");ui.onNodeWithTag("actions_complete").assertIsEnabled();assertEquals("CURRENT",call("GET","/api/v1/actions/$local").getString("basisStatus"))
        click("actions_delete");direct("actions_confirm");scroll("actions_open_$manual");click("actions_open_$manual");scroll("actions_stale");click("actions_delete");direct("actions_confirm");scroll("actions_empty")
        assertEquals(0,call("GET","/api/v1/actions").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length());assertEquals(segment,call("GET","/api/v1/segments/$segment").getJSONObject("segment").getLong("id"));assertEquals(0,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"));assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertNull(ActionStore(ui.activity.applicationContext,api.userId,api.baseUrl).read())
    }
    private fun capture(){
        if(android.os.Build.VERSION.SDK_INT<29)return
        val bitmap=ui.onNodeWithTag("actions_list").captureToImage().asAndroidBitmap();val resolver=ui.activity.contentResolver
        val values=ContentValues().apply{put(MediaStore.Images.Media.DISPLAY_NAME,"practice-action-${System.currentTimeMillis()}.png");put(MediaStore.Images.Media.MIME_TYPE,"image/png");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPickerTests");put(MediaStore.Images.Media.IS_PENDING,1)}
        val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!;resolver.openOutputStream(uri)!!.use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))};values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);resolver.update(uri,values,null,null)
    }
}
