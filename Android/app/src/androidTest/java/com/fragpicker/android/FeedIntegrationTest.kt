package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.*
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class FeedIntegrationTest {
    @org.junit.After fun cleanup() = cleanupRealSession()
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    @Test fun submitsToRealBackendAndRestoresLastTaskAfterRecreation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")
        val username = "feed_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val password = "Integration_" + UUID.randomUUID().toString().take(12)
        runBlocking { AuthApi().register(username, password) }
        compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("login_username").performTextInput(username)
        compose.onNodeWithTag("login_password").performTextInput(password)
        compose.onNodeWithTag("login_submit").performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("nav_FEED").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("nav_FEED").performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("feed_submit").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("feed_submit").performScrollTo().performClick()
        compose.onNodeWithTag("feed_error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("feed_intent").performScrollTo().performClick()
        compose.onNodeWithTag("intent_CUSTOM").performScrollTo().performClick()
        compose.onNodeWithTag("intent_save").assertIsNotEnabled()
        compose.onNodeWithTag("intent_custom").performScrollTo().performTextInput("  Week 1  ")
        compose.onNodeWithTag("intent_save").performClick()
        compose.onNodeWithTag("feed_intent").assertTextContains("Week 1", substring = true)
        compose.onNodeWithTag("feed_share").performScrollTo().performTextInput("https://www.bilibili.com/video/BV1GJ411x7h7")
        compose.onNodeWithTag("feed_submit").performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("feed_result").fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(15_000) { runCatching { compose.onNodeWithTag("feed_result").assertIsDisplayed() }.isSuccess }
        val feedback = compose.onNodeWithTag("feed_result").fetchSemanticsNode().boundsInRoot
        val form = compose.onNodeWithTag("feed_share").fetchSemanticsNode().boundsInRoot
        assertTrue("Feedback appears above the form after submitting", feedback.top < form.top)
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("feed_result").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("feed_result").assertIsDisplayed()
        val application = compose.activity.application as FragPickerApplication
        val userId = runBlocking { application.authRepository.restore()!!.id }
        val api = JsonApi(application.authRepository, userId)
        val savedId = application.getSharedPreferences("feed_last", android.content.Context.MODE_PRIVATE)
            .getLong("${api.baseUrl}:$userId", 0)
        assertTrue(savedId > 0)
        val intent = runBlocking { api.request("GET", "/api/v1/collection-intents/$savedId") }
        assertEquals("CUSTOM", intent.getString("kind"))
        assertEquals("Week 1", intent.getString("customLabel"))
        assertEquals(1, intent.getInt("revision"))
        val date = runBlocking { api.request("GET", "/api/v1/fragments/$savedId").getString("businessDate") }
        val page = runBlocking { api.request("GET", "/api/v1/fragments?date=$date&limit=20") }
        assertEquals(1, page.getJSONArray("items").length())
        fun submitAgain() {
            compose.onNodeWithTag("feed_submit").performScrollTo().performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithTag("duplicate_dialog").fetchSemanticsNodes().isNotEmpty() }
        }
        submitAgain()
        compose.onNodeWithTag("duplicate_view").assertExists()
        compose.onNodeWithTag("duplicate_keep").assertDoesNotExist()
        compose.onNodeWithTag("duplicate_cancel").performClick()
        val alias = "https://m.bilibili.com/video/BV1GJ411x7h7?p=1"
        compose.onNodeWithTag("feed_share").performScrollTo().performTextReplacement(alias)
        submitAgain()
        compose.onNodeWithTag("duplicate_keep").assertExists()
        compose.activityRule.scenario.recreate()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("duplicate_keep").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("duplicate_keep").assertIsDisplayed()
        compose.onNodeWithTag("duplicate_cancel").performClick()
        compose.onNodeWithTag("feed_share").assertTextContains(alias)
        fun count() = runBlocking { api.request("GET", "/api/v1/fragments?date=$date&limit=20").getJSONArray("items").length() }
        assertEquals(1, count())
        submitAgain()
        compose.onNodeWithTag("duplicate_keep").performClick()
        compose.waitUntil(30_000) {
            application.getSharedPreferences("feed_last", android.content.Context.MODE_PRIVATE)
                .getLong("${api.baseUrl}:$userId", 0) !in listOf(0L, savedId)
        }
        assertEquals(2, count())
        assertEquals("Week 1", runBlocking { api.request("GET", "/api/v1/collection-intents/$savedId").getString("customLabel") })
        val wrongOwner = assertThrows(AuthApiFailure::class.java) { runBlocking {
            JsonApi(application.authRepository, userId + 1).request("GET", "/api/v1/fragments?limit=20")
        } }
        assertEquals(401, wrongOwner.status)
        compose.onNodeWithTag("nav_SETTINGS").performClick()
        compose.onNodeWithText("退出登录").performScrollTo().performClick()
        compose.onNodeWithText("确认退出").performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("login_username").fetchSemanticsNodes().isNotEmpty() }
    }
}
