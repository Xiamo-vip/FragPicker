package com.fragpicker.android

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Actual app, HTTP, MySQL and local-BGE indexed teaching source; no live cloud media claim. */
class BatchDeviceIntegrationTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @org.junit.After fun cleanup()=cleanupRealSession()
    @Test fun previewsConfirmsRestoresControlsAndOpensOriginal() {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend")=="true" && args.getString("knowledgeFixture")=="true")
        assumeTrue(args.getString("class")==javaClass.name)
        fun waitFor(tag: String)=ui.waitUntil(30_000){ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()}
        fun scroll(tag: String)=ui.onNodeWithTag("batch_list").performScrollToNode(hasTestTag(tag))
        fun click(tag: String){scroll(tag);ui.waitUntil(15_000){ui.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag(tag).performClick()}
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_username").performTextInput("android_fixture")
        ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!")
        ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        waitFor("nav_SETTINGS");ui.onNodeWithTag("nav_SETTINGS").performClick()
        ui.onNodeWithTag("settings_upgrade").performScrollTo().performClick()
        waitFor("backfill_batches");ui.onNodeWithTag("backfill_list").performScrollToNode(hasTestTag("backfill_batches"))
        ui.onNodeWithTag("backfill_batches").performClick();waitFor("batch_from")
        val app=ui.activity.application as FragPickerApplication
        val api=JsonApi(app.authRepository,runBlocking{app.authRepository.restore()!!.id})
        val today=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()
        scroll("batch_from");ui.onNodeWithTag("batch_from").performTextReplacement(today)
        scroll("batch_to");ui.onNodeWithTag("batch_to").performTextReplacement(today)
        click("batch_preview");waitFor("batch_state")
        ui.onNodeWithTag("batch_state").assertTextEquals("仅预览，尚未开始")
        val preview=runBlocking{api.request("GET","/api/v1/backfills/index-batches").getJSONArray("items").getJSONObject(0)}
        val id=preview.getLong("id")
        assertEquals(1,preview.getJSONObject("counts").getInt("total"));assertEquals(1,preview.getJSONObject("counts").getInt("queued"))
        assertEquals(0,preview.getInt("estimatedAdditionalCloudCost"));assertTrue(preview.isNull("estimatedDurationSeconds"))
        assertEquals(0,runBlocking{api.request("GET","/api/v1/backfills/index").getJSONArray("items").length()})
        val video=runBlocking{api.request("GET","/api/v1/backfills/index-batches/$id/items").getJSONArray("items").getJSONObject(0).getLong("fragmentId")}
        click("batch_confirm")
        assertEquals("DRAFT",runBlocking{api.request("GET","/api/v1/backfills/index-batches/$id").getString("state")})
        ui.onNodeWithTag("batch_accept").performClick()
        ui.waitUntil(15_000){ui.onAllNodes(hasTestTag("batch_state") and hasText("等待处理")).fetchSemanticsNodes().isNotEmpty()}
        ui.activityRule.scenario.recreate();waitFor("batch_state")
        ui.onNodeWithTag("batch_state").assertTextEquals("等待处理")
        for((action,state,label) in listOf(Triple("pause","PAUSED","已暂停"),Triple("resume","PENDING","等待处理"),Triple("cancel","CANCELLED","已取消"))) {
            click("batch_$action");ui.onNodeWithTag("batch_accept").performClick()
            ui.waitUntil(15_000){ui.onAllNodes(hasTestTag("batch_state") and hasText(label)).fetchSemanticsNodes().isNotEmpty()}
            assertEquals(state,runBlocking{api.request("GET","/api/v1/backfills/index-batches/$id").getString("state")})
        }
        assertEquals("READY",runBlocking{api.request("GET","/api/v1/fragments/$video").getString("status")})
        ui.onNodeWithTag("batch_list").performScrollToIndex(0)
        if(android.os.Build.VERSION.SDK_INT>=29) {
            // Connected tests uninstall their APKs, so retain QA evidence in MediaStore, not app-private files.
            val resolver=ui.activity.contentResolver
            val values=android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,"batch-center-88b0a88.png")
                put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/png")
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPicker-QA")
            }
            val uri=resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values) ?: error("QA image insert failed")
            val bitmap=ui.onRoot().captureToImage().asAndroidBitmap()
            resolver.openOutputStream(uri).use{assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it!!))}
        }
        click("batch_source_1");waitFor("detail_page")
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("detail_upgrade"))
        ui.onNodeWithTag("detail_upgrade").assertExists()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        waitFor("batch_state");ui.onNodeWithTag("batch_state").assertTextEquals("已取消")
    }
}
