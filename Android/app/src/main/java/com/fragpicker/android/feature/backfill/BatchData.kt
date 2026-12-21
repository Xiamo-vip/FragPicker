package com.fragpicker.android.feature.backfill

import androidx.compose.runtime.*
import com.fragpicker.android.core.network.optionalString
import org.json.JSONObject
import java.time.*

internal const val INDEX_BATCHES = "/api/v1/backfills/index-batches"
internal val batchStates = setOf("DRAFT", "PENDING", "RUNNING", "PAUSED", "COMPLETED", "COMPLETED_WITH_ERRORS", "CANCELLED")
internal val batchItemStates = setOf("QUEUED", "ACTIVE", "SUCCEEDED", "FAILED", "SKIPPED", "CANCELLED")

internal fun dateRange(from: String, to: String): Pair<LocalDate, LocalDate> {
    require(from.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) && to.matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
    val a = LocalDate.parse(from); val b = LocalDate.parse(to)
    require(a.year >= 1970 && b.year <= 9999 && !a.isAfter(b))
    return a to b
}

internal data class IndexBatch(val id: Long, val state: String, val revision: Long, val from: String, val to: String,
    val total: Int, val queued: Int, val active: Int, val succeeded: Int, val failed: Int, val skipped: Int, val cancelled: Int,
    val expired: Boolean, val expiresAt: String, val error: String?, val nextCheck: String?, val duration: Long?) {
    val watch get() = state in setOf("PENDING", "RUNNING", "PAUSED") || state == "DRAFT" && !expired
    val canRetry get() = state !in setOf("DRAFT", "CANCELLED")
    val summary get() = "共 $total · 排队 $queued · 当前 $active · 成功 $succeeded · 失败 $failed · 跳过 $skipped · 取消 $cancelled"
    companion object {
        fun read(j: JSONObject): IndexBatch {
            val c = j.getJSONObject("counts")
            val b = IndexBatch(j.getLong("id"), j.getString("state"), j.getLong("revision"), j.getString("fromDate"), j.getString("toDate"),
                c.getInt("total"), c.getInt("queued"), c.getInt("active"), c.getInt("succeeded"), c.getInt("failed"), c.getInt("skipped"), c.getInt("cancelled"),
                j.getBoolean("previewExpired"), j.getString("expiresAt"), j.optionalString("errorCode"), j.optionalString("nextAttemptAt"),
                if (j.isNull("estimatedDurationSeconds")) null else j.getLong("estimatedDurationSeconds"))
            require(j.getString("kind") == "INDEX" && j.getDouble("estimatedAdditionalCloudCost") == 0.0)
            require(b.id > 0 && b.revision >= 0 && b.state in batchStates)
            dateRange(b.from, b.to); LocalDateTime.parse(b.expiresAt); b.nextCheck?.let { LocalDateTime.parse(it) }
            require(listOf(b.total,b.queued,b.active,b.succeeded,b.failed,b.skipped,b.cancelled).all { it in 0..1000 })
            require(b.total == b.queued + b.active + b.succeeded + b.failed + b.skipped + b.cancelled && b.active <= 1)
            require(b.duration == null || b.duration >= 0)
            return b
        }
    }
}

internal data class BatchItem(val ordinal: Int, val video: Long?, val title: String?, val state: String,
    val attempt: Int, val reason: String?, val task: Long?) {
    companion object {
        fun read(j: JSONObject): BatchItem {
            fun id(key: String) = if (j.isNull(key)) null else j.getLong(key).also { require(it > 0) }
            val item = BatchItem(j.getInt("ordinal"), id("fragmentId"), j.optionalString("title"), j.getString("state"),
                j.getInt("attempt"), j.optionalString("reason"), id("taskId"))
            require(item.ordinal in 1..1000 && item.attempt >= 0 && item.state in batchItemStates)
            return item
        }
    }
}

internal class BatchHistory {
    var rows by mutableStateOf<List<IndexBatch>>(emptyList()); private set
    var cursor by mutableLongStateOf(0); private set
    var more by mutableStateOf(false); private set
    var loaded by mutableStateOf(false); private set
    fun reset() { rows = emptyList(); cursor = 0; more = false; loaded = false }
    fun remove(id: Long) { rows = rows.filterNot { it.id == id } }
    fun merge(b: IndexBatch) {
        if (rows.any { it.id == b.id && it.revision > b.revision }) return
        rows = (rows.filterNot { it.id == b.id } + b).sortedBy { it.id }
    }
    fun page(j: JSONObject, after: Long) {
        val a = j.getJSONArray("items"); require(a.length() <= 20)
        val values = (0 until a.length()).map { IndexBatch.read(a.getJSONObject(it)) }
        require(values.all { it.id > after } && values.zipWithNext().all { (a,b) -> a.id < b.id })
        val next = if (j.isNull("nextAfter")) null else j.getLong("nextAfter")
        require(next == null || values.isNotEmpty() && next == values.last().id)
        values.forEach(::merge); cursor = values.lastOrNull()?.id ?: after; more = next != null; loaded = true
    }
}

internal class BatchItems {
    var rows by mutableStateOf<List<BatchItem>>(emptyList()); private set
    var cursor by mutableIntStateOf(0); private set
    var more by mutableStateOf(false); private set
    var loaded by mutableStateOf(false); private set
    fun reset() { rows = emptyList(); cursor = 0; more = false; loaded = false }
    fun page(j: JSONObject, after: Int, advance: Boolean = true) {
        val a = j.getJSONArray("items"); require(a.length() <= 20)
        val values = (0 until a.length()).map { BatchItem.read(a.getJSONObject(it)) }
        require(values.withIndex().all { (i,v) -> v.ordinal == after + i + 1 })
        val next = if (j.isNull("nextAfter")) null else j.getInt("nextAfter")
        require(next == null || values.isNotEmpty() && next == values.last().ordinal)
        rows = (rows.filterNot { old -> values.any { it.ordinal == old.ordinal } } + values).sortedBy { it.ordinal }
        if (advance) { cursor = values.lastOrNull()?.ordinal ?: after; more = next != null; loaded = true }
    }
}

internal data class BatchOperation(val action: String, val id: Long = 0, val state: String = "", val revision: Long = 0,
    val ordinal: Int = 0, val from: String = "", val to: String = "", val key: String = "") {
    val path get() = when (action) { "preview" -> "$INDEX_BATCHES/previews"; "retry" -> "$INDEX_BATCHES/$id/items/$ordinal/retry"; else -> "$INDEX_BATCHES/$id/$action" }
    fun body() = if (action == "preview") JSONObject().put("fromDate", from).put("toDate", to)
        else JSONObject().put("expectedState", state).put("expectedRevision", revision)
    fun json() = JSONObject().put("action",action).put("id",id).put("state",state).put("revision",revision)
        .put("ordinal",ordinal).put("from",from).put("to",to).put("key",key).toString()
    companion object {
        fun read(raw: String): BatchOperation {
            val j = JSONObject(raw)
            val op = BatchOperation(j.getString("action"),j.getLong("id"),j.getString("state"),j.getLong("revision"),
                j.getInt("ordinal"),j.getString("from"),j.getString("to"),j.getString("key"))
            require(op.action in setOf("preview","confirm","pause","resume","cancel","retry"))
            if (op.action == "preview") { dateRange(op.from,op.to); java.util.UUID.fromString(op.key) }
            else { require(op.id > 0 && op.state in batchStates && op.revision >= 0); if(op.action == "retry") require(op.ordinal in 1..1000) }
            return op
        }
    }
}

internal fun batchLabel(state: String) = when(state) {
    "DRAFT" -> "仅预览，尚未开始"; "PENDING" -> "等待处理"; "RUNNING" -> "正在分批升级"; "PAUSED" -> "已暂停"
    "COMPLETED" -> "批次已结束"; "COMPLETED_WITH_ERRORS" -> "批次结束，有失败项"; else -> "已取消"
}
internal fun itemLabel(state: String) = when(state) {
    "QUEUED" -> "排队中"; "ACTIVE" -> "当前项"; "SUCCEEDED" -> "升级成功"; "FAILED" -> "升级失败"; "SKIPPED" -> "已跳过"; else -> "已取消"
}
internal fun beijingTime(raw: String) = LocalDateTime.parse(raw).atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Asia/Shanghai"))
    .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")) + " 北京时间"
