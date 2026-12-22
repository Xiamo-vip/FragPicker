package com.fragpicker.android

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.claims.ComparisonPendingStore
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

/** Actual app -> Java/auth/MySQL/local BGE -> actual SDK loopback model. Labels are fixtures, not quality evidence. */
class ComparisonJobsDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    @Test fun selectsPreviewsConfirmsExactlyOneMeteredJobRestoresAndOpensActualRelation(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        fun waitFor(tag: String)=ui.waitUntil(45_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        fun click(tag: String){ui.onNodeWithTag("compare_list").performScrollToNode(hasTestTag(tag));ui.waitUntil(30_000){ui.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag(tag).performClick()}
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ComparisonPendingStore.clearAll(ui.activity.applicationContext)
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();waitFor("home_search")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun get(path:String)=runBlocking{api.requestExact("GET",path)}
        val original=get("/api/v1/claims/compare?limit=20").getJSONArray("items").getJSONObject(0)
        val a=original.getJSONObject("a");val b=original.getJSONObject("b");val first=a.getLong("fragmentId");val second=b.getLong("fragmentId")
        assertEquals(0,get("/api/v1/usage/records").getJSONArray("items").length())
        ui.onNodeWithTag("home_search").performClick();ui.onNodeWithTag("search_query").performTextInput("导数");ui.onNodeWithTag("search_submit").performClick()
        ui.waitUntil(45_000){ui.onAllNodesWithText(a.getString("title")).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithText(a.getString("title")).performScrollTo().performClick()
        waitFor("claims_entry");ui.onNodeWithTag("claims_entry").performScrollTo().performClick();ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("claims_create") and isEnabled()).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("claims_create").performScrollTo().performClick();waitFor("compare_list")
        click("compare_query");ui.onNodeWithTag("compare_query").performTextInput("导数");click("compare_search");waitFor("compare_search_ready");click("compare_pick_$second");click("compare_preview");ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("compare_preview") and hasText("证据已预览，可刷新")).fetchSemanticsNodes().isNotEmpty()}
        assertEquals(0,get("/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,get("/api/v1/claims/compare/jobs").getJSONArray("items").length())
        click("compare_review");ui.onNodeWithTag("compare_dismiss").performClick();assertEquals(0,get("/api/v1/claims/compare/jobs").getJSONArray("items").length())
        click("compare_review");ui.onNodeWithTag("compare_accept").performClick();waitFor("compare_summary")
        var job=0L;ui.waitUntil(45_000){val rows=get("/api/v1/claims/compare/jobs").getJSONArray("items");if(rows.length()!=1)false else {job=rows.getJSONObject(0).getLong("id");rows.getJSONObject(0).getString("state")=="SUCCEEDED"}}
        val detail=get("/api/v1/claims/compare/jobs/$job");val task=detail.getJSONObject("task");val usage=get("/api/v1/usage/records").getJSONArray("items")
        assertEquals(1,usage.length());assertEquals("CLAIM_COMPARE",usage.getJSONObject(0).getString("purpose"));assertEquals(100L,usage.getJSONObject(0).getLong("inputTokens"));assertEquals("0.00012001",usage.getJSONObject(0).getString("estimatedCost"))
        assertEquals("SELECTED_CLAIMS_V1",task.getString("algorithmVersion"));assertEquals(setOf(first,second),(0 until task.getJSONArray("fragmentIds").length()).map{task.getJSONArray("fragmentIds").getLong(it)}.toSet())
        assertTrue(detail.getJSONObject("report").getBoolean("notExhaustive"));val ref=detail.getJSONObject("report").getJSONArray("relations").getJSONObject(0).getLong("id")
        ui.activityRule.scenario.recreate();waitFor("compare_summary");ui.onNodeWithTag("compare_summary").assertTextContains("比较已完成",substring=true)
        assertEquals(1,get("/api/v1/usage/records").getJSONArray("items").length())
        if(android.os.Build.VERSION.SDK_INT>=29){
            val values=android.content.ContentValues().apply{put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,"comparison-af017ad.png");put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/png");put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPicker-QA")}
            val resolver=ui.activity.contentResolver;val uri=resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!;resolver.openOutputStream(uri).use{ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it!!)}
        }
        click("compare_relation_$ref");waitFor("claims_kind");ui.onNodeWithTag("claims_kind").assertTextEquals("互补")
        val pending=ComparisonPendingStore(ui.activity.applicationContext,api.userId,api.baseUrl);assertNull(pending.read());assertEquals(job,pending.selected())
        runBlocking { app.authRepository.logout() };assertNull(pending.read());assertNull(pending.selected())
        // Metadata fixture: relation navigation is real; actual private OSS playback is not asserted here.
    }
}
