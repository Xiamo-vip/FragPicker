package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.feature.feed.DuplicateCheck
import com.fragpicker.android.feature.feed.DuplicateDialog
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DuplicateCheckTest {
    @get:Rule val ui = createComposeRule()

    private fun response(vararg rows: JSONObject) =
        JSONObject().put("items", JSONArray(rows.toList())).put("hasMore", false)

    private fun match(id: Long, exact: Boolean) = JSONObject().put("fragmentId", id).put("title", "微积分")
        .put("sameLink", exact).put("samePlatformResource", !exact)

    @Test fun onlyValidEmptyResultsSkipConfirmation() {
        assertNull(DuplicateCheck.parse(response()))
        assertThrows(IllegalArgumentException::class.java) { DuplicateCheck.parse(response().put("hasMore", true)) }
        assertThrows(IllegalArgumentException::class.java) { DuplicateCheck.parse(response(match(0, true))) }
        assertThrows(IllegalArgumentException::class.java) {
            DuplicateCheck.parse(response(match(2, false).put("samePlatformResource", false)))
        }
    }

    @Test fun exactLinkOpensCorrectOriginalAndDoesNotOfferCopy() {
        val check = checkNotNull(DuplicateCheck.parse(response(match(10, false), match(20, true))))
        var opened = 0L
        ui.setContent { DuplicateDialog(check, {}, { fail() }) { opened = it } }
        ui.onNodeWithTag("duplicate_keep").assertDoesNotExist()
        ui.onNodeWithTag("duplicate_view").performClick()
        assertEquals(20L, opened)
    }

    @Test fun unavailableRequiresAnExplicitChoice() {
        var submitted = 0
        ui.setContent {
            DuplicateDialog(DuplicateCheck(emptyList(), false, unavailable = true), {}, { submitted++ }, null)
        }
        ui.onNodeWithText("暂时无法查重").assertExists()
        assertEquals(0, submitted)
        ui.onNodeWithTag("duplicate_keep").performClick()
        assertEquals(1, submitted)
    }
}
