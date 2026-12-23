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
import com.fragpicker.android.feature.action.ActionAiStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

/** Production app + authenticated API + actual SDK to explicit local provider fixture. Not a live model quality test. */
class ActionAiDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(60_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun direct(tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun scroll(tag:String,list:String="action_ai_list"){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag(list).performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun click(tag:String,list:String="action_ai_list"){scroll(tag,list);direct(tag)}
    private fun fill(tag:String,text:String,list:String="action_ai_list"){scroll(tag,list);ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString(text))}}
    @Test fun realModelDraftTwoConsentsRecreationApprovalPracticeAndStaleSource(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_actions")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.requestExact(m,p,b)}
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",1000).put("endMs",2000).put("note","模型行动验证")).getLong("id")
        click("home_actions","home_list");click("actions_ai","actions_list");click("action_ai_choose");direct("action_ai_choice_$segment");fill("action_ai_goal","用导数知识设计一个可核对的练习");click("action_ai_preview");scroll("action_ai_cost");ui.onNodeWithTag("action_ai_cost").assertTextContains("device-action-fixture",substring=true);ui.onNodeWithTag("action_ai_cost").assertTextContains("1.00000001",substring=true)
        scroll("action_ai_submit");ui.onNodeWithTag("action_ai_submit").assertIsNotEnabled();assertEquals(0,call("GET","/api/v1/actions/ai/jobs").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/actions").getJSONArray("items").length())
        click("action_ai_consent");click("action_ai_submit");scroll("action_ai_edit_0");capture();val job=call("GET","/api/v1/actions/ai/jobs").getJSONArray("items").getJSONObject(0).getLong("id")
        assertEquals("SUCCEEDED",call("GET","/api/v1/actions/ai/jobs/$job").getJSONObject("job").getString("state"));assertEquals(0,call("GET","/api/v1/actions").getJSONArray("items").length());assertEquals(1,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertEquals("ACTION_GENERATE",call("GET","/api/v1/usage/records").getJSONArray("items").getJSONObject(0).getString("purpose"))
        ui.activityRule.scenario.recreate();wait("action_ai_list");scroll("action_ai_quote_0");assertEquals(1,call("GET","/api/v1/actions/ai/jobs").getJSONArray("items").length())
        scroll("action_ai_edit_0");ui.onNodeWithTag("action_ai_edit_0").performScrollTo().assertIsDisplayed().performClick();ui.onNodeWithTag("action_ai_approve").assertIsNotEnabled();fill("action_ai_title","人工核对的求导练习","action_ai_editor");fill("action_ai_description","先核对公式，再手算并记录输出","action_ai_editor");fill("action_ai_due","2027-01-01","action_ai_editor");click("action_ai_approve_consent","action_ai_editor");assertEquals(0,call("GET","/api/v1/actions").getJSONArray("items").length());direct("action_ai_approve");scroll("action_ai_open_0")
        val task=call("GET","/api/v1/actions").getJSONArray("items").getJSONObject(0).getLong("id");val action=call("GET","/api/v1/actions/$task").getJSONObject("action");assertEquals("USER_REVIEWED_MODEL",action.getString("origin"));assertEquals("OPEN",action.getString("status"));assertEquals("2027-01-01",action.getString("dueDate"));assertEquals("人工核对的求导练习",action.getString("title"));assertEquals(segment,action.getLong("segmentId"));assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length())
        scroll("action_ai_open_0");ui.onNodeWithTag("action_ai_open_0").performScrollTo().assertIsDisplayed().performClick();scroll("actions_title","actions_list");ui.onNodeWithTag("actions_title").assertTextContains("人工核对的求导练习",substring=true);fill("actions_result","已手算并记录输出，核对公式一致","actions_list");click("actions_complete","actions_list");assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length());direct("actions_confirm");scroll("actions_status","actions_list");assertEquals(1,call("GET","/api/v1/actions/events").getJSONArray("items").length())
        // A new source revision makes old model quotes unavailable; no automatic paid regeneration.
        call("PUT","/api/v1/segments/$segment",JSONObject().put("revision",1).put("note","已修订，需要重新核对来源"));click("actions_ai","actions_list");click("action_ai_job_$job");scroll("action_ai_evidence_status");ui.onNodeWithTag("action_ai_quote_0").assertDoesNotExist();assertEquals(1,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertNull(ActionAiStore(ui.activity.applicationContext,api.userId,api.baseUrl).read())
    }
    private fun capture(){
        if(android.os.Build.VERSION.SDK_INT<29)return
        val bitmap=ui.onNodeWithTag("action_ai_list").captureToImage().asAndroidBitmap();val resolver=ui.activity.contentResolver
        val values=ContentValues().apply{put(MediaStore.Images.Media.DISPLAY_NAME,"action-model-${System.currentTimeMillis()}.png");put(MediaStore.Images.Media.MIME_TYPE,"image/png");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPickerTests");put(MediaStore.Images.Media.IS_PENDING,1)}
        val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!;resolver.openOutputStream(uri)!!.use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))};values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);resolver.update(uri,values,null,null)
    }
}
