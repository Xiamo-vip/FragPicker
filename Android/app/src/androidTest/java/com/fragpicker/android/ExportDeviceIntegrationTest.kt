package com.fragpicker.android

import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.export.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.util.zip.ZipInputStream

/** Real packaged worker + MySQL + SDK DocumentsUI save/readback + platform share chooser. */
class ExportDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @After fun clean()=cleanupRealSession()
    private fun wait(tag:String){ui.waitUntil(60000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}}
    private fun scroll(tag:String){ui.waitUntil(60000){runCatching{ui.onNodeWithTag("exports_list").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    private fun direct(tag:String){ui.waitUntil(60000){runCatching{ui.onNodeWithTag(tag).assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun click(tag:String){scroll(tag);direct(tag)}
    private fun back(){InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("input keyevent 4").use{android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()}}
    private fun nativeSave(){
        val automation=InstrumentationRegistry.getInstrumentation().uiAutomation
        var tree=""
        fun find(n:AccessibilityNodeInfo?):AccessibilityNodeInfo?{
            if(n==null)return null
            tree+=("${n.packageName}|${n.viewIdResourceName}|${n.text}|${n.contentDescription}|${n.isEnabled}\n")
            if(n.packageName?.toString()?.contains("documentsui")==true && n.isEnabled && n.isClickable && (n.text?.toString()?.lowercase() in setOf("save","保存")))return n
            for(i in 0 until n.childCount){find(n.getChild(i))?.let{return it}}
            return null
        }
        var button:AccessibilityNodeInfo?=null
        // Pump the Compose test frame clock until the registry-launch effect runs; then act on the real native picker.
        try{ui.waitUntil(30000){tree="";button=find(automation.rootInActiveWindow);button!=null}}
        catch(e:Exception){throw AssertionError("System DocumentsUI save button not available: \n${tree.take(14000)}",e)}
        assertTrue(button!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    @Test fun previewsConfirmsSavesActualDocumentRecreatesSharesVerifiedZipAndRejectsChangedSource(){
        val args=InstrumentationRegistry.getArguments();assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true" && args.getString("class")==javaClass.name)
        ui.waitUntil(30000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture");ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!");ui.onNodeWithTag("login_submit").performScrollTo().performClick();wait("home_actions")
        val app=ui.activity.application as FragPickerApplication;val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id});val context=app.applicationContext
        val store=ExportStore(context,api.userId,api.baseUrl)
        fun call(m:String,p:String,b:JSONObject?=null)=runBlocking{api.request(m,p,b)}
        fun jobs()=call("GET","/api/v1/exports").getJSONArray("items")
        val video=call("POST","/api/v1/fragments/search",JSONObject().put("query","导数").put("limit",20)).getJSONArray("items").getJSONObject(0).getLong("fragmentId")
        val segment=call("POST","/api/v1/segments",JSONObject().put("fragmentId",video).put("startMs",0).put("endMs",1000).put("note","可携带中文知识笔记")).getLong("id")
        ui.onNodeWithTag("nav_SETTINGS").performClick();wait("settings_exports");ui.onNodeWithTag("settings_exports").performScrollTo().performClick();wait("exports_list")
        click("exports_format_JSON");click("exports_preview");scroll("exports_preview_counts");assertEquals(0,jobs().length());click("exports_create");assertEquals(0,jobs().length());direct("exports_confirm");scroll("exports_file_info");assertEquals(1,jobs().length());assertNull(store.saved());assertNull(store.delivery())
        click("exports_save");nativeSave();scroll("exports_saved")
        val saved=store.saved()!!;assertEquals("content",Uri.parse(saved.uri).scheme);assertNull(store.delivery());val bytes=context.contentResolver.openInputStream(Uri.parse(saved.uri))!!.use{it.readBytes()};assertEquals(saved.meta.size,bytes.size.toLong());assertEquals(saved.meta.sha,ExportFixtures.sha(bytes));assertTrue(JSONObject(String(bytes,Charsets.UTF_8)).toString().contains("可携带中文知识笔记"))
        ui.activityRule.scenario.recreate();wait("exports_list");scroll("exports_saved");assertEquals(saved,ExportStore(context,api.userId,api.baseUrl).saved());assertEquals(1,jobs().length());capture()
        back();scroll("exports_scope_LIBRARY");click("exports_format_OBSIDIAN_ZIP");click("exports_preview");click("exports_create");direct("exports_confirm");scroll("exports_file_info");assertEquals(2,jobs().length());val zipId=jobs().getJSONObject(0).getLong("id")
        click("exports_share")
        val deadline=System.currentTimeMillis()+30000
        while(System.currentTimeMillis()<deadline && context.getSharedPreferences(ExportStore.NAME,0).all.keys.none{it.startsWith("share:")})Thread.sleep(100)
        val raw=context.getSharedPreferences(ExportStore.NAME,0).all.entries.single{it.key.startsWith("share:")}.value as String;val entry=ExportShare.read(raw);assertEquals(zipId,entry.meta.id)
        val sharedUri=ExportStore.shareUri(context,entry);val content=context.contentResolver.openInputStream(sharedUri)!!.use{it.readBytes()};assertEquals(entry.meta.sha,ExportFixtures.sha(content));val names=mutableListOf<String>();ZipInputStream(content.inputStream()).use{zip->while(true){val e=zip.nextEntry?:break;names+=e.name;zip.readBytes()}};assertTrue(names.contains("manifest.json"));assertTrue(names.contains("index.md"));assertTrue(names.any{it.startsWith("segments/")});val intent=exportShareIntent(context,entry);assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags)
        // Observe the actual platform chooser; opening it is not recipient delivery.
        var chooser=false;val until=System.currentTimeMillis()+10000
        while(System.currentTimeMillis()<until){val pkg=InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow?.packageName?.toString().orEmpty();if(pkg.contains("intentresolver") || pkg.contains("systemui") || pkg=="android"){chooser=true;break};Thread.sleep(100)}
        assertTrue("Native share chooser must be visible",chooser);back();wait("exports_list");ui.waitUntil(30000){store.delivery()==null};scroll("exports_saved")
        call("PUT","/api/v1/segments/$segment",JSONObject().put("revision",1).put("note","已修改来源，旧文件必须重新生成"));click("exports_share");scroll("exports_transfer_error")
        val errorText=ui.onNodeWithTag("exports_transfer_error").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString()
        assertTrue("Stale share catalog must be cleared: $errorText; delivery=${store.delivery()?.mode}; state=${call("GET","/api/v1/exports/$zipId").getString("state")}",context.getSharedPreferences(ExportStore.NAME,0).all.keys.none{it.startsWith("share:")})
        assertTrue("Revoked cached URI must not reopen",runCatching{context.contentResolver.openInputStream(sharedUri)!!.use{it.readBytes()}}.isFailure);assertEquals(2,jobs().length());assertEquals(saved,store.saved())
        // A deliberate external copy remains after invalidation and logout; only app-private state is cleared.
        assertArrayEquals(bytes,context.contentResolver.openInputStream(Uri.parse(saved.uri))!!.use{it.readBytes()})
        assertEquals(0,call("GET","/api/v1/usage/records").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/actions/events").getJSONArray("items").length());assertEquals(0,call("GET","/api/v1/reviews/recap").getInt("todayReviewEvents"))
        runBlocking{app.authRepository.logout()};assertTrue(runCatching{store.saved()}.isFailure);val clean=ExportStore(context,api.userId,api.baseUrl);assertNull(clean.saved());assertNull(clean.delivery());assertNull(clean.pending());assertTrue(ExportStore.directory(context,"share").listFiles()!!.isEmpty())
    }
    private fun capture(){
        val bitmap=ui.onNodeWithTag("exports_list").captureToImage().asAndroidBitmap();val resolver=ui.activity.contentResolver
        val values=ContentValues().apply{put(MediaStore.Images.Media.DISPLAY_NAME,"exports-verified-document-${System.currentTimeMillis()}.png");put(MediaStore.Images.Media.MIME_TYPE,"image/png");put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPickerTests");put(MediaStore.Images.Media.IS_PENDING,1)}
        val uri=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)!!;resolver.openOutputStream(uri)!!.use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))};values.clear();values.put(MediaStore.Images.Media.IS_PENDING,0);resolver.update(uri,values,null,null)
    }
}
