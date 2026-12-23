package com.fragpicker.android.feature.detail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private fun formatSeconds(ms: Long) = java.math.BigDecimal.valueOf(ms, 3).stripTrailingZeros().toPlainString()
private fun parseSeconds(input: String): Long? = runCatching {
    require(input.matches(Regex("[0-9]{1,9}([.][0-9]{1,3})?")))
    input.toBigDecimal().movePointRight(3).longValueExact()
}.getOrNull()

@Composable
internal fun SaveSegmentButton(api: JsonApi, id: Long, start: Long, end: Long) {
    var editing by rememberSaveable(id, start, end) { mutableStateOf(false) }
    var saved by remember(id, start, end) { mutableStateOf(false) }
    TextButton(onClick = { editing = true }, modifier = Modifier.testTag("save_segment")) {
        Text(if (saved) "已保存 · 可在详情笔记查看" else "保存片段")
    }
    if (editing) SegmentEditor(api, id, start, end, null, { editing = false }) {
        editing = false
        saved = true
    }
}

@Composable
internal fun SegmentEditor(api: JsonApi, id: Long, start: Long, end: Long, existing: JSONObject?,
                           close: () -> Unit, done: () -> Unit) {
    val scope = rememberCoroutineScope()
    var first by rememberSaveable { mutableStateOf(formatSeconds(start)) }
    var last by rememberSaveable { mutableStateOf(formatSeconds(end)) }
    var note by rememberSaveable { mutableStateOf(existing?.optString("note").orEmpty()) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun save() {
        val a = parseSeconds(first)
        val b = parseSeconds(last)
        if (a == null || b == null || a >= b) {
            error = "结束时间应大于开始时间，最多保留三位小数。"
            return
        }
        sending = true
        error = null
        scope.launch {
            try {
                val body = JSONObject().put("note", note)
                if (existing == null) {
                    api.request("POST", "/api/v1/segments", body.put("fragmentId", id).put("startMs", a).put("endMs", b))
                } else {
                    api.request("PUT", "/api/v1/segments/${existing.getLong("id")}", body.put("revision", existing.getLong("revision")))
                }
                done()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                error = when ((failure as? AuthApiFailure)?.status) {
                    409 -> "已有不同笔记，请重新打开详情中的笔记再编辑。"
                    400 -> "请检查时间是否超出视频时长。"
                    else -> failureMessage(failure)
                }
            } finally { sending = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!sending) close() },
        title = { Text(if (existing == null) "保存知识片段" else "编辑笔记") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (existing == null) {
                    val keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    OutlinedTextField(first, { first = it.take(13) }, enabled = !sending, keyboardOptions = keyboard,
                        label = { Text("开始时间（秒）") }, singleLine = true, modifier = Modifier.testTag("segment_start"))
                    OutlinedTextField(last, { last = it.take(13) }, enabled = !sending, keyboardOptions = keyboard,
                        label = { Text("结束时间（秒）") }, singleLine = true, modifier = Modifier.testTag("segment_end"))
                } else Text("${timestamp(start)} – ${timestamp(end)}")
                OutlinedTextField(note, { if (it.length <= 1000) note = it }, enabled = !sending, maxLines = 5,
                    label = { Text("我的笔记（可选）") }, modifier = Modifier.testTag("segment_note"))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { Button(enabled = !sending, onClick = ::save, modifier = Modifier.testTag("segment_submit")) {
            Text(if (sending) "保存中…" else "保存")
        } },
        dismissButton = { TextButton(enabled = !sending, onClick = close) { Text("取消") } })
}

@Composable
internal fun SegmentNotes(api: JsonApi, id: Long, start: Long, end: Long, play: (Long, Long?) -> Unit) {
    val scope = rememberCoroutineScope()
    val openVideo=com.fragpicker.android.core.ui.LocalOpenVideo.current
    var rows by remember(id) { mutableStateOf(emptyList<JSONObject>()) }
    var before by remember(id) { mutableStateOf<Long?>(null) }
    var loading by remember { mutableStateOf(true) }
    var revision by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf<JSONObject?>(null) }
    var deleting by remember { mutableStateOf<JSONObject?>(null) }
    var removing by remember { mutableStateOf(false) }
    fun reload() {
        before = null
        rows = emptyList()
        revision++
    }
    LaunchedEffect(id, revision) {
        loading = true
        failure = null
        try {
            val page = api.request("GET", "/api/v1/segments?fragmentId=$id" + (before?.let { "&before=$it" } ?: ""))
            rows = rows + page.getJSONArray("items").objects()
            before = page.optionalLong("nextBefore")
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { failure = failureMessage(error) }
        finally { loading = false }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !loading, onClick = { current = null; editing = true },
            modifier = Modifier.fillMaxWidth().testTag("new_segment")) { Text("标记时间并写笔记") }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (failure != null) {
            Text(failure.orEmpty(), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = ::reload) { Text("重新加载") }
        } else if (rows.isEmpty()) Text("还没有笔记。标记一段值得回看的内容吧。")
        rows.forEach { row ->
            val a = row.getLong("startMs")
            val b = row.getLong("endMs")
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(row.optionalString("note") ?: "已标记的片段", style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = { play(a, b) }) { Text("回放 · ${timestamp(a)} – ${timestamp(b)}") }
                    com.fragpicker.android.feature.action.ActionButton(api,row.getLong("id")){destination->
                        if(destination.fragmentId==id){val at=destination.startMs?:a;play(at,destination.endMs)}
                        else openVideo(destination)
                    }
                    com.fragpicker.android.feature.export.ExportButton(api,com.fragpicker.android.feature.export.ExportSelection("SEGMENTS",listOf(row.getLong("id"))),"导出此片段","segment_export_${row.getLong("id")}")
                    com.fragpicker.android.feature.review.CreateReviewButton(api,row.getLong("id"))
                    com.fragpicker.android.feature.review.GenerateReviewButton(api,row.getLong("id")){destination->
                        if(destination.fragmentId==id){val at=destination.startMs?:a;play(at,destination.endMs?:Math.addExact(at,1))}
                        else openVideo(destination)
                    }
                    com.fragpicker.android.feature.review.FeynmanButton(api,row.getLong("id")){destination->
                        if(destination.fragmentId==id){val at=destination.startMs?:a;play(at,destination.endMs)}
                        else openVideo(destination)
                    }
                    Row {
                        TextButton(onClick = { current = row; editing = true }, modifier = Modifier.testTag("edit_note")) { Text("编辑") }
                        TextButton(onClick = { deleting = row }, modifier = Modifier.testTag("delete_note")) { Text("删除") }
                    }
                }
            }
        }
        if (before != null && !loading && failure == null) TextButton(onClick = { revision++ }) { Text("加载更多笔记") }
    }
    if (editing) SegmentEditor(api, id, current?.getLong("startMs") ?: start, current?.getLong("endMs") ?: end,
        current, { editing = false }) { editing = false; reload() }
    deleting?.let { row ->
        AlertDialog(onDismissRequest = { if (!removing) deleting = null },
            title = { Text("删除这条片段笔记？") }, text = { Text("原视频和其他笔记会保留。") },
            confirmButton = {
                TextButton(enabled = !removing, modifier = Modifier.testTag("confirm_delete_note"), onClick = {
                    removing = true
                    scope.launch {
                        try {
                            api.request("DELETE", "/api/v1/segments/${row.getLong("id")}")
                            reload()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { failure = failureMessage(error) }
                        finally { removing = false; deleting = null }
                    }
                }) { Text("删除") }
            }, dismissButton = { TextButton(enabled = !removing, onClick = { deleting = null }) { Text("取消") } })
    }
}
