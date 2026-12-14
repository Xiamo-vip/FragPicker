package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.similarity.*
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DiscoveryPanelTest {
    @get:Rule val ui = createComposeRule()

    private fun page(status: String, generation: Long, vararg ids: Long) = JSONObject()
        .put("fragmentId", 9).put("generation", generation).put("status", status)
        .put("items", JSONArray(ids.map { id ->
            JSONObject().put("fragmentId", id).put("title", "课程$id")
                .put("knowledgeScore", .86).put("relation", "RELATED_KNOWLEDGE")
        }))

    @Test fun startsCancelsAndOpensOnlyAnOwnedHit() {
        val methods = mutableListOf<String>()
        var opened = 0L
        ui.setContent {
            DiscoveryPanel(9, { method, path ->
                methods.add(method + path.substringAfter("discovery"))
                when (method) {
                    "POST" -> page("PENDING", 1)
                    "DELETE" -> page("CANCELLED", 1, 4)
                    else -> page("NOT_STARTED", 0)
                }
            }, {}, { opened = it })
        }
        ui.onNodeWithTag("discovery_action").performClick()
        ui.onNodeWithText("取消扫描").performClick()
        ui.onNodeWithText("语义 86%").assertExists()
        ui.onNodeWithTag("discovery_open_4").performScrollTo().performClick()
        assertEquals(4L, opened)
        assertEquals(listOf("GET","POST?generation=0","DELETE?generation=1"), methods)
    }

    @Test fun preservesPageOnNetworkErrorAndValidatesContinuation() = runBlocking {
        var count = 0
        val state = DiscoveryState(9) { _, path ->
            if (count > 0) assertTrue(path.endsWith("?generation=2&after=4"))
            when (++count) {
                1 -> page("COMPLETE", 2, 4).put("nextAfter", 4)
                2 -> throw IOException()
                3 -> page("COMPLETE", 2, 9)
                else -> page("COMPLETE", 2, 7)
            }
        }
        state.fetch()
        repeat(2) {
            state.fetch(more = true)
            assertNotNull(state.error)
            assertEquals(1, state.rows.size)
        }
        state.fetch(more = true)
        assertNull(state.error)
        assertEquals(listOf(4L,7L), state.rows.map { it.getLong("fragmentId") })
    }

    @Test fun refreshRecoversFromOfflineAndShowsInsufficientEvidence() {
        var offline = true
        ui.setContent {
            DiscoveryPanel(9, { _, _ ->
                if (offline) throw IOException()
                page("COMPLETE", 1).put("insufficient", 2)
            }, {}, {})
        }
        ui.onNodeWithText("请检查网络", substring = true).assertExists()
        offline = false
        ui.onNodeWithTag("discovery_refresh").performClick()
        ui.onNodeWithText("2 条证据不足", substring = true).assertExists()
        ui.onNodeWithText("未找到相似视频").assertExists()
    }
}

class DiscoveryDeviceIntegrationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @org.junit.After fun cleanup() = cleanupRealSession()

    @Test fun findsOnlyOwnedDerivativeLessonAndOpensReference() {
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("realBackend") == "true" && args.getString("knowledgeFixture") == "true")
        org.junit.Assume.assumeTrue(args.getString("class") == javaClass.name)
        fun waitFor(matcher: SemanticsMatcher) = ui.waitUntil(45_000) {
            ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
        waitFor(hasTestTag("login_username") and isEnabled())
        ui.onNodeWithTag("login_username").performTextInput("android_fixture")
        ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!")
        ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        waitFor(hasTestTag("home_search"))
        ui.onNodeWithTag("home_search").performClick()
        ui.onNodeWithTag("search_query").performTextInput("导数")
        ui.onNodeWithTag("search_submit").performClick()
        val source = "导数与瞬时变化率课程"
        val other = "另一位老师讲导数"
        waitFor(hasText(source))
        ui.onNodeWithText(source).performScrollTo().performClick()
        waitFor(hasTestTag("discovery_entry"))
        ui.onNodeWithTag("discovery_entry").performScrollTo().performClick()
        waitFor(hasText("扫描我的收藏"))
        ui.onNodeWithTag("discovery_action").performClick()
        waitFor(hasText("扫描完成"))
        ui.onNodeWithTag("discovery_list").performScrollToNode(hasText(other))
        ui.onNodeWithText("已检查 1 条 · 开始时 1 条").assertExists()
        ui.onNodeWithText("其他人的秘密数学课程").assertDoesNotExist()
        ui.onNodeWithText("内容相似").assertExists()
        ui.onNodeWithText("查看原片").performScrollTo().performClick()
        waitFor(hasText(other) and hasAnyAncestor(hasTestTag("detail_page")))
    }
}
