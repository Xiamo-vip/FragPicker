package com.fragpicker.android.feature.similarity

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.fragpicker.android.core.ui.VideoDestination
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.roundToInt

internal fun relationLabel(code: String) = when (code) {
    "SAME_FILE" -> "视频文件相同"
    "SAME_PLATFORM_RESOURCE" -> "平台视频编号相同"
    "SIMILAR_CONTENT" -> "内容相似"
    "RELATED_KNOWLEDGE" -> "知识相关"
    "NO_STRONG_MATCH" -> "未发现明显相似"
    else -> "证据不足"
}

internal fun scores(row: JSONObject): String =
    listOf("frameScore" to "画面", "transcriptScore" to "转写", "knowledgeScore" to "语义")
        .mapNotNull { (field, label) ->
            val score = row.optDouble(field)
            if (score in 0.0..1.0) "$label ${(100 * score).roundToInt()}%" else null
        }.joinToString("  ·  ")

internal class DiscoveryState(
    private val id: Long, private val request: suspend (String, String) -> JSONObject
) {
    var page by mutableStateOf<JSONObject?>(null)
        private set
    var rows by mutableStateOf<List<JSONObject>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    suspend fun fetch(method: String = "GET", more: Boolean = false) {
        if (busy) return
        val generation = page?.getLong("generation")
        val after = if (more) page?.optionalLong("nextAfter") ?: return else null
        val suffix = when {
            more -> "?generation=$generation&after=$after"
            method == "GET" -> ""
            generation != null -> "?generation=$generation"
            else -> return
        }
        busy = true
        error = null
        try {
            val response = request(method, "/api/v1/similarities/$id/discovery$suffix")
            currentCoroutineContext().ensureActive()
            require(response.getLong("fragmentId") == id && response.getLong("generation") >= 0)
            require(response.getString("status") in setOf("NOT_STARTED","PENDING","CANCELLED","FAILED","COMPLETE"))
            if (more) require(response.getLong("generation") == generation)
            val items = response.getJSONArray("items").objects()
            var last = after ?: 0L
            for (item in items) {
                val reference = item.getLong("fragmentId")
                require(reference != id && reference > last)
                last = reference
            }
            response.optionalLong("nextAfter")?.let { require(items.isNotEmpty() && it == last) }
            rows = if (more) rows + items else items
            page = response
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            if (failure is AuthApiFailure && failure.status in listOf(401,403,404,409)) {
                page = null
                rows = emptyList()
            }
            error = if (failure is AuthApiFailure && failure.status == 409) "扫描任务已更新，请刷新。" else failureMessage(failure)
        } finally { busy = false }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DiscoveryPanel(
    id: Long, request: suspend (String, String) -> JSONObject, close: () -> Unit, open: (Long) -> Unit,
    play: (VideoDestination) -> Unit = { open(it.fragmentId) }
) {
    val state = remember(id) { DiscoveryState(id, request) }
    val scope = rememberCoroutineScope()
    var comparing by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    comparing?.let { ref ->
        val title = state.rows.firstOrNull { it.getLong("fragmentId") == ref }?.optionalString("title")
        ComparisonPanel(id, ref, title, request, { comparing = null }, play)
        return
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(state, lifecycle) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (state.page == null && state.error == null) state.fetch()
            while (isActive) {
                delay(2500)
                if (state.page?.optString("status") == "PENDING" && state.error == null) state.fetch()
            }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(title = { Text("相似视频") }, navigationIcon = {
                TextButton(onClick = close, modifier = Modifier.testTag("discovery_close")) { Text("返回") }
            }, actions = {
                TextButton(enabled = !state.busy, onClick = { scope.launch { state.fetch() } },
                    modifier = Modifier.testTag("discovery_refresh")) { Text("刷新") }
            })
        }) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("discovery_list"),
                contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item {
                    Text("只比较你的收藏，不自动合并或删除。分数表示相似程度，不代表观点一致。",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                state.error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
                state.page?.let { page ->
                    val status = page.getString("status")
                    val running = status == "PENDING"
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(when (status) {
                                "PENDING" -> if (page.optInt("failures") > 0) "扫描暂时中断，等待重试" else "正在扫描收藏"
                                "CANCELLED" -> "已取消，保留已找到的结果"
                                "FAILED" -> "扫描失败，可重新分析"
                                "COMPLETE" -> if (state.rows.isEmpty()) "未找到相似视频" else "扫描完成"
                                else -> "尚未分析这条视频"
                            }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("discovery_status"))
                            if (status != "NOT_STARTED") {
                                Text("已检查 ${page.optLong("scanned")} 条 · 开始时 ${page.optLong("initialCount")} 条")
                                if (page.optLong("insufficient") > 0) Text("${page.optLong("insufficient")} 条证据不足，可在整理完成后重新扫描。")
                            }
                            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (state.error == null) OutlinedButton(enabled = !state.busy, onClick = {
                                scope.launch { state.fetch(if (running) "DELETE" else "POST") }
                            }, modifier = Modifier.testTag("discovery_action")) {
                                Text(when {
                                    running -> "取消扫描"
                                    status == "NOT_STARTED" -> "扫描我的收藏"
                                    else -> "重新扫描"
                                })
                            }
                        }
                    }
                    items(state.rows, key = { it.getLong("fragmentId") }) { row ->
                        val ref = row.getLong("fragmentId")
                        ElevatedCard(Modifier.fillMaxWidth().testTag("discovery_hit_$ref")) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(relationLabel(row.optString("relation")), color = MaterialTheme.colorScheme.primary)
                                Text(row.optionalString("title") ?: "未命名视频", style = MaterialTheme.typography.titleMedium)
                                row.optionalString("author")?.let { Text(it) }
                                scores(row).takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { comparing = ref }, modifier = Modifier.testTag("discovery_compare_$ref")) {
                                        Text("对比知识")
                                    }
                                    TextButton(onClick = { open(ref) }, modifier = Modifier.testTag("discovery_open_$ref")) {
                                        Text("查看原片")
                                    }
                                }
                            }
                        }
                    }
                    if (!running && page.optionalLong("nextAfter") != null) item {
                        TextButton(enabled = !state.busy, onClick = { scope.launch { state.fetch(more = true) } },
                            modifier = Modifier.testTag("discovery_more")) { Text("加载更多") }
                    }
                }
            }
        }
    }
}
