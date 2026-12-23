package com.fragpicker.android.feature.backfill

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.core.ui.LocalNavigationInset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

@Composable
internal fun BackfillCenter(ownerId: Long,
    request: suspend (String, String, JSONObject?, String?) -> JSONObject,
    close: () -> Unit, openVideo: (Long) -> Unit,
    targetVideo: Long? = null, targetTitle: String? = null) {
    key(ownerId, targetVideo) {
        var batches by rememberSaveable { mutableStateOf(false) }
        var frames by rememberSaveable { mutableStateOf(false) }
        if (frames) BackfillContent(ownerId, request, { frames = false }, openVideo, targetVideo, targetTitle, null, UpgradeKind.FRAME)
        else if (batches) BatchCenter(ownerId, request, { batches = false }, openVideo)
        else BackfillContent(ownerId, request, close, openVideo, targetVideo, targetTitle,
            if (targetVideo == null) { { batches = true } } else null, openFrames = { frames = true })
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BackfillContent(ownerId: Long,
    request: suspend (String, String, JSONObject?, String?) -> JSONObject,
    close: () -> Unit, openVideo: (Long) -> Unit, targetVideo: Long?, targetTitle: String?, openBatches: (() -> Unit)?,
    kind: UpgradeKind = UpgradeKind.INDEX, openFrames: (() -> Unit)? = null) {
    val prefix = kind.tag
    val endpoint = kind.path
    val frameMode = kind == UpgradeKind.FRAME
    // Account is part of every remembered state boundary, including restored write intent.
    val data = remember(ownerId, kind) { IndexTaskList(kind) }
    val send by rememberUpdatedState(request)
    var pending by rememberSaveable(ownerId, targetVideo, kind, stateSaver = Saver<String?, List<String>>(
        save = { listOf(ownerId.toString(), targetVideo?.toString().orEmpty(), kind.name, it.orEmpty()) },
        restore = { saved ->
            val raw = if (saved.size == 4 && saved[2] == kind.name) saved[3]
                else if (saved.size == 3 && kind == UpgradeKind.INDEX) saved[2] else ""
            if (saved.getOrNull(0) == ownerId.toString() && saved.getOrNull(1) == targetVideo?.toString().orEmpty())
                raw.takeIf { it.isNotEmpty() && runCatching { IndexOperation.read(it).kind == kind }.getOrDefault(false) } else null
        }
    )) { mutableStateOf<String?>(null) }
    var conflict by rememberSaveable(ownerId, targetVideo) { mutableStateOf(false) }
    var confirm by remember(ownerId) { mutableStateOf<IndexOperation?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var busy by remember(ownerId) { mutableStateOf(false) }
    var loading by remember(ownerId) { mutableStateOf(false) }
    var error by remember(ownerId) { mutableStateOf<String?>(null) }
    var notice by remember(ownerId) { mutableStateOf<String?>(null) }
    var listEpoch by remember(ownerId) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentBusy by rememberUpdatedState(busy)
    fun leave() { if (pending != null || busy) leaving = true else close() }
    BackHandler { leave() }
    suspend fun loadPage(after: Long) {
        if (loading) return
        loading = true
        try {
            data.page(send("GET", "$endpoint?after=$after&limit=20", null, null), after)
            if (pending == null) error = null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = failureMessage(e) }
        finally { loading = false }
    }
    fun submit(op: IndexOperation) {
        if (busy || op.kind != kind) return
        pending = op.json() // Saved before the first byte is sent; retries keep the same key/revision.
        conflict = false
        busy = true
        scope.launch {
            try {
                val task = IndexTask.read(send("POST", op.path, op.body(), op.key.takeIf { it.isNotEmpty() }), kind)
                require(task.video == op.video && (op.action == "create" || task.id == op.task))
                data.merge(task)
                pending = null
                notice = "操作已确认；后台处理不会中断已有知识访问。"
                error = null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                conflict = e is AuthApiFailure && e.status in setOf(400, 401, 403, 404, 409)
                error = if (e is AuthApiFailure && e.status == 409)
                    "任务或资料状态已变化，请刷新后重新确认，不会自动重发。"
                else failureMessage(e)
            } finally { busy = false }
        }
    }
    LaunchedEffect(ownerId, kind, listEpoch) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            loadPage(0)
            var rotation = 0
            while (true) {
                delay(5_000)
                if (currentBusy || loading) continue
                val active = data.rows.filter { it.active }
                // Bound each pass, rotating over all loaded active tasks, including paused tasks.
                val batch = if (active.isEmpty()) emptyList() else
                    (0 until minOf(10, active.size)).map { active[(rotation + it) % active.size] }
                rotation = if (active.isEmpty()) 0 else (rotation + batch.size) % active.size
                try {
                    for (task in batch) {
                        try {
                            val latest = IndexTask.read(send("GET", "$endpoint/${task.id}", null, null), kind)
                            require(latest.id == task.id && latest.video == task.video)
                            data.merge(latest)
                        } catch (e: AuthApiFailure) {
                            if (e.status == 404) data.remove(task.id) else throw e
                        }
                    }
                    if (data.loaded && !data.more) loadPage(data.cursor)
                    else if (pending == null) error = null
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = failureMessage(e) }
            }
        }
    }
    val locked = busy || pending != null
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, topBar = {
        TopAppBar(title = { Text(if (frameMode) "画面知识升级" else "知识库升级中心") }, navigationIcon = {
            TextButton(onClick = ::leave, modifier = Modifier.testTag("${prefix}_close")) { Text("返回") }
        }, actions = {
            TextButton(onClick = { data.reset(); listEpoch++ }, enabled = !busy && !loading,
                modifier = Modifier.testTag("${prefix}_refresh")) { Text("刷新") }
        })
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("${prefix}_list"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp,
                bottom = 24.dp + LocalNavigationInset.current), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(if (frameMode) "补齐关键帧图文向量" else "本地知识索引升级", style = MaterialTheme.typography.titleLarge)
                Text(if (frameMode) "复用已保存的关键帧，由本地 CPU 模型补齐画面搜索向量。不重新投喂、转写或 OCR，不启用新增云端 AI；原视频和笔记保留。"
                    else "重新整理已保存的原文和已完成的 OCR，使用本地 BGE。不重新转写，不新增付费增强；旧知识保留至新版索引成功。")
                Text(if (frameMode) "需要服务端开启本地语义模型及历史帧工作线程。仅处理已保存截图；已完成向量复用，处理帧数不代表新增知识量。"
                    else "任务按创建顺序分页；画面更新也可能产生自动任务。日期范围升级见批次入口，专题升级尚未开放。",
                    style = MaterialTheme.typography.bodySmall)
                openFrames?.let { open -> OutlinedButton(onClick = open, enabled = !locked,
                    modifier = Modifier.testTag("backfill_frames")) { Text("升级画面搜索") } }
                openBatches?.let { open -> OutlinedButton(onClick=open,enabled=!locked,
                    modifier=Modifier.testTag("${prefix}_batches")) { Text("按日期分批升级") } }
            }
            targetVideo?.let { video -> item {
                ElevatedCard { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(targetTitle?.takeIf { it.isNotBlank() } ?: "资料 #$video")
                    Button(onClick = { confirm = IndexOperation("create", video, key = UUID.randomUUID().toString(), kind = kind) },
                        enabled = !locked && data.rows.none { it.video == video && it.active },
                        modifier = Modifier.testTag("${prefix}_create")) { Text(if (frameMode) "补齐此视频画面向量" else "升级此视频索引") }
                } }
            } }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth().testTag("${prefix}_loading")) }
            error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("${prefix}_error")) } }
            notice?.let { item { Text(it, modifier = Modifier.testTag("${prefix}_notice")) } }
            pending?.let { raw -> item {
                OutlinedCard { Column(Modifier.padding(16.dp)) {
                    Text(if (busy) "正在确认操作结果…" else if (conflict) "请放弃旧操作并刷新，再按最新状态确认。"
                        else "上次操作结果待确认。重试沿用同一请求，不会自动提交。")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { submit(IndexOperation.read(raw)) }, enabled = !busy && !conflict,
                            modifier = Modifier.testTag("${prefix}_retry")) { Text("重试原操作") }
                        TextButton(onClick = { pending = null; conflict = false; error = null; data.reset(); listEpoch++ }, enabled = !busy,
                            modifier = Modifier.testTag("${prefix}_discard")) { Text("放弃重试并刷新") }
                    }
                } }
            } }
            if (data.loaded && data.rows.isEmpty()) item { Text("暂无升级任务。从已完成的视频详情选择升级。", Modifier.testTag("${prefix}_empty")) }
            items(data.rows, key = { it.id }) { task ->
                ElevatedCard(Modifier.fillMaxWidth().testTag("${prefix}_task_${task.id}")) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("资料 #${task.video} · 任务 #${task.id}", style = MaterialTheme.typography.titleMedium)
                        val label = when (task.state) {
                            "PENDING" -> "等待处理"; "RUNNING" -> if (task.total == 0) "正在准备索引" else "正在重建"
                            "PAUSED" -> "已暂停"; "SUCCEEDED" -> "索引已更新"; "FAILED" -> "升级失败，旧知识保留"
                            else -> "已取消，旧知识保留"
                        }
                        Text("${if (frameMode) "画面搜索" else if (task.origin == "VISUAL") "画面更新" else "手动升级"} · $label")
                        if (task.total > 0) Text(if (frameMode) "已处理 ${task.done} / ${task.total} 张关键帧" else "已处理 ${task.done} / ${task.total} 个片段")
                        task.error?.let { Text("错误代码：$it", color = MaterialTheme.colorScheme.error) }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { openVideo(task.video) }, enabled = !locked,
                                modifier = Modifier.testTag("${prefix}_open_${task.id}")) { Text("查看原视频") }
                            val actions = when (task.state) {
                                "PENDING", "RUNNING" -> listOf("pause" to "暂停", "cancel" to "取消")
                                "PAUSED" -> listOf("resume" to "恢复", "cancel" to "取消")
                                "FAILED" -> if (frameMode) listOf("retry" to "重试剩余帧", "cancel" to "取消") else listOf("create" to "重新升级")
                                "CANCELLED" -> listOf("create" to "重新升级")
                                else -> emptyList()
                            }
                            for ((action, title) in actions) TextButton(onClick = {
                                confirm = IndexOperation(action, task.video, task.id, task.state, task.revision,
                                    if (action == "create") UUID.randomUUID().toString() else "", kind,
                                    if (action == "create") null else task.controlRevision)
                            }, enabled = !locked && (action !in setOf("create", "retry") || data.rows.none { it.video == task.video && it.active }),
                                modifier = Modifier.testTag("${prefix}_${action}_${task.id}")) { Text(title) }
                        }
                    }
                }
            }
            if (data.more) item {
                OutlinedButton(onClick = { scope.launch { loadPage(data.cursor) } }, enabled = !loading,
                    modifier = Modifier.testTag("${prefix}_more")) { Text("加载更多任务") }
            }
        }
    }
    confirm?.let { op -> AlertDialog(onDismissRequest = { confirm = null }, title = { Text(if (frameMode) "确认画面升级操作？" else "确认索引操作？") },
        text = { Text(when (op.action) {
            "create" -> if (frameMode) "将为资料 #${op.video} 的已保存截图排队补齐图文向量，使用本地 CPU，保留原文与 OCR。再次升级会复用已完成向量。"
                else "将为资料 #${op.video} 排队进行本地索引升级，不调用新增付费服务。"
            "retry" -> "从已保存的进度重试剩余关键帧，不重新投喂视频。"
            "pause" -> "暂停此任务；已保存的知识仍可访问。"
            "resume" -> "恢复此任务，继续在后台升级。"
            else -> "取消剩余索引处理，保留原有知识。正在完成的任务可能已先结束，请以刷新结果为准。"
        }) }, confirmButton = { TextButton(onClick = { confirm = null; submit(op) },
            modifier = Modifier.testTag("${prefix}_confirm")) { Text("确认") } },
        dismissButton = { TextButton(onClick = { confirm = null }) { Text("暂不操作") } }) }
    if (leaving) AlertDialog(onDismissRequest = { leaving = false }, title = { Text("操作结果尚待确认") },
        text = { Text("离开不会取消服务器任务。返回后请刷新任务状态；留在此页可沿用原请求确认结果。") },
        confirmButton = { TextButton(onClick = { leaving = false; close() }) { Text("离开并稍后查看") } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("留在此页") } })
}
