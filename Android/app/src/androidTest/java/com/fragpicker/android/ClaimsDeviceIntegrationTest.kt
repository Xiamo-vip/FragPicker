package com.fragpicker.android

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

/** Real app/auth/HTTP/MySQL/local BGE; relation label is an explicit fixture, not live model quality. */
class ClaimsDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun cleanup()=cleanupRealSession()
    @Test fun readsPairedEvidenceConfirmsCorrectionRestoresHiddenAndNavigatesExactOtherVideo(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        fun waitFor(tag: String)=ui.waitUntil(45_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        fun click(tag: String){ui.onNodeWithTag("claims_list").performScrollToNode(hasTestTag(tag));ui.waitUntil(30_000){ui.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag(tag).performClick()}
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();waitFor("home_search")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        fun get(path: String)=runBlocking{api.request("GET",path)}
        val rows=get("/api/v1/claims/compare?limit=20").getJSONArray("items");assertEquals(1,rows.length());val original=rows.getJSONObject(0);val id=original.getLong("id");val other=original.getJSONObject("b")
        val path="/api/v1/claims/relations/$id"
        val foreign=runBlocking(Dispatchers.IO){
            fun raw(method: String,suffix: String,body: JSONObject?=null,bearer: String?=null):JSONObject{
                val c=java.net.URI(BuildConfig.API_BASE_URL+suffix).toURL().openConnection() as java.net.HttpURLConnection
                try{c.requestMethod=method;c.connectTimeout=10000;c.readTimeout=10000;bearer?.let{c.setRequestProperty("Authorization","Bearer $it")}
                    body?.let{c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.outputStream.use{o->o.write(it.toString().toByteArray())}}
                    assertEquals(200,c.responseCode);return JSONObject(c.inputStream.bufferedReader().use{it.readText()})
                }finally{c.disconnect()}
            }
            val token=raw("POST","/api/v1/auth/login",JSONObject().put("username","android_foreign").put("password","Android-fixture-123!")).getString("accessToken")
            raw("GET","/api/v1/claims/compare?limit=20",bearer=token).getJSONArray("items").getJSONObject(0).getLong("id")
        }
        try{get("/api/v1/claims/relations/$foreign");fail("Foreign relation leaked")}catch(e:AuthApiFailure){assertEquals(404,e.status)}
        ui.onNodeWithTag("home_search").performClick();ui.onNodeWithTag("search_query").performTextInput("导数");ui.onNodeWithTag("search_submit").performClick()
        val title=original.getJSONObject("a").getString("title");ui.waitUntil(45_000){ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithText(title).performScrollTo().performClick()
        waitFor("claims_entry");ui.onNodeWithTag("claims_entry").performScrollTo().performClick();waitFor("claims_list");click("claims_open_$id");waitFor("claims_kind")
        ui.onNodeWithTag("claims_list").performScrollToNode(hasTestTag("claims_conditions_0"));ui.onNodeWithTag("claims_conditions_0").assertTextEquals("条件：原文未明确，不能假定相同");ui.onNodeWithTag("claims_list").performScrollToNode(hasTestTag("claims_conditions_1"));ui.onNodeWithTag("claims_conditions_1").assertTextEquals("条件：原文未明确，不能假定相同")
        click("claims_edit");ui.onNodeWithTag("claims_edit_INSUFFICIENT").performClick();ui.onNodeWithTag("claims_edit_explanation").performTextReplacement("条件尚未明确，先补充资料再判断。")
        ui.onNodeWithTag("claims_edit_reviewed").performScrollTo().performClick();ui.onNodeWithTag("claims_edit_hidden").performScrollTo().performClick();ui.onNodeWithTag("claims_review").performScrollTo().performClick()
        assertEquals(1L,get(path).getLong("revision"));ui.onNodeWithTag("claims_cancel").performClick();assertEquals(1L,get(path).getLong("revision"))
        ui.onNodeWithTag("claims_review").performScrollTo().performClick();ui.onNodeWithTag("claims_accept").performClick()
        ui.waitUntil(30_000){get(path).getLong("revision")==2L};val hidden=get(path);assertTrue(hidden.getBoolean("hidden"));assertTrue(hidden.getBoolean("reviewedByUser"));assertEquals("INSUFFICIENT",hidden.getString("kind"))
        ui.activityRule.scenario.recreate();waitFor("claims_kind");ui.onNodeWithTag("claims_kind").assertTextEquals("证据不足")
        if(android.os.Build.VERSION.SDK_INT>=29){
            ui.onNodeWithTag("claims_list").performScrollToIndex(0);val values=android.content.ContentValues().apply{put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,"claims-51ac1b0.png");put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/png");put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPicker-QA")}
            val resolver=ui.activity.contentResolver;val uri=resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!;resolver.openOutputStream(uri).use{ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it!!)}
        }
        ui.onNodeWithTag("claims_close").performClick();waitFor("claims_empty");click("claims_hidden");click("claims_open_$id");click("claims_edit");ui.onNodeWithTag("claims_edit_hidden").performScrollTo().performClick()
        ui.onNodeWithTag("claims_review").performScrollTo().performClick();ui.onNodeWithTag("claims_accept").performClick();ui.waitUntil(30_000){get(path).getLong("revision")==3L};assertFalse(get(path).getBoolean("hidden"))
        assertEquals(0,get("/api/v1/usage/records").getJSONArray("items").length())
        click("claims_play_1");ui.waitUntil(30_000){ui.onAllNodes(hasText(other.getString("title")) and hasAnyAncestor(hasTestTag("detail_page"))).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("命中片段 · 00:00").assertExists()
        // Media is an isolated metadata fixture. This verifies timed routing, not real private OSS playback.
    }
}
