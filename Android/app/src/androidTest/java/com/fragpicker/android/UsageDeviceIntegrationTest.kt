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

/** Actual Android/settings/auth/HTTP/MySQL. Provider disabled; test budgets never start a paid service. */
class UsageDeviceIntegrationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @org.junit.After fun cleanup() = cleanupRealSession()
    @Test fun readsConfirmsRestoresExactBudgetAndDisablesItWithoutModelCalls() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realBackend") == "true" && args.getString("class") == javaClass.name)
        fun waitFor(tag: String) = ui.waitUntil(30_000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        fun scroll(tag: String) = ui.onNodeWithTag("usage_list").performScrollToNode(hasTestTag(tag))
        fun click(tag: String) { scroll(tag); ui.waitUntil(30_000) { ui.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }; ui.onNodeWithTag(tag).performClick() }
        ui.waitUntil(30_000) { ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("login_username").performTextInput("android_fixture")
        ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!")
        ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        waitFor("nav_SETTINGS"); ui.onNodeWithTag("nav_SETTINGS").performClick()
        ui.onNodeWithTag("settings_usage").performScrollTo().performClick(); waitFor("usage_coverage"); scroll("usage_policy")
        val app = ui.activity.application as FragPickerApplication
        val api = JsonApi(app.authRepository,runBlocking { app.authRepository.restore()!!.id })
        fun budget() = runBlocking { api.requestExact("GET","/api/v1/usage/budget") }
        val original = budget()
        assertFalse(original.getJSONObject("policy").getBoolean("enabled"))
        assertFalse(original.getJSONObject("currentQuote").getBoolean("providerEnabled"))
        assertEquals("1.00000001",original.getJSONObject("currentQuote").getString("inputPerMillion"))
        assertEquals(0,original.getJSONObject("today").getInt("admitted"))
        scroll("usage_calls"); ui.onNodeWithTag("usage_calls").performTextReplacement("2")
        scroll("usage_cost"); ui.onNodeWithTag("usage_cost").performTextReplacement("0.50000001")
        click("usage_enabled"); click("usage_review")
        assertFalse(budget().getJSONObject("policy").getBoolean("enabled"))
        ui.onNodeWithTag("usage_cancel").performClick(); assertEquals(0L,budget().getJSONObject("policy").getLong("revision"))
        click("usage_review"); ui.onNodeWithTag("usage_accept").performClick()
        ui.waitUntil(30_000) { runCatching { budget().getJSONObject("policy").getBoolean("enabled") }.getOrDefault(false) }
        assertEquals("0.50000001",budget().getJSONObject("policy").getString("dailyCostLimit"))
        ui.activityRule.scenario.recreate(); waitFor("usage_coverage"); scroll("usage_policy")
        scroll("usage_policy"); ui.onNodeWithTag("usage_policy").assertTextEquals("已开启 · 每日 2 次")
        ui.onNodeWithTag("usage_list").performScrollToIndex(0)
        if(android.os.Build.VERSION.SDK_INT >= 29) {
            val resolver = ui.activity.contentResolver
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,"usage-budget-7b5506a.png")
                put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/png")
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,"Pictures/FragPicker-QA")
            }
            val uri = resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values) ?: error("QA image insert failed")
            val image = ui.onRoot().captureToImage().asAndroidBitmap()
            resolver.openOutputStream(uri).use { assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it!!)) }
        }
        scroll("usage_cost"); ui.onNodeWithTag("usage_cost").performTextReplacement("999999999.12345678")
        click("usage_review"); ui.onNodeWithTag("usage_accept").performClick()
        ui.waitUntil(30_000) { runCatching { budget().getJSONObject("policy").getString("dailyCostLimit") == "999999999.12345678" }.getOrDefault(false) }
        click("usage_enabled"); click("usage_review"); ui.onNodeWithTag("usage_accept").performClick()
        ui.waitUntil(30_000) { !budget().getJSONObject("policy").getBoolean("enabled") }
        val result = budget(); assertEquals(3L,result.getJSONObject("policy").getLong("revision"))
        assertFalse(result.getJSONObject("currentQuote").getBoolean("providerEnabled"))
        assertEquals(0,result.getJSONObject("today").getInt("admitted"))
        assertEquals(0,runBlocking { api.requestExact("GET","/api/v1/usage/records") }.getJSONArray("items").length())
        ui.onNodeWithTag("usage_close").performClick(); waitFor("settings_usage")
    }
}
