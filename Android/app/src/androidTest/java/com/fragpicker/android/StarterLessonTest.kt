package com.fragpicker.android

import android.view.View
import android.view.ViewGroup
import android.widget.VideoView
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.fragpicker.android.feature.offline.OfflineLibrary
import com.fragpicker.android.feature.offline.StarterLesson
import com.fragpicker.android.feature.offline.StarterLessonRoute
import java.net.URI
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class StarterLessonTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun bundledLessonReopensWithoutDuplicatesAndMapsSearchHitsToPrivateVideo() {
        val first = StarterLesson.open(context)
        val before = first.rows(1).map { it.rowKey }
        val library = StarterLesson.open(context)
        assertEquals(first.scope, library.scope)
        assertEquals(before, library.rows(1).map { it.rowKey })
        assertEquals(1L, library.packages().single().id)
        assertEquals(4, library.rows(1, "TRANSCRIPT").size)
        assertNull(library.binding())
        assertTrue(library.pending().isEmpty())

        val clip = library.rows(1, "VIDEO_CLIP").single()
        val local = library.clipFile(clip)
        assertEquals("file", local.uri.scheme)
        listOf("0.30000000000000004", "二进制", "isclose", "金额").forEachIndexed { index, term ->
            val start = index * 8_000L
            val hit = library.search(term, 1).single { it.kind == "TRANSCRIPT" && it.startMs == start }
            val link = library.clipsFor(hit).single()
            assertEquals(clip.id, link.row.id)
            assertEquals("FULL", link.coverage)
            assertEquals(start, link.seekSourceMs)
            assertEquals(start, local.clip.localPosition(link.seekSourceMs))
        }

        // Each control differs by one scope component. Never clear the device's libraries.
        assertTrue(URI(library.base).host.endsWith(".invalid"))
        listOf(
            OfflineLibrary(context, Long.MAX_VALUE, library.base),
            OfflineLibrary(context, library.owner, "https://starter-test-account.invalid")
        ).forEach { other ->
            try {
                assertNotEquals(library.scope, other.scope)
                assertTrue(other.search("isclose").isEmpty())
                assertFalse(other.clipAllowed(clip))
            } finally {
                other.close()
            }
        }
    }

    private fun visible(tag: String): SemanticsNodeInteraction {
        val target = hasTestTag(tag)
        ui.waitUntil(30_000) { ui.onAllNodes(target).fetchSemanticsNodes().isNotEmpty() }
        val node = ui.onNode(target)
        if (ui.onAllNodes(target and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) {
            node.performScrollTo()
        }
        return node.assertIsDisplayed()
    }

    private fun findVideo(view: View): VideoView? {
        if (view is VideoView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findVideo(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    @Test fun searchSeeksRealDecoderThenLocalQuizReturnsToSearchWithoutSync() {
        var exited = false
        ui.setContent { MaterialTheme { StarterLessonRoute(onExit = { exited = true }) } }
        visible("lesson_search").performTextReplacement("missingchapterxyz")
        visible("lesson_empty")
        ui.onNodeWithTag("lesson_hit_2").assertDoesNotExist()
        visible("lesson_search").performTextReplacement("isclose")
        visible("lesson_hit_2").performClick()

        val play = visible("offline_clip_play")
        val video = ui.runOnUiThread {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).first()
            requireNotNull(findVideo(activity.window.decorView))
        }
        ui.waitUntil(30_000) { ui.runOnUiThread { video.currentPosition in 15_750..16_250 } }
        val initial = ui.runOnUiThread {
            assertFalse(video.isPlaying)
            video.currentPosition
        }
        play.assertIsEnabled().performClick()
        ui.waitUntil(15_000) { ui.runOnUiThread { video.isPlaying && video.currentPosition >= initial + 700 } }
        play.performClick()

        visible("lesson_quiz").performClick()
        visible("lesson_choice_1").performClick()
        visible("lesson_correct")
        visible("lesson_back").performClick()
        visible("lesson_search")
        ui.runOnIdle { assertFalse(exited) }
        val library = StarterLesson.open(context)
        assertTrue(library.pending().isEmpty())
        assertTrue(library.deliveries().isEmpty())
    }
}
