package com.fragpicker.android

import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.feature.search.SearchScreen
import com.fragpicker.android.core.theme.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SearchScreenTest {
    @get:Rule val ui = createComposeRule()

    @Test fun validatesFiltersThenShowsResultsAndEmptyState() {
        val requests = mutableListOf<JSONObject>()
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.LIGHT) {
                SearchScreen({}, { request ->
                    requests.add(request)
                    if (requests.size == 1) listOf(JSONObject().put("fragmentId", 17).put("title", "导数")) else emptyList()
                }) { Text(it.getString("title")) }
            }
        }
        fun tap(tag: String) = ui.onNodeWithTag(tag).performScrollTo().performClick()
        tap("search_submit")
        ui.onNodeWithText("请输入想找的知识。").assertExists()
        ui.onNodeWithTag("search_query").performTextInput("变化率")
        tap("search_filters")
        ui.onNodeWithTag("search_keyword").performScrollTo().performTextInput("数学")
        ui.onNodeWithTag("search_from").performScrollTo().performTextInput("2026-02-30")
        tap("search_submit")
        ui.runOnIdle { assertTrue(requests.isEmpty()) }
        ui.onNodeWithTag("search_from").performScrollTo().performTextReplacement("2026-02-28")
        tap("search_submit")
        ui.onNodeWithText("导数").assertExists()
        ui.runOnIdle {
            val body = requests.single()
            assertEquals("变化率", body.getString("query"))
            assertEquals("数学", body.getString("keyword"))
            assertEquals("2026-02-28", body.getString("fromDate"))
            assertFalse(body.has("toDate"))
        }
        tap("search_submit")
        ui.onNodeWithText("未找到相关视频", substring = true).assertExists()
        ui.onNodeWithText("导数").assertDoesNotExist()
    }
}
