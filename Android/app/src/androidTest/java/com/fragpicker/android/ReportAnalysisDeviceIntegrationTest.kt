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
import com.fragpicker.android.feature.report.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.time.LocalDate
import java.util.UUID

/** Real authenticated API/MySQL/SDK/SSE. Local deterministic model fixture, not a cloud quality test. */
class ReportAnalysisDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun clean()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(60_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun direct(tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun scroll(list:String,tag:String){ui.waitUntil(60_000){runCatching{ui.onNodeWithTag(list).performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun click(list:String,tag:String){scroll(list,tag);direct(tag)}
    @Test fun confirmedAnalysisUsesOnePaidRoundAndRecreationOnlyReadsThenStaleHides(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        wait("login_username");ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_actions")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.request(m,p,b)}
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","报告解读来源"))
        val date=LocalDate.now(REPORT_ZONE);val lookup=call("GET","/api/v1/reports/lookup?period=WEEK&date=$date")
        val built=call("POST","/api/v1/reports",JSONObject().put("requestKey",UUID.randomUUID()).put("period","WEEK").put("date",date).put("expectedRevision",lookup.getLong("expectedRevision")).put("confirmed",true))
        val id=built.getJSONObject("report").getLong("id");ui.waitUntil(60_000){call("GET","/api/v1/reports/$id").getString("evidenceStatus")=="CURRENT"}
        ui.onNodeWithTag("nav_SETTINGS").performClick();wait("settings_reports");ui.onNodeWithTag("settings_reports").performScrollTo().performClick();wait("reports_list");click("reports_list","reports_open_$id");click("reports_list","reports_analysis")
        scroll("analysis_list","analysis_price");ui.onNodeWithTag("analysis_price").assertTextContains("1.00000001",substring=true);assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length())
        click("analysis_list","analysis_consent");click("analysis_list","analysis_start");assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());direct("analysis_confirm");scroll("analysis_list","analysis_answer");capture()
        val rows=call("GET","/api/v1/usage/records").getJSONArray("items");assertEquals(1,rows.length());assertEquals("CHAT",rows.getJSONObject(0).getString("purpose"));assertEquals("REPORTED",rows.getJSONObject(0).getString("state"))
        ui.activityRule.scenario.recreate();wait("analysis_list");scroll("analysis_list","analysis_answer");assertEquals(1,call("GET","/api/v1/usage/records").getJSONArray("items").length())
        call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",1000).put("endMs",2000).put("note","迟到依据"));click("analysis_list","analysis_refresh");scroll("analysis_list","analysis_stale");ui.onNodeWithTag("analysis_answer").assertDoesNotExist();scroll("analysis_list","analysis_start");ui.onNodeWithTag("analysis_start").assertIsNotEnabled()
        assertEquals(1,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"));assertNull(ReportAnalysisStore(ui.activity.applicationContext,api.userId,api.baseUrl).pending())
        runBlocking{app.authRepository.logout()};assertTrue(app.getSharedPreferences(ReportAnalysisStore.NAME,0).all.isEmpty())
    }
    private fun capture(){if(android.os.Build.VERSION.SDK_INT<29)return;val bitmap=ui.onNodeWithTag("analysis_list").captureToImage().asAndroidBitmap();val resolver=ui.activity.contentResolver;val values=ContentValues().apply{put(MediaStore.Images.Media.DISPLAY_NAME,"report-analysis-${System.currentTimeMillis()}.png");put(MediaStore.Images.Media.MIME_TYPE,"image/png");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPickerTests");put(MediaStore.Images.Media.IS_PENDING,1)};val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!;resolver.openOutputStream(uri)!!.use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))};values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);resolver.update(uri,values,null,null)}
}
