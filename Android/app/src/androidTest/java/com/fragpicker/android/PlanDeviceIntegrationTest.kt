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
import com.fragpicker.android.feature.plan.PlanStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.util.UUID

/** Actual application and authenticated APIs against disposable MySQL. No external provider called. */
class PlanDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(60_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun direct(tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun scroll(tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag("plans_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun fill(tag:String,text:String){scroll(tag);ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString(text))}}
    @Test fun realTopicPreviewConfirmationQuizProgressRecreationSourceNavigationAndDeletion(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_topics")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun call(method:String,path:String,body:JSONObject?=null)=runBlocking{api.request(method,path,body)}
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",1000).put("endMs",2000).put("note","学习计划的原始片段")).getLong("id")
        val card=call("POST","/api/v1/reviews/cards",JSONObject().put("segmentId",segment).put("requestId",UUID.randomUUID().toString()).put("question","导数描述什么？").put("answer","函数的瞬时变化率")).getJSONObject("detail").getJSONObject("card").getLong("id")
        val topic=call("POST","/api/v1/topics",JSONObject().put("requestKey",UUID.randomUUID().toString()).put("name","数学考试专题").put("description","真实原文与片段")).getLong("id")
        call("PUT","/api/v1/topics/$topic/fragments/$video",JSONObject().put("revision",1))
        ui.onNodeWithTag("home_list").performScrollToNode(hasTestTag("home_topics"));direct("home_topics");wait("topics_list");ui.onNodeWithTag("topics_list").performScrollToNode(hasTestTag("topics_open_$topic"));direct("topics_open_$topic");ui.onNodeWithTag("topics_list").performScrollToNode(hasTestTag("topics_plans"));direct("topics_plans");wait("plans_new")
        click("plans_new");fill("plans_goal","七天复习我的导数资料");fill("plans_days","7");fill("plans_minutes","20");fill("plans_start","2026-12-25");click("plans_choose_videos");direct("plans_choice_$video");direct("plans_choices_apply");click("plans_preview");scroll("plans_draft")
        assertEquals(0,call("GET","/api/v1/learning-plans?topicId=$topic").getJSONArray("items").length());click("plans_save");assertEquals(0,call("GET","/api/v1/learning-plans?topicId=$topic").getJSONArray("items").length());direct("plans_confirm");scroll("plans_title")
        val plans=call("GET","/api/v1/learning-plans?topicId=$topic").getJSONArray("items");assertEquals(1,plans.length());val id=plans.getJSONObject(0).getLong("id");val detail=call("GET","/api/v1/learning-plans/$id");assertEquals("CURRENT",detail.getString("evidenceStatus"));assertEquals(video,detail.getJSONObject("request").getJSONArray("videoIds").getLong(0));val step=detail.getJSONArray("steps").getJSONObject(0).getLong("id")
        click("plans_complete_$step");assertEquals(0,call("GET","/api/v1/learning-plans/$id").getJSONObject("plan").getInt("completedSteps"));direct("plans_confirm");scroll("plans_progress");ui.onNodeWithTag("plans_progress").assertTextContains("1/",substring=true)
        ui.activityRule.scenario.recreate();wait("plans_list");scroll("plans_progress");ui.onNodeWithTag("plans_progress").assertTextContains("1/",substring=true);assertEquals(1,call("GET","/api/v1/learning-plans?topicId=$topic").getJSONArray("items").length())
        click("plans_complete_$step");direct("plans_confirm");scroll("plans_progress");ui.onNodeWithTag("plans_progress").assertTextContains("0/",substring=true)
        val draft=detail.getJSONObject("draft");val specs=draft.getJSONArray("days").getJSONObject(0).getJSONArray("steps");val quizOrdinal=(0 until specs.length()).map{specs.getJSONObject(it)}.first{it.getString("kind")=="QUIZ"}.getInt("ordinal")
        click("plans_quiz_$quizOrdinal");direct("plans_quiz_reveal");ui.onNodeWithTag("plans_quiz_answer").assertTextEquals("函数的瞬时变化率");ui.onNodeWithText("返回计划").performSemanticsAction(SemanticsActions.OnClick){it()}
        scroll("plans_step_0");capture()
        // Source navigation enters the production detail route; fixture OSS metadata is not proof of video decoding.
        click("plans_play_0");wait("detail_topics");assertEquals(segment,call("GET","/api/v1/segments/$segment").getJSONObject("segment").getLong("id"))
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("detail_topics"));direct("detail_topics");wait("topics_list");ui.onNodeWithTag("topics_list").performScrollToNode(hasTestTag("topics_open_$topic"));direct("topics_open_$topic");ui.onNodeWithTag("topics_list").performScrollToNode(hasTestTag("topics_plans"));direct("topics_plans");click("plans_open_$id")
        call("PUT","/api/v1/segments/$segment",JSONObject().put("revision",1).put("note","更新片段笔记，旧草案应失效"));click("plans_refresh");scroll("plans_stale");ui.onNodeWithTag("plans_draft").assertDoesNotExist();click("plans_delete");direct("plans_confirm");scroll("plans_empty")
        assertEquals(0,call("GET","/api/v1/learning-plans?topicId=$topic").getJSONArray("items").length());assertEquals(card,call("GET","/api/v1/reviews/cards/$card").getJSONObject("card").getLong("id"));assertEquals(topic,call("GET","/api/v1/topics/$topic").getLong("id"));assertEquals(0,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"));assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertNull(PlanStore(ui.activity.applicationContext,api.userId,api.baseUrl).read())
    }
    private fun capture(){
        if(android.os.Build.VERSION.SDK_INT<29)return
        val bitmap=ui.onNodeWithTag("plans_list").captureToImage().asAndroidBitmap();val resolver=ui.activity.contentResolver
        val values=ContentValues().apply{put(MediaStore.Images.Media.DISPLAY_NAME,"learning-plan-${System.currentTimeMillis()}.png");put(MediaStore.Images.Media.MIME_TYPE,"image/png");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPickerTests");put(MediaStore.Images.Media.IS_PENDING,1)}
        val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!;resolver.openOutputStream(uri)!!.use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))};values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);resolver.update(uri,values,null,null)
    }
}
