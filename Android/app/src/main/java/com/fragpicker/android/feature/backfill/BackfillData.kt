package com.fragpicker.android.feature.backfill

import androidx.compose.runtime.*
import org.json.JSONObject

internal const val INDEX_TASKS = "/api/v1/backfills/index"
internal enum class UpgradeKind(val path: String, val tag: String) {
    INDEX(INDEX_TASKS, "backfill"),
    FRAME("/api/v1/backfills/frame-embeddings", "frame_upgrade")
}
internal val taskStates = setOf("PENDING", "RUNNING", "PAUSED", "SUCCEEDED", "FAILED", "CANCELLED")

internal data class IndexTask(val id: Long, val video: Long, val state: String, val revision: Long,
    val done: Int, val total: Int, val origin: String, val error: String?, val controlRevision: Long? = null) {
    val active get() = state in setOf("PENDING", "RUNNING", "PAUSED")
    companion object {
        fun read(json: JSONObject, kind: UpgradeKind = UpgradeKind.INDEX): IndexTask {
            if (kind == UpgradeKind.FRAME) {
                fun number(name: String): Long {
                    val raw = json.get(name)
                    require(raw is Int || raw is Long)
                    return (raw as Number).toLong()
                }
                val id = number("id"); val video = number("fragmentId"); val revision = number("revision")
                val done = number("completedFrames"); val total = number("totalFrames")
                require(id > 0 && video > 0 && revision >= 1 && total in 1L..60L && done in 0L..total)
                require(json.getString("modelVersion").matches(Regex("[A-Za-z0-9._:-]{1,128}")))
                val state = json.getString("state")
                require(state in taskStates && (state != "SUCCEEDED" || done == total))
                require(state !in setOf("PENDING", "RUNNING", "PAUSED") || done < total)
                val control = if (json.has("controlRevision")) number("controlRevision").also { require(it >= 1) } else null
                return IndexTask(id, video, state, revision, done.toInt(), total.toInt(), "FRAME",
                    json.optString("errorCode").takeUnless { it.isBlank() || it == "null" }, control)
            }
            val result = IndexTask(json.getLong("id"), json.getLong("fragmentId"), json.getString("state"),
                json.getLong("revision"), json.getInt("processedChunks"), json.getInt("totalChunks"),
                json.optString("origin", "MANUAL"), json.optString("errorCode").takeUnless { it.isBlank() || it == "null" })
            require(json.getString("kind") == "INDEX" && result.id > 0 && result.video > 0 && result.revision >= 0)
            require(result.state in taskStates && result.origin in setOf("MANUAL", "VISUAL"))
            require(result.done >= 0 && result.total >= result.done)
            return result
        }
    }
}

/** Retained intent, not a queue: restoration always requires an explicit retry. */
internal data class IndexOperation(val action: String, val video: Long, val task: Long = 0,
    val state: String = "", val revision: Long = 0, val key: String = "", val kind: UpgradeKind = UpgradeKind.INDEX,
    val controlRevision: Long? = null) {
    fun json() = JSONObject().put("action", action).put("video", video).put("task", task)
        .put("state", state).put("revision", revision).put("key", key).put("kind", kind.name)
        .apply { if (controlRevision != null) put("controlRevision", controlRevision) }.toString()
    fun body(): JSONObject = when {
        action == "create" -> JSONObject().put("fragmentId", video).apply {
            if (kind == UpgradeKind.FRAME) put("confirmed", true)
        }
        kind == UpgradeKind.FRAME -> JSONObject().put("expectedRevision", revision).apply {
            if (controlRevision != null) put("expectedControlRevision", controlRevision)
        }
        else -> JSONObject().put("expectedState", state).put("expectedRevision", revision)
    }
    val path get() = if (action == "create") kind.path else "${kind.path}/$task/$action"
    companion object {
        fun read(raw: String): IndexOperation {
            val j = JSONObject(raw)
            val op = IndexOperation(j.getString("action"), j.getLong("video"), j.getLong("task"),
                j.getString("state"), j.getLong("revision"), j.getString("key"),
                UpgradeKind.valueOf(j.optString("kind", "INDEX")),
                if (j.has("controlRevision")) j.getLong("controlRevision") else null)
            require(op.video > 0 && op.action in setOf("create", "pause", "resume", "cancel", "retry"))
            require(op.action != "retry" || op.kind == UpgradeKind.FRAME)
            if (op.action == "create") java.util.UUID.fromString(op.key)
            else require(op.task > 0 && op.state in taskStates && op.revision >= 0)
            require(op.action == "create" || op.kind != UpgradeKind.FRAME || op.revision >= 1)
            require(op.controlRevision == null || op.kind == UpgradeKind.FRAME && op.controlRevision >= 1)
            return op
        }
    }
}

/** Cursor tracks contiguous history, never a newly created task beyond an unloaded gap. */
internal class IndexTaskList(private val kind: UpgradeKind = UpgradeKind.INDEX) {
    var rows by mutableStateOf<List<IndexTask>>(emptyList()); private set
    var cursor by mutableLongStateOf(0L); private set
    var more by mutableStateOf(false); private set
    var loaded by mutableStateOf(false); private set
    fun reset() { rows = emptyList(); cursor = 0; more = false; loaded = false }
    fun merge(task: IndexTask) {
        val prior = rows.find { it.id == task.id }
        if (prior != null && prior.revision > task.revision) return
        rows = (rows.filterNot { it.id == task.id } + task).sortedBy { it.id }
    }
    fun remove(id: Long) { rows = rows.filterNot { it.id == id } }
    fun page(json: JSONObject, after: Long) {
        val array = json.getJSONArray("items")
        val values = (0 until array.length()).map { IndexTask.read(array.getJSONObject(it), kind) }
        require(values.size <= 20 && values.zipWithNext().all { (a,b) -> a.id < b.id })
        require(values.all { it.id > after })
        val next = if (json.isNull("nextAfter")) null else json.getLong("nextAfter")
        require(next == null || values.isNotEmpty() && next == values.last().id)
        values.forEach(::merge)
        cursor = values.lastOrNull()?.id ?: after
        more = next != null
        loaded = true
    }
}
