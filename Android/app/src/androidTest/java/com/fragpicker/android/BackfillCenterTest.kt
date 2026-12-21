package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.fragpicker.android.feature.backfill.*
import com.fragpicker.android.core.auth.AuthApiFailure
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException

private fun task(id: Long = 1, video: Long = 9, state: String = "PENDING", revision: Long = 0,
    origin: String = "MANUAL") = JSONObject().put("id", id).put("fragmentId", video).put("kind", "INDEX")
    .put("state", state).put("revision", revision).put("processedChunks", 0).put("totalChunks", 2).put("origin", origin)
private fun page(vararg tasks: JSONObject, next: Long? = null) = JSONObject()
    .put("items", org.json.JSONArray(tasks.toList())).put("nextAfter", next ?: JSONObject.NULL)

class BackfillCenterTest {
    @get:Rule val ui = createComposeRule()
    private fun scroll(tag: String) { ui.onNodeWithTag("backfill_list").performScrollToNode(hasTestTag(tag)) }
    private fun confirm() { ui.onNodeWithTag("backfill_confirm").performClick() }

    @Test fun confirmsCreateAndOpensSourceWithoutChangingCursor() {
        var posts = 0; var opened = 0L; var key: String? = null
        ui.setContent { BackfillCenter(1, { method, path, body, requestKey ->
            if (method == "GET") page() else {
                posts++; key = requestKey
                assertEquals(INDEX_TASKS, path); assertEquals(9L, body!!.getLong("fragmentId")); task()
            }
        }, {}, { opened = it }, 9, "测试课程") }
        ui.onNodeWithTag("backfill_create").performClick()
        assertEquals(0, posts)
        confirm()
        ui.waitForIdle()
        assertEquals(1, posts); assertNotNull(java.util.UUID.fromString(key))
        scroll("backfill_open_1"); ui.onNodeWithTag("backfill_open_1").performClick()
        assertEquals(9L, opened)
    }

    @Test fun pauseResumeCancelUseConfirmedRevisions() {
        var current = task(state = "RUNNING", revision = 4)
        val writes = mutableListOf<String>()
        ui.setContent { BackfillCenter(1, { method, path, body, _ ->
            if (method == "GET") { if (path.contains('?')) page(current) else current }
            else {
                assertEquals(current.getString("state"), body!!.getString("expectedState"))
                assertEquals(current.getLong("revision"), body.getLong("expectedRevision"))
                val action = path.substringAfterLast('/'); writes += action
                current = task(state = when(action) { "pause" -> "PAUSED"; "resume" -> "PENDING"; else -> "CANCELLED" },
                    revision = current.getLong("revision") + 1)
                current
            }
        }, {}, {}) }
        for (action in listOf("pause", "resume", "cancel")) {
            scroll("backfill_${action}_1"); ui.onNodeWithTag("backfill_${action}_1").performClick(); confirm(); ui.waitForIdle()
        }
        assertEquals(listOf("pause", "resume", "cancel"), writes)
        scroll("backfill_create_1"); ui.onNodeWithTag("backfill_create_1").assertIsEnabled()
    }

    @Test fun ambiguousCreateRestoresWithoutReplayAndRetriesSameKey() {
        val restore = StateRestorationTester(ui)
        val keys = mutableListOf<String?>()
        restore.setContent { BackfillCenter(1, { method, _, _, key ->
            if (method == "GET") page() else {
                keys += key
                if (keys.size == 1) throw IOException("response lost")
                task()
            }
        }, {}, {}, 9) }
        ui.onNodeWithTag("backfill_create").performClick(); confirm(); ui.waitForIdle()
        assertEquals(1, keys.size)
        restore.emulateSavedInstanceStateRestore()
        ui.waitForIdle(); assertEquals(1, keys.size)
        scroll("backfill_retry"); ui.onNodeWithTag("backfill_retry").performClick(); ui.waitForIdle()
        assertEquals(2, keys.size); assertEquals(keys[0], keys[1])
        scroll("backfill_task_1"); ui.onNodeWithTag("backfill_task_1").assertExists()
    }

    @Test fun staleControlRequiresDiscardRefreshAndFreshConfirmation() {
        var current = task(state = "RUNNING", revision = 1); var writes = 0
        ui.setContent { BackfillCenter(1, { method, path, body, _ ->
            if (method == "GET") { if(path.contains('?')) page(current) else current }
            else {
                writes++
                if (writes == 1) {
                    current = task(state = "RUNNING", revision = 2)
                    throw AuthApiFailure(409, "BACKFILL_CHANGED")
                }
                assertEquals(2L, body!!.getLong("expectedRevision"))
                current = task(state = "PAUSED", revision = 3); current
            }
        }, {}, {}) }
        scroll("backfill_pause_1"); ui.onNodeWithTag("backfill_pause_1").performClick(); confirm()
        scroll("backfill_retry"); ui.onNodeWithTag("backfill_retry").assertIsNotEnabled()
        ui.onNodeWithTag("backfill_discard").performClick(); ui.waitForIdle()
        assertEquals(1, writes)
        scroll("backfill_pause_1"); ui.onNodeWithTag("backfill_pause_1").performClick(); confirm(); ui.waitForIdle()
        assertEquals(2, writes)
    }

    @Test fun paginatesWithoutSkippingHistoryAfterNewTask() {
        val reads = mutableListOf<String>()
        ui.setContent { BackfillCenter(1, { method, path, _, _ ->
            if (method == "POST") task(90, 9)
            else if (!path.contains('?')) task(90, 9)
            else { reads += path; if (path.contains("after=0&")) page(task(1, 8, "SUCCEEDED"), next=1)
                else page(task(2, 7, "SUCCEEDED")) }
        }, {}, {}, 9) }
        ui.onNodeWithTag("backfill_create").performClick(); confirm(); ui.waitForIdle()
        scroll("backfill_more"); ui.onNodeWithTag("backfill_more").performClick(); ui.waitForIdle()
        assertTrue(reads.any { it.contains("after=1&") })
        scroll("backfill_task_2"); ui.onNodeWithTag("backfill_task_2").assertExists()
    }

    @Test fun failedReadCanRefreshAndVisualOriginIsExplicit() {
        var reads = 0
        ui.setContent { BackfillCenter(1, { _, path, _, _ ->
            if (++reads == 1) throw IOException("offline")
            if(path.contains('?')) page(task(origin="VISUAL", state="SUCCEEDED")) else task(origin="VISUAL")
        }, {}, {}) }
        ui.onNodeWithTag("backfill_error").assertExists()
        ui.onNodeWithTag("backfill_refresh").performClick(); ui.waitForIdle()
        scroll("backfill_task_1"); ui.onNodeWithText("画面更新 · 索引已更新").assertExists()
    }

    @Test fun parserRejectsInvalidProgressAndCursorAndIgnoresOlderRevision() {
        assertThrows(IllegalArgumentException::class.java) { IndexTask.read(task().put("processedChunks", 3)) }
        val list = IndexTaskList()
        list.merge(IndexTask.read(task(revision=4))); list.merge(IndexTask.read(task(revision=2)))
        assertEquals(4L, list.rows.single().revision)
        assertThrows(IllegalArgumentException::class.java) { list.page(page(task(),next=2),0) }
        assertEquals(0L,list.cursor)
    }

    @Test fun pollsOnlyInForegroundAndDiscoversAutomaticTasks() {
        val lifecycle = object : androidx.lifecycle.LifecycleOwner {
            val registry = androidx.lifecycle.LifecycleRegistry(this)
            override val lifecycle: androidx.lifecycle.Lifecycle get() = registry
        }
        ui.runOnUiThread { lifecycle.registry.currentState = androidx.lifecycle.Lifecycle.State.STARTED }
        val reads = java.util.concurrent.atomic.AtomicInteger()
        ui.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides lifecycle) {
                BackfillCenter(1, { _, _, _, _ ->
                    if(reads.incrementAndGet() == 1) page() else page(task(origin="VISUAL",state="SUCCEEDED"))
                }, {}, {})
            }
        }
        ui.waitUntil(10_000) { reads.get() >= 2 }
        scroll("backfill_task_1")
        ui.onNodeWithText("画面更新 · 索引已更新").assertExists()
        ui.runOnUiThread { lifecycle.registry.currentState = androidx.lifecycle.Lifecycle.State.CREATED }
        ui.waitForIdle()
        val stoppedAt = reads.get()
        Thread.sleep(5_500)
        assertEquals(stoppedAt,reads.get())
    }

    @Test fun changingAccountCancelsOldWriteAndNeverReplaysItForNewAccount() {
        val owner = androidx.compose.runtime.mutableLongStateOf(1)
        val started = java.util.concurrent.atomic.AtomicInteger()
        val cancelled = java.util.concurrent.atomic.AtomicInteger()
        var foreignWrites = 0
        ui.setContent {
            val account = owner.longValue
            BackfillCenter(account, { method, _, _, _ ->
                if (method == "GET") page()
                else if(account == 1L) {
                    started.incrementAndGet()
                    try { kotlinx.coroutines.awaitCancellation() } finally { cancelled.incrementAndGet() }
                } else { foreignWrites++; task() }
            }, {}, {}, 9)
        }
        ui.onNodeWithTag("backfill_create").performClick(); confirm()
        ui.waitUntil(5_000) { started.get() == 1 }
        ui.runOnIdle { owner.longValue = 2 }
        ui.waitUntil(5_000) { cancelled.get() == 1 }
        ui.onNodeWithTag("backfill_retry").assertDoesNotExist()
        ui.onNodeWithTag("backfill_create").assertIsEnabled()
        assertEquals(0,foreignWrites)
    }
}
