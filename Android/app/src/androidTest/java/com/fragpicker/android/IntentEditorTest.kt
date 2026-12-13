package com.fragpicker.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.theme.*
import com.fragpicker.android.feature.intent.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class IntentEditorTest {
    @get:Rule val ui = createComposeRule()

    private fun render(editor: IntentEditor) {
        ui.setContent {
            FragmentsPickerTheme(ThemeMode.DARK) {
                LaunchedEffect(editor) { editor.load() }
                Column(Modifier.statusBarsPadding()) { IntentPanel(editor) }
            }
        }
    }

    @Test fun customLabelCountsUnicodeAndClearingDoesNotResendIt() {
        val writes = mutableListOf<JSONObject>()
        render(IntentEditor(7) { method, body ->
            if (method == "PUT") writes.add(requireNotNull(body))
            JSONObject().put("fragmentId", 7).put("kind", body?.getString("kind") ?: "NONE")
                .put("revision", writes.size).put("customLabel", body?.opt("customLabel"))
        })
        ui.onNodeWithTag("intent_edit").performClick()
        ui.onNodeWithTag("intent_CUSTOM").performScrollTo().performClick()
        ui.onNodeWithTag("intent_save").assertIsNotEnabled()
        val text = "😀".repeat(80)
        ui.onNodeWithTag("intent_custom").performScrollTo().performTextReplacement(text + "甲")
        ui.onNodeWithTag("intent_save").assertIsNotEnabled()
        ui.onNodeWithTag("intent_custom").performTextReplacement("  $text  ")
        ui.onNodeWithTag("intent_save").performClick()
        ui.onNodeWithTag("intent_edit").assertTextContains(text, substring = true).performClick()
        ui.onNodeWithTag("intent_NONE").performScrollTo().performClick()
        ui.onNodeWithTag("intent_save").performClick()
        ui.onNodeWithText("收藏意图 · 未设置").assertExists()
        ui.runOnIdle {
            assertEquals(2, writes.size)
            assertEquals(0L, writes.first().getLong("revision"))
            assertEquals(text, writes.first().getString("customLabel"))
            assertEquals(1L, writes.last().getLong("revision"))
            assertFalse(writes.last().has("customLabel"))
        }
    }

    @Test fun disconnectAndConflictRequireExplicitRefreshWithoutAutomaticOverwrite() {
        var reads = 0
        var writes = 0
        render(IntentEditor(7) { method, _ ->
            if (method == "PUT") {
                writes++
                throw AuthApiFailure(409, "INTENT_CHANGED")
            }
            if (++reads == 1) throw java.io.IOException()
            JSONObject().put("fragmentId", 7).put("revision", reads)
                .put("kind", if (reads == 2) "PRACTICE" else "PROJECT")
        })
        ui.onNodeWithText("重新读取收藏意图").performClick()
        ui.onNodeWithText("收藏意图 · 值得实践").performClick()
        ui.onNodeWithTag("intent_EXAM").performScrollTo().performClick()
        ui.onNodeWithTag("intent_save").performClick()
        ui.onNodeWithTag("intent_reload").performClick()
        ui.onNodeWithText("收藏意图 · 项目参考").assertExists()
        ui.runOnIdle { assertEquals(1, writes) }
    }
}
