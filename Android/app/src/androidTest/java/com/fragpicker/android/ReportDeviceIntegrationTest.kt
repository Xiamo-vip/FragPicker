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
import com.fragpicker.android.feature.report.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.time.LocalDate

/** Actual app, authenticated production API, real MySQL and report worker. No cloud/model calls. */
class ReportDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun clean()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(60_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun direct(tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun scroll(tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag("reports_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun fillDate(raw:String){scroll("reports_date");ui.onNodeWithTag("reports_date").performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString(raw))}}
    @Test fun realReportCreationRecreationStaleRebuildAndSourceDeletion(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_actions")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id});val client=ReportClient{m,p,b->api.request(m,p,b)}
        fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.request(m,p,b)}
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","成长报告真实片段记录")).getLong("id")
        val date=LocalDate.now(REPORT_ZONE);val lookupPath="/api/v1/reports/lookup?period=WEEK&date=$date"
        assertTrue(call("GET",lookupPath).isNull("report"));assertTrue(runBlocking{client.capabilities()}.enabled)
        ui.onNodeWithTag("nav_SETTINGS").performClick();wait("settings_reports");ui.onNodeWithTag("settings_reports").performScrollTo().performClick();wait("reports_list")
        fillDate(date.toString());click("reports_lookup");scroll("reports_window");click("reports_build");assertTrue(call("GET",lookupPath).isNull("report"));direct("reports_confirm")
        scroll("reports_collections");val first=call("GET",lookupPath).getJSONObject("report");val id=first.getLong("id");val revision=first.getLong("revision");val facts=call("GET","/api/v1/reports/$id").getJSONObject("facts");assertEquals(1,facts.getJSONObject("counts").getInt("savedSegments"));assertEquals("CURRENT",call("GET","/api/v1/reports/$id").getString("evidenceStatus"))
        ui.activityRule.scenario.recreate();wait("reports_list");scroll("reports_collections");ui.onNodeWithTag("reports_collections").assertTextContains("片段 1",substring=true);assertEquals(id,call("GET",lookupPath).getJSONObject("report").getLong("id"))
        // New retained evidence makes the completed snapshot stale; the production read must hide it.
        call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",1000).put("endMs",2000).put("note","迟到保存的第二个片段"))
        assertEquals("STALE",call("GET","/api/v1/reports/$id").getString("evidenceStatus"));click("reports_refresh");scroll("reports_basis");ui.onNodeWithTag("reports_collections").assertDoesNotExist();click("reports_rebuild");direct("reports_confirm");scroll("reports_collections");ui.onNodeWithTag("reports_collections").assertTextContains("片段 2",substring=true);assertTrue(call("GET",lookupPath).getJSONObject("report").getLong("revision")>revision)
        // Actual touch scroll to the final explanatory section, then capture the real device rendering.
        ui.onNodeWithTag("reports_list").performTouchInput{swipeUp(durationMillis=400)};scroll("reports_unavailable");ui.onNodeWithTag("reports_unavailable").assertIsDisplayed();capture()
        call("DELETE","/api/v1/segments/$segment");click("reports_refresh");scroll("reports_basis");ui.onNodeWithTag("reports_collections").assertDoesNotExist();assertTrue(call("GET","/api/v1/reports/$id").isNull("facts"))
        assertNull(ReportStore(ui.activity.applicationContext,api.userId,api.baseUrl).read());assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"))
    }
    private fun capture(){
        if(android.os.Build.VERSION.SDK_INT<29)return
        val bitmap=ui.onNodeWithTag("reports_list").captureToImage().asAndroidBitmap();val resolver=ui.activity.contentResolver
        val values=ContentValues().apply{put(MediaStore.Images.Media.DISPLAY_NAME,"growth-report-${System.currentTimeMillis()}.png");put(MediaStore.Images.Media.MIME_TYPE,"image/png");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPickerTests");put(MediaStore.Images.Media.IS_PENDING,1)}
        val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!;resolver.openOutputStream(uri)!!.use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))};values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);resolver.update(uri,values,null,null)
    }
}
