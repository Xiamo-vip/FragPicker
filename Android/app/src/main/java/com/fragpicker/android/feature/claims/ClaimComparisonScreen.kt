package com.fragpicker.android.feature.claims

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.network.timestamp
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun ClaimComparisonScreen(owner: Long, video: Long, request: suspend (String,String,JSONObject?) -> JSONObject,
    close: () -> Unit, play: (VideoDestination) -> Unit, create: (() -> Unit)? = null, initialRelation: Long? = null) {
    key(owner,video) { ClaimComparisonContent(owner,video,request,close,play,create,initialRelation) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ClaimComparisonContent(owner: Long, video: Long, request: suspend (String,String,JSONObject?) -> JSONObject,
    close: () -> Unit, play: (VideoDestination) -> Unit, create: (() -> Unit)?, initialRelation: Long?) {
    var saved by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedId by rememberSaveable { mutableStateOf(initialRelation) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var hidden by rememberSaveable { mutableStateOf(false) }
    var epoch by remember { mutableIntStateOf(0) }
    val state = remember(owner,video) { ClaimBrowserState(owner,video,request,{ saved },{ saved = it }) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun launchActive(block: suspend () -> Unit) { if(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) scope.launch { block() } }
    var editing by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<ClaimEditIntent?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var sequence by remember { mutableStateOf<ClaimRelation?>(null) }
    fun leave() {
        when {
            state.unresolved || state.writing -> leaving = true
            state.selected != null -> { state.back(); selectedId = null; editing = false; epoch++ }
            else -> close()
        }
    }
    BackHandler(onBack = ::leave)
    LaunchedEffect(state.error,state.notice,saved,state.selected?.id) {
        if(state.error != null || state.notice != null || saved != null || state.selected != null) listState.scrollToItem(0)
    }
    LaunchedEffect(state,filter,hidden,epoch,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                state.load(filter,hidden)
                selectedId?.let { if(state.selected == null && !state.unresolved) state.open(it) }
                awaitCancellation()
            } finally { state.paused() }
        }
    }
    if(leaving) AlertDialog(onDismissRequest = { leaving = false }, title = { Text("结束本地核对？") },
        text = { Text("服务器可能已保存修改。离开只放弃本地核对，不撤回服务器修改，也不会自动重试。") },
        confirmButton = { TextButton(enabled = !state.writing, onClick = { state.abandon(); leaving = false; close() }, modifier = Modifier.testTag("claims_abandon")) { Text("仅放弃本地核对并返回") } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text("继续核对") } })
    val selected = state.selected
    if(editing && selected != null && !state.unresolved) ClaimEditDialog(selected, { editing = false }) { kind, explanation, reviewed, invisible ->
        confirm = ClaimEditIntent(owner,video,selected.id,selected.revision,kind,explanation.trim(),reviewed,invisible)
    }
    confirm?.let { intent ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("确认修改关联观点") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${claimKinds.getValue(intent.kind)} · 基于版本 ${intent.revision}")
                Text(intent.explanation)
                Text(if(intent.reviewed) "标记为我已核对；不代表事实正确。" else "保留待核对状态。")
                Text(if(intent.hidden) "隐藏此关系；可在显示隐藏项中恢复。" else "显示此关系。")
            } },
            confirmButton = { TextButton(onClick = { confirm = null; editing = false; launchActive { state.submit(intent) } }, modifier = Modifier.testTag("claims_accept")) { Text("确认保存") } },
            dismissButton = { TextButton(onClick = { confirm = null }, modifier = Modifier.testTag("claims_cancel")) { Text("取消") } })
    }
    sequence?.let { row ->
        ClaimPairPlayback(row,request,{ sequence = null })
        return
    }
    Scaffold(topBar = { TopAppBar(title = { Text("关联观点") }, navigationIcon = {
        TextButton(onClick = ::leave, modifier = Modifier.testTag("claims_close")) { Text("返回") }
    }, actions = { TextButton(enabled = !state.busy && !state.writing && !state.unresolved, onClick = {
        launchActive { selected?.let { state.open(it.id) } ?: state.load(filter,hidden) }
    }, modifier = Modifier.testTag("claims_refresh")) { Text("刷新") } }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("claims_list"), state = listState,
            contentPadding = PaddingValues(start=20.dp,end=20.dp,top=12.dp,bottom=LocalNavigationInset.current+24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { Text("模型分析候选，不是事实裁决。请核对两侧原文、适用条件和时间；结果不穷尽知识库。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("claims_disclaimer")) }
            create?.let { start -> item { FilledTonalButton(onClick=start,enabled=!state.busy && !state.writing && !state.unresolved,
                modifier=Modifier.fillMaxWidth().testTag("claims_create")) { Text("选择视频，主动比较") } } }
            if(state.busy || state.writing) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            state.error?.let { error -> item {
                Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("claims_error"))
                if(state.page != null || selected != null) Text("数据尚未更新；上次读取内容仅供核对，回看与修改暂不可用。", modifier = Modifier.testTag("claims_offline"))
            } }
            state.notice?.let { message -> item { Text(message, modifier = Modifier.testTag("claims_notice")) } }
            if(state.unresolved) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("提交结果待核对，不会自动重试。", modifier = Modifier.testTag("claims_pending"))
                    state.pending?.let { intent ->
                        Text("${claimKinds.getValue(intent.kind)} · 原版本 ${intent.revision}\n${intent.explanation}")
                        TextButton(enabled = !state.busy && !state.writing, onClick = { launchActive { state.reconcile(); selectedId = state.selected?.id } }, modifier = Modifier.testTag("claims_reconcile")) { Text("读取服务器核对结果") }
                        if(state.retryAllowed) TextButton(onClick = { launchActive { state.submit(intent,true) } }, modifier = Modifier.testTag("claims_retry")) { Text("手动重试同一修改") }
                    } ?: Text("本地核对记录已失效，请仅结束本地核对；不会提交其中内容。")
                    TextButton(enabled = !state.writing, onClick = { leaving = true }, modifier = Modifier.testTag("claims_leave_pending")) { Text("仅放弃本地核对") }
                }
            }
            if(selected == null) {
                item { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = filter == null, enabled = !state.busy && !state.writing && !state.unresolved, onClick = { filter = null }, label = { Text("全部") }, modifier = Modifier.testTag("claims_filter_all"))
                    claimKinds.forEach { (code,label) -> FilterChip(selected = filter == code, enabled = !state.busy && !state.writing && !state.unresolved, onClick = { filter = code }, label = { Text(label) }, modifier = Modifier.testTag("claims_filter_$code")) }
                } }
                item { FilterChip(selected = hidden, enabled = !state.busy && !state.writing && !state.unresolved, onClick = { hidden = !hidden }, label = { Text("显示隐藏项") }, modifier = Modifier.testTag("claims_hidden")) }
                if(state.page?.automatic == false) item { Text("自动比较未开启；这里仅展示已保存的分析，不会调用模型或补算历史内容。", style = MaterialTheme.typography.bodySmall) }
                if(state.page?.items?.isEmpty() == true && state.error == null) item { Text("尚无已保存的比较结果。这不代表资料之间没有冲突，也不代表已经比较完成。", modifier = Modifier.testTag("claims_empty")) }
                items(state.page?.items.orEmpty(),key = { it.id }) { row ->
                    OutlinedCard(Modifier.fillMaxWidth().testTag("claims_row_${row.id}")) {
                        Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(claimKinds.getValue(row.kind),style = MaterialTheme.typography.titleMedium)
                            Text("${row.a.title}\n对照：${row.b.title}")
                            Text(if(row.current) "${if(row.modified) "用户修订" else "模型候选"} · ${if(row.reviewed) "我已核对" else "待核对"}" else "依据已变化 · 待重新核对", style = MaterialTheme.typography.labelMedium)
                            if(row.hidden) Text("已隐藏")
                            TextButton(enabled = state.fresh && !state.busy && !state.unresolved, onClick = { selectedId = row.id; launchActive { state.open(row.id) } }, modifier = Modifier.testTag("claims_open_${row.id}")) { Text("查看两侧原文与条件") }
                        }
                    }
                }
                if(state.page?.next != null) item { TextButton(enabled = !state.busy && !state.unresolved, onClick = { launchActive { state.load(filter,hidden,true) } }, modifier = Modifier.testTag("claims_more")) { Text("加载更多") } }
            } else {
                item { Text(claimKinds.getValue(selected.kind),style = MaterialTheme.typography.headlineSmall, modifier = Modifier.testTag("claims_kind"))
                    Text(if(selected.current) "输入版本与来源仍匹配" else "依据已变化；以下保留当时比较依据，不能当作最新结论。", modifier = Modifier.testTag("claims_basis_status")) }
                item { Text(if(selected.modified) "用户修订的分析" else "模型分析候选",style = MaterialTheme.typography.labelLarge)
                    SelectionContainer { Text(selected.explanation,modifier = Modifier.testTag("claims_explanation")) } }
                listOf(selected.a,selected.b).forEachIndexed { index,side -> item {
                    ClaimSideCard(side,index)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = state.fresh && selected.playable && !state.unresolved, onClick = { launchActive {
                            state.open(selected.id)
                            state.selected?.takeIf { state.fresh && it == selected && it.playable }?.let { play(side.target()) }
                        } }, modifier = Modifier.testTag("claims_play_$index")) { Text("回看${if(index==0) "甲" else "乙"}片段") }
                        TextButton(enabled = !state.unresolved, onClick = { play(VideoDestination(side.videoId)) }, modifier = Modifier.testTag("claims_video_$index")) { Text("查看完整视频") }
                    }
                } }
                item { TextButton(enabled = state.fresh && selected.playable && !state.unresolved, onClick = { sequence = selected }, modifier = Modifier.testTag("claims_sequence")) { Text("连续回看甲、乙片段") }
                    if(!selected.playable) Text("来源已变化、时长待核对或坐标超出播放器范围时，仅开放完整视频入口。",style = MaterialTheme.typography.bodySmall) }
                item { Text("${selected.model} · ${selected.algorithm}",style = MaterialTheme.typography.labelSmall)
                    if(selected.modified) {
                        Text("原模型候选：${claimKinds.getValue(selected.originalKind)}")
                        SelectionContainer { Text(selected.originalExplanation) }
                    }
                    TextButton(enabled = state.fresh && !state.busy && !state.unresolved, onClick = { editing = true }, modifier = Modifier.testTag("claims_edit")) { Text("修正、核对或隐藏") }
                }
            }
        }
    }
}

@Composable
internal fun ClaimSideCard(side: ClaimSide, index: Int) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${if(index==0) "甲" else "乙"} · ${side.title}",style = MaterialTheme.typography.titleMedium)
            Text("作者：${side.author ?: "未记录"} · ${if(side.words.sourceKind=="OCR") "画面原文" else "语音转写"}",style = MaterialTheme.typography.labelMedium)
            Text("原始位置 ${timestamp(side.start)}${if(side.end>side.start) " – ${timestamp(side.end)}" else "（时间点）"} · 观点版本 ${side.basisRevision}")
            Text(side.words.topic,style = MaterialTheme.typography.labelLarge)
            SelectionContainer { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("结论摘录：${side.words.conclusion}")
                Text("条件：${side.words.conditions.takeIf { it.isNotEmpty() }?.joinToString("；") ?: "原文未明确，不能假定相同"}",modifier = Modifier.testTag("claims_conditions_$index"))
                if(side.words.examples.isNotEmpty()) Text("案例：${side.words.examples.joinToString("；")}")
                Text(side.words.quote,modifier = Modifier.testTag("claims_quote_$index"))
                if(side.quote != side.words.quote) Text("本次引用：${side.quote}")
            } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ClaimEditDialog(row: ClaimRelation, close: () -> Unit, review: (String,String,Boolean,Boolean) -> Unit) {
    var kind by rememberSaveable(row.id,row.revision) { mutableStateOf(row.kind) }
    var explanation by rememberSaveable(row.id,row.revision) { mutableStateOf(row.explanation) }
    var reviewed by rememberSaveable(row.id,row.revision) { mutableStateOf(row.reviewed && row.current) }
    var hidden by rememberSaveable(row.id,row.revision) { mutableStateOf(row.hidden) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = { TopAppBar(title = { Text("核对关联观点") }, navigationIcon = { TextButton(onClick = close) { Text("返回") } }) }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("基于版本 ${row.revision}；修改不改变视频原文。请先核对两侧引文与条件。")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { claimKinds.forEach { (code,label) ->
                    FilterChip(selected = kind==code,onClick = { kind=code },label = { Text(label) },modifier = Modifier.testTag("claims_edit_$code"))
                } }
                OutlinedTextField(explanation,{ if(it.codePointCount(0,it.length)<=600) explanation=it },label = { Text("分析说明（非视频原文）") },minLines=3,
                    supportingText = { Text("${explanation.codePointCount(0,explanation.length)}/600") },modifier = Modifier.fillMaxWidth().testTag("claims_edit_explanation"))
                Row { Checkbox(reviewed,{ reviewed=it },enabled=row.current,modifier = Modifier.testTag("claims_edit_reviewed")); Text("我已核对；不代表事实正确") }
                if(!row.current) Text("依据已变化，暂不能标记已核对。")
                Row { Checkbox(hidden,{ hidden=it },modifier = Modifier.testTag("claims_edit_hidden")); Text("隐藏此关系（保留原始分析，可恢复）") }
                Button(enabled=explanation.isNotBlank() && !explanation.contains('\u0000'),onClick = { review(kind,explanation,reviewed,hidden) },modifier = Modifier.fillMaxWidth().testTag("claims_review")) { Text("检查修改") }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
