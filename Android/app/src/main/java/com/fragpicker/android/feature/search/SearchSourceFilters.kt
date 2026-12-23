package com.fragpicker.android.feature.search

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.feature.topic.TopicClient
import com.fragpicker.android.feature.topic.topicText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONObject

internal data class PlatformFilter(val code: String, val label: String)

internal fun readPlatformFilters(response: JSONObject): List<PlatformFilter> {
    val rows = response.getJSONArray("items")
    require(rows.length() in 1..64)
    return (0 until rows.length()).map {
        val row = rows.getJSONObject(it)
        val code = row.get("code") as String
        val label = row.get("label") as String
        require(code.matches(Regex("[A-Z][A-Z0-9_]{0,31}")))
        require(topicText(label, 80, true) == label)
        PlatformFilter(code, label)
    }.also { require(it.map(PlatformFilter::code).distinct().size == it.size) }
}

private data class SourceChoice(val code: String?, val id: Long?, val label: String, val detail: String? = null)

/** Read-only, paged picker. A failed refresh never silently clears the user's selected filter. */
@Composable
internal fun SearchSourceDialog(
    kind: String, platform: String?, topic: Long?, read: (suspend (String) -> JSONObject)?,
    dismiss: () -> Unit, choose: (String?, Long?, String?) -> Unit
) {
    val isPlatform = kind == "platform"
    var query by rememberSaveable { mutableStateOf("") }
    var applied by rememberSaveable { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var cursor by remember { mutableStateOf<Long?>(null) }
    var next by remember { mutableStateOf<Long?>(null) }
    var rows by remember { mutableStateOf<List<SourceChoice>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(kind, applied, cursor, revision) {
        loading = true
        error = null
        val before = cursor
        if (before == null) { rows = emptyList(); next = null; ready = false }
        try {
            val fetch = requireNotNull(read)
            val choices: List<SourceChoice>
            val more: Long?
            if (isPlatform) {
                choices = readPlatformFilters(fetch("/api/v1/search/platforms")).map { SourceChoice(it.code, null, it.label) }
                more = null
            } else {
                val page = TopicClient { method, path, body ->
                    require(method == "GET" && body == null)
                    fetch(path)
                }.list(before, applied.ifBlank { null })
                choices = page.items.map { SourceChoice(null, it.id, it.name, "${it.videos} 条视频 · ${it.segments} 个片段") }
                more = page.before
            }
            ensureActive()
            val combined = if (before == null) choices else rows + choices
            require(combined.map { it.code ?: it.id.toString() }.distinct().size == combined.size)
            rows = combined
            next = more
            ready = true
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            ensureActive()
            error = if (read == null) "筛选目录暂不可用，请更新服务后重试。" else failureMessage(e)
        } finally { if (isActive) loading = false }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (isPlatform) "选择视频平台" else "选择我的专题") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (isPlatform) "按原始投喂链接的平台筛选；不会重新分析视频。" else "仅列出当前账号的专题，空专题也可选择。")
                TextButton(onClick = { choose(null, null, null) }, modifier = Modifier.testTag("source_all")) { Text("不限") }
                if (!isPlatform) {
                    OutlinedTextField(query, { query = it.take(80) }, singleLine = true, label = { Text("专题名称") },
                        modifier = Modifier.fillMaxWidth().testTag("source_topic_query"))
                    TextButton(onClick = { applied = query.trim(); cursor = null; revision++ }, enabled = !loading,
                        modifier = Modifier.testTag("source_topic_search")) { Text("查找专题") }
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("source_loading"))
                error?.let {
                    Text(it, Modifier.testTag("source_error"), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { revision++ }, enabled = !loading, modifier = Modifier.testTag("source_retry")) { Text("重试加载") }
                }
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp).testTag("source_list"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (ready && rows.isEmpty()) item { Text(if (applied.isEmpty()) "还没有专题，可先在首页创建。" else "没有匹配的专题，请修改名称或选择不限。", Modifier.testTag("source_empty")) }
                    items(rows, key = { it.code ?: it.id.toString() }) { row ->
                        val selected = if (isPlatform) platform == row.code else topic == row.id
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected, role = Role.RadioButton, onClick = { choose(row.code, row.id, row.label) })
                            .testTag(if (isPlatform) "source_platform_${row.code}" else "source_topic_${row.id}")) {
                            RadioButton(selected, onClick = null)
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(row.label)
                                row.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                    if (next != null && error == null) item {
                        TextButton(onClick = { cursor = next }, enabled = !loading, modifier = Modifier.testTag("source_more")) { Text("加载更多专题") }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss, modifier = Modifier.testTag("source_cancel")) { Text("取消") } })
}
