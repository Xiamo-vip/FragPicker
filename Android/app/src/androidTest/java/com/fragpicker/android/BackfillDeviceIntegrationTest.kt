package com.fragpicker.android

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

/** Real HTTP/MySQL with local BGE source fixture; not a cloud-media or OCR-quality test. */
class BackfillDeviceIntegrationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @org.junit.After fun cleanup() = cleanupRealSession()
    @Test fun createsControlsRestoresAndReadsTaskFromSettings() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend") == "true" && args.getString("knowledgeFixture") == "true")
        assumeTrue(args.getString("class") == javaClass.name)
        fun waitFor(tag: String) = ui.waitUntil(30_000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        fun scroll(tag: String) = ui.onNodeWithTag("backfill_list").performScrollToNode(hasTestTag(tag))
        waitFor("login_username")
        ui.onNodeWithTag("login_username").performTextInput("android_fixture")
        ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!")
        ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        waitFor("nav_HOME")
        val app = ui.activity.application as FragPickerApplication
        val api = JsonApi(app.authRepository, runBlocking { app.authRepository.restore()!!.id })
        val today = LocalDate.now(ZoneId.of("Asia/Shanghai"))
        val video = runBlocking { api.request("GET", "/api/v1/fragments?date=$today")
            .getJSONArray("items").getJSONObject(0).getLong("fragmentId") }
        ui.onNodeWithTag("home_list").performScrollToNode(hasTestTag("home_fragment_$video"))
        ui.onNodeWithTag("home_fragment_$video").performClick()
        waitFor("detail_page")
        ui.onNodeWithTag("detail_page").performScrollToNode(hasTestTag("detail_upgrade"))
        ui.onNodeWithTag("detail_upgrade").performClick()
        waitFor("backfill_create")
        ui.onNodeWithTag("backfill_create").performClick()
        assertEquals(0, runBlocking { api.request("GET", "/api/v1/backfills/index").getJSONArray("items").length() })
        ui.onNodeWithTag("backfill_confirm").performClick()
        waitFor("backfill_notice")
        val task = runBlocking { api.request("GET", "/api/v1/backfills/index").getJSONArray("items").getJSONObject(0) }
        val id = task.getLong("id")
        assertEquals(video, task.getLong("fragmentId")); assertEquals("PENDING", task.getString("state"))
        for ((action, state) in listOf("pause" to "PAUSED", "resume" to "PENDING", "cancel" to "CANCELLED")) {
            scroll("backfill_${action}_$id"); ui.onNodeWithTag("backfill_${action}_$id").performClick()
            ui.onNodeWithTag("backfill_confirm").performClick()
            ui.waitUntil(15_000) { runBlocking { api.request("GET", "/api/v1/backfills/index/$id").getString("state") == state } }
            ui.waitForIdle()
        }
        // Rebuilding must not hide the old readable detail/search source.
        assertEquals("READY", runBlocking { api.request("GET", "/api/v1/fragments/$video").getString("status") })
        ui.activityRule.scenario.recreate()
        waitFor("backfill_list")
        scroll("backfill_task_$id")
        ui.onNodeWithText("手动升级 · 已取消，旧知识保留").assertExists()
        ui.onNodeWithTag("backfill_close").performClick()
        waitFor("detail_page")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        waitFor("nav_SETTINGS")
        ui.onNodeWithTag("nav_SETTINGS").performClick()
        ui.onNodeWithTag("settings_upgrade").performScrollTo().performClick()
        waitFor("backfill_list")
        scroll("backfill_open_$id"); ui.onNodeWithTag("backfill_open_$id").performClick()
        waitFor("detail_page")
        ui.onNodeWithTag("detail_upgrade").assertExists()
    }
}
