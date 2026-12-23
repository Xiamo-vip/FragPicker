package com.fragpicker.android

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.core.ui.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class EvidenceFramePreviewTest {
    @get:Rule val ui = createComposeRule()
    private fun bitmap() = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).asImageBitmap()

    @Test fun exactPointUsesReadOnlyCursorIncludingZero() = runBlocking {
        for (at in listOf(0L, 61600L)) {
            var path = ""; var url = ""
            readEvidenceFrame(42, at, {
                path = it
                JSONObject("""{"fragmentId":42,"frames":[{"atMs":$at,"image":{"url":"https://example.test/frame"}}]}""")
            }, { url = it; bitmap() })
            assertEquals("/api/v1/visual/42?afterMs=${at-1}&limit=1", path)
            assertEquals("https://example.test/frame", url)
        }
    }

    @Test fun wrongOwnerResourceOrAdjacentFrameNeverDecodes() = runBlocking {
        val pages = listOf(
            """{"fragmentId":99,"frames":[{"atMs":100,"image":{"url":"https://example.test/wrong"}}]}""",
            """{"fragmentId":42,"frames":[{"atMs":101,"image":{"url":"https://example.test/next"}}]}""",
            """{"fragmentId":42,"frames":[]}""",
            """{"fragmentId":42,"frames":[{"atMs":100,"image":null}]}"""
        )
        for (page in pages) {
            var decoded = false; var rejected = false
            try { readEvidenceFrame(42, 100, { JSONObject(page) }, { decoded = true; bitmap() }) }
            catch (_: Exception) { rejected = true }
            assertTrue(rejected); assertFalse(decoded)
        }
    }

    @Test fun loadingFailureRetryShowsActualFrameNotCover() {
        val first = CompletableDeferred<Unit>(); var calls = 0
        ui.setContent { EvidenceFrameContent("owner/base/video/frame", 100) {
            calls++
            if (calls == 1) { first.await(); error("Unavailable") }
            bitmap()
        } }
        ui.onNodeWithTag("evidence_frame_loading").assertExists()
        first.complete(Unit)
        ui.waitUntil { ui.onAllNodesWithTag("evidence_frame_unavailable").fetchSemanticsNodes().size == 1 }
        ui.onNodeWithContentDescription("视频封面").assertDoesNotExist()
        ui.onNodeWithText("重试画面").performClick()
        ui.waitUntil { ui.onAllNodesWithTag("evidence_frame_100").fetchSemanticsNodes().size == 1 }
        ui.onNodeWithContentDescription("命中关键帧 00:00").assertExists()
        ui.runOnIdle { assertEquals(2, calls) }
    }

    @Test fun missingTimestampDoesNotFetchOrPretendToBeCover() {
        var calls = 0
        ui.setContent { EvidenceFrameContent("missing", null) { calls++; bitmap() } }
        ui.onNodeWithTag("evidence_frame_unavailable").assertExists()
        ui.onNodeWithText("重试画面").assertDoesNotExist()
        ui.onNodeWithContentDescription("视频封面").assertDoesNotExist()
        ui.runOnIdle { assertEquals(0, calls) }
    }

    @Test fun expiredOwnershipRejectsPublicationAfterDecode() {
        ui.setContent { EvidenceFrameContent("expired-owner", 100,
            publish = { error("SESSION_EXPIRED") }) { bitmap() } }
        ui.waitUntil { ui.onAllNodesWithTag("evidence_frame_unavailable").fetchSemanticsNodes().size == 1 }
        ui.onNodeWithTag("evidence_frame_100").assertDoesNotExist()
    }

    @Test fun ownerBaseOrFrameChangeClearsBitmapAndRejectsLateCancelledResult() {
        var identity by mutableStateOf("owner1/base1/frame100")
        val old = CompletableDeferred<Unit>(); val next = CompletableDeferred<Unit>()
        ui.setContent {
            val key = identity
            EvidenceFrameContent(key, if (key.startsWith("owner1")) 100 else 200) {
                // Simulate a decoder that returns after cancellation: publication must still stop.
                withContext(NonCancellable) { if (key.startsWith("owner1")) old.await() else next.await() }
                bitmap()
            }
        }
        try {
            ui.onNodeWithTag("evidence_frame_loading").assertExists()
            ui.runOnIdle { identity = "owner2/base2/frame200" }
            old.complete(Unit)
            ui.waitForIdle()
            ui.onNodeWithTag("evidence_frame_100").assertDoesNotExist()
            ui.onNodeWithTag("evidence_frame_loading").assertExists()
            next.complete(Unit)
            ui.waitUntil { ui.onAllNodesWithTag("evidence_frame_200").fetchSemanticsNodes().size == 1 }
            ui.onNodeWithTag("evidence_frame_100").assertDoesNotExist()
        } finally { old.complete(Unit); next.complete(Unit) }
    }
}
