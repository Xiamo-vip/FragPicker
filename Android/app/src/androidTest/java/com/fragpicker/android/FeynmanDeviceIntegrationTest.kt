package com.fragpicker.android

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.review.FeynmanStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

/** Actual app -> authenticated HTTP/MySQL -> scheduled worker -> SDK/local model fixture, not cloud quality. */
class FeynmanDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    @Test fun confirmsOwnTextAndFeeReadsGroundedFeedbackRecreatesWithoutDuplicateCallAndNavigatesSource(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        fun wait(tag:String)=ui.waitUntil(60_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        fun scroll(tag:String){ui.onNodeWithTag("feynman_list").performScrollToNode(hasTestTag(tag))}
        fun click(tag:String){scroll(tag);ui.onNodeWithTag(tag).performClick()}
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_search")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun get(path:String)=runBlocking{api.requestExact("GET",path)}
        fun post(path:String,body:JSONObject)=runBlocking{api.request("POST",path,body)}
        val hit=post("/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0)
        val segment=post("/api/v1/segments",JSONObject().put("fragmentId",hit.getLong("fragmentId")).put("startMs",0).put("endMs",1000).put("note","费曼复述闭环来源"));val id=segment.getLong("id")
        ui.onNodeWithTag("home_search").performClick();ui.onNodeWithTag("search_query").performTextInput("导数");ui.onNodeWithTag("search_submit").performClick()
        ui.waitUntil(45_000){ui.onAllNodesWithText(hit.getString("title")).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithText(hit.getString("title")).performScrollTo().performClick();wait("detail_tab_3");ui.onNodeWithTag("detail_tab_3").performScrollTo().performClick();wait("feynman_segment_$id");ui.onNodeWithTag("feynman_segment_$id").performScrollTo().performClick();wait("feynman_input")
        scroll("feynman_input");ui.onNodeWithTag("feynman_input").performTextInput(FeynmanFixtures.learner);click("feynman_preview");scroll("feynman_quote");ui.onNodeWithTag("feynman_quote").assertTextContains("device-feynman-fixture",substring=true)
        assertEquals(0,get("/api/v1/reviews/feynman/jobs").getJSONArray("items").length());assertEquals(0,get("/api/v1/usage/records").getJSONArray("items").length());scroll("feynman_submit");ui.onNodeWithTag("feynman_submit").assertIsNotEnabled()
        click("feynman_consent");click("feynman_submit");ui.waitUntil(60_000){val jobs=get("/api/v1/reviews/feynman/jobs").getJSONArray("items");jobs.length()==1 && jobs.getJSONObject(0).getString("state")=="SUCCEEDED"}
        scroll("feynman_detail_state");ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("feynman_detail_state") and hasText("反馈待核对",substring=true)).fetchSemanticsNodes().isNotEmpty()};scroll("feynman_feedback_covered_0");ui.onNodeWithTag("feynman_feedback_covered_0").assertTextEquals("复述与摘录相关，请回看核对适用条件。")
        val bitmap=ui.onNodeWithTag("feynman_list").captureToImage().asAndroidBitmap()
        if(android.os.Build.VERSION.SDK_INT>=29){
            // Public test media survives Gradle's automatic test-app uninstall; only synthetic fixture text.
            val resolver=ui.activity.contentResolver;val values=android.content.ContentValues().apply{
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,"feynman-feedback-${System.currentTimeMillis()}.png")
                put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/png");put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPickerTests");put(android.provider.MediaStore.Images.Media.IS_PENDING,1)
            }
            val uri=resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!
            resolver.openOutputStream(uri)!!.use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))};values.clear();values.put(android.provider.MediaStore.Images.Media.IS_PENDING,0);resolver.update(uri,values,null,null)
        }
        val job=get("/api/v1/reviews/feynman/jobs").getJSONArray("items").getJSONObject(0);val detail=get("/api/v1/reviews/feynman/jobs/${job.getLong("id")}");assertEquals(FeynmanFixtures.learner,detail.getString("learnerText"));assertEquals("CURRENT",detail.getString("evidenceStatus"));assertFalse(detail.getJSONObject("feedback").getBoolean("scheduleChanged"));assertEquals(id,job.getLong("segmentId"))
        assertNull(FeynmanStore(ui.activity.applicationContext,api.userId,api.baseUrl).read());assertEquals(0,get("/api/v1/reviews/cards").getJSONArray("items").length());assertEquals(0,get("/api/v1/reviews/recap").getInt("todayReviewEvents"))
        val usage=get("/api/v1/usage/records").getJSONArray("items");assertEquals(1,usage.length());assertEquals("FEYNMAN_FEEDBACK",usage.getJSONObject(0).getString("purpose"));assertEquals("REPORTED",usage.getJSONObject(0).getString("state"));assertEquals("0.00014001",usage.getJSONObject(0).getString("estimatedCost"))
        ui.activityRule.scenario.recreate();wait("feynman_list");scroll("feynman_original");ui.onNodeWithTag("feynman_original").assertTextEquals(FeynmanFixtures.learner);scroll("feynman_feedback_covered_0");assertEquals(1,get("/api/v1/reviews/feynman/jobs").getJSONArray("items").length());assertEquals(1,get("/api/v1/usage/records").getJSONArray("items").length())
        click("feynman_play_covered_0");wait("detail_tab_3");ui.onNodeWithTag("detail_tab_3").assertExists()
        // Navigation is exercised. Fixture media metadata does not certify actual OSS video playback.
    }
}
