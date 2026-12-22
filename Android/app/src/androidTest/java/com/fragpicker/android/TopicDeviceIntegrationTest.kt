package com.fragpicker.android

import android.content.ContentValues
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.topic.TopicStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

/** Actual app / authenticated production APIs / disposable MySQL, with explicit saved-content fixtures. */
class TopicDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(60_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun scroll(tag:String){
        try{ui.waitUntil(60_000){runCatching{ui.onNodeWithTag("topics_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
        catch(e:Exception){throw AssertionError("Awaited topic node: $tag\n"+runCatching{ui.onRoot(useUnmergedTree=true).printToString().take(16000)}.getOrDefault("No active semantics root"),e)}
    }
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun direct(tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    @Test fun createsSharedTopicsFromHomeAndDetailRecreatesPlaysSourceAndRemovesWithoutDeletingKnowledge(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_topics")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun get(path:String)=runBlocking{api.request("GET",path)}
        fun post(path:String,body:JSONObject)=runBlocking{api.request("POST",path,body)}
        val hit=post("/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0);val video=hit.getLong("fragmentId")
        val saved=post("/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",1000).put("endMs",2000).put("note","专题共用的时间笔记"));val segment=saved.getLong("id")
        ui.onNodeWithTag("home_list").performScrollToNode(hasTestTag("home_topics"));direct("home_topics");wait("topics_create");click("topics_create");ui.onNodeWithTag("topics_name").performTextInput("数学课程");ui.onNodeWithTag("topics_description").performTextInput("导数与变化率");direct("topics_save");wait("topics_title")
        click("topics_pick_video");ui.onNodeWithTag("topics_candidate_query").performTextInput("导数");direct("topics_candidate_search");wait("topics_candidate_$video");direct("topics_candidate_$video");assertEquals(0,get("/api/v1/topics").getJSONArray("items").getJSONObject(0).getLong("fragmentCount"));direct("topics_confirm");click("topics_tab_segments");scroll("topics_play_segment_$segment")
        val first=get("/api/v1/topics").getJSONArray("items").getJSONObject(0);val firstId=first.getLong("id");assertEquals(1,first.getLong("fragmentCount"));assertTrue(get("/api/v1/topics/$firstId/segments").getJSONArray("items").toString().contains("专题共用的时间笔记"))
        click("topics_edit");ui.onNodeWithTag("topics_name").performTextReplacement("数学课程 · 复习");direct("topics_save");ui.activityRule.scenario.recreate();wait("topics_title");scroll("topics_title");ui.onNodeWithTag("topics_title").assertTextEquals("数学课程 · 复习")
        scroll("topics_query");ui.onNodeWithTag("topics_query").performTextReplacement("..");click("topics_filter");wait("topics_no_videos");ui.onNodeWithTag("topics_error").assertDoesNotExist()
        scroll("topics_query");ui.onNodeWithTag("topics_query").performTextReplacement("");click("topics_filter")
        click("topics_tab_segments");scroll("topics_play_segment_$segment");capture();click("topics_play_segment_$segment");wait("detail_topics")
        // Source playback navigation is real; fixture media metadata does not certify actual OSS playback.
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("detail_topics"));direct("detail_topics");wait("topics_create");click("topics_create");ui.onNodeWithTag("topics_name").performTextInput("考试准备");direct("topics_save");wait("topics_add_current");click("topics_add_current");direct("topics_confirm");click("topics_tab_segments");scroll("topics_play_segment_$segment");ui.onNodeWithText("专题共用的时间笔记").assertExists()
        val memberships=get("/api/v1/topics?fragmentId=$video").getJSONArray("items");assertEquals(2,memberships.length());val secondId=memberships.getJSONObject(0).getLong("id");assertNotEquals(firstId,secondId)
        click("topics_remove_current");direct("topics_confirm");wait("topics_no_videos");assertEquals(1,get("/api/v1/topics?fragmentId=$video").getJSONArray("items").length());assertEquals(segment,get("/api/v1/segments/$segment").getJSONObject("segment").getLong("id"))
        click("topics_delete");direct("topics_confirm");wait("topics_create");assertEquals(1,get("/api/v1/topics").getJSONArray("items").length());assertEquals(firstId,get("/api/v1/topics").getJSONArray("items").getJSONObject(0).getLong("id"))
        assertEquals(0,get("/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,get("/api/v1/reviews/recap").getInt("todayReviewEvents"));assertNull(TopicStore(ui.activity.applicationContext,api.userId,api.baseUrl).read())
    }
    private fun capture(){
        if(android.os.Build.VERSION.SDK_INT<29)return
        val bitmap=ui.onNodeWithTag("topics_list").captureToImage().asAndroidBitmap();val resolver=ui.activity.contentResolver
        val values=ContentValues().apply{put(MediaStore.Images.Media.DISPLAY_NAME,"topic-shared-segments-${System.currentTimeMillis()}.png");put(MediaStore.Images.Media.MIME_TYPE,"image/png");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPickerTests");put(MediaStore.Images.Media.IS_PENDING,1)}
        val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!;resolver.openOutputStream(uri)!!.use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))};values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);resolver.update(uri,values,null,null)
    }
}
