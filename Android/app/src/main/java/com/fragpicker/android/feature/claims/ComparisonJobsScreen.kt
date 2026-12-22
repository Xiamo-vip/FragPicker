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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.usage.display
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class ComparisonVideo(val id: Long, val title: String, val author: String?)
internal fun comparisonVideos(j: JSONObject): List<ComparisonVideo> = j.getJSONArray("items").objects().map {
    ComparisonVideo(it.compareLong("fragmentId"),it.getString("title").ifBlank { "未命名视频" },it.optionalString("author"))
}.also { rows -> require(rows.size <= 20 && rows.map { it.id }.distinct().size == rows.size) }

@Composable
internal fun ComparisonJobsRoute(api: JsonApi, seed: Long, close: () -> Unit, play: (VideoDestination) -> Unit) {
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl,seed) {
        val store=remember(api.userId,api.baseUrl) { ComparisonPendingStore(context,api.userId,api.baseUrl) }
        val transport=remember(api) { ComparisonJobsApi(api) }
        ComparisonJobsScreen(api.userId,seed,{ m,p,b,k -> if(p=="/api/v1/claims/compare/preview" || p.startsWith(COMPARE_JOBS)) transport.request(m,p,b,k) else api.request(m,p,b,k) },
            { q -> api.request("POST","/api/v1/fragments/search",JSONObject().put("query",q).put("limit",20)) },
            store::read,store::save,store::selected,store::receipt,close,play)
    }
}

private val taskLabels=mapOf("PENDING" to "等待处理","RUNNING" to "正在比较","BUDGET_WAIT" to "等待预算或报价确认",
    "SUCCEEDED" to "比较已完成","FAILED" to "处理失败","CANCELLED" to "已取消","UNKNOWN" to "调用结果未知，不会自动重试")

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable
internal fun ComparisonJobsScreen(owner: Long, seed: Long,
    request: suspend (String,String,JSONObject?,String?) -> JSONObject, search: suspend (String) -> JSONObject,
    readPending: () -> String?, writePending: (String?) -> Unit, readSelected: () -> Long?, receipt: (ComparisonTask) -> Unit,
    close: () -> Unit, play: (VideoDestination) -> Unit) {
    key(owner,seed) {
        var pending by remember { mutableStateOf(readPending()) }
        val state=remember(owner,seed) { ComparisonJobState(owner,request,{ pending },{ next -> writePending(next);pending=next },receipt) }
        var ids by rememberSaveable { mutableStateOf(arrayListOf(seed)) }
        var query by rememberSaveable { mutableStateOf("") }
        var choices by remember { mutableStateOf<List<ComparisonVideo>?>(null) }
        var searching by remember { mutableStateOf(false) }
        var localError by remember { mutableStateOf<String?>(null) }
        var create by remember { mutableStateOf<ComparisonCommand?>(null) }
        var retry by remember { mutableStateOf(false) }
        var control by remember { mutableStateOf<ComparisonControl?>(null) }
        var leaving by remember { mutableStateOf(false) }
        var relation by rememberSaveable { mutableStateOf<String?>(null) }
        val lifecycle=LocalLifecycleOwner.current.lifecycle
        val keyboard=LocalSoftwareKeyboardController.current
        val scope=rememberCoroutineScope();val actions=remember { mutableSetOf<Job>() };val list=rememberLazyListState()
        fun launch(block: suspend () -> Unit) {
            if(!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
            val job=scope.launch(start=CoroutineStart.LAZY) { try { localError=null;block() } catch(e: CancellationException){ throw e } catch(e: Exception){ localError=if(e is ComparisonJournalFailure) "本地核对记录保存失败，请检查存储空间；不会自动重试。" else failureMessage(e) } }
            actions+=job;job.invokeOnCompletion { actions-=job };job.start()
        }
        DisposableEffect(lifecycle,state) {
            val observer=LifecycleEventObserver { _,event -> if(event == Lifecycle.Event.ON_STOP) { actions.toList().forEach { it.cancel() };state.paused();create=null;control=null } }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer);actions.toList().forEach { it.cancel() };state.paused() }
        }
        LaunchedEffect(state,lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try { state.load();readSelected()?.let { state.open(it) }
                    while(isActive) { delay(2500);state.poll() }
                } finally { state.paused() }
            }
        }
        LaunchedEffect(state.error,state.notice,localError,pending,state.selected?.task?.id) {
            if(state.error != null || state.notice != null || localError != null || pending != null || state.selected != null) list.scrollToItem(0)
        }
        fun leave() { if(state.unresolved || state.writing) leaving=true else close() }
        BackHandler(onBack=::leave)
        val openedRelation=relation
        if(openedRelation != null) {
            val pair=openedRelation.split(':').map(String::toLong)
            ClaimComparisonScreen(owner,pair[0],{ m,p,b -> request(m,p,b,null) },{ relation=null },play,initialRelation=pair[1])
        } else {
        if(leaving) AlertDialog(onDismissRequest={ leaving=false },title={ Text("离开比较任务？") },
            text={ Text("服务器任务不会随页面关闭取消。待核对请求会保留，下次进入只读取，不自动重发。") },
            confirmButton={ TextButton(enabled=!state.writing,onClick={ leaving=false;close() },modifier=Modifier.testTag("compare_leave")) { Text("保留核对记录并返回") } },
            dismissButton={ TextButton(onClick={ leaving=false }) { Text("继续查看") } })
        create?.let { command -> AlertDialog(onDismissRequest={ create=null },title={ Text(if(retry) "手动重试原提交" else "确认创建比较任务") },
            text={ Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("视频：${command.videos.joinToString()}；仅比较预览选中的观点，不穷尽视频。")
                if(retry) Text("沿用原输入、报价指纹和同一UUID；已有任务则恢复同一任务，不创建新付费意图。") else state.preview?.let { PriceExplanation(it) }
                Text("最多一次模型调用尝试。取消、超时或未收到结果，也可能已经产生费用。")
            } },confirmButton={ TextButton(onClick={ create=null;launch { state.submit(command,retry) } },modifier=Modifier.testTag("compare_accept")) { Text("确认提交") } },
            dismissButton={ TextButton(onClick={ create=null },modifier=Modifier.testTag("compare_dismiss")) { Text("取消") } }) }
        control?.let { command -> AlertDialog(onDismissRequest={ control=null },title={ Text(if(command.action=="cancel") "确认取消任务" else "确认恢复任务") },
            text={ Text(if(command.action=="cancel") "基于任务版本 ${command.revision}。取消阻止后续发布，但不撤销已经发生的模型调用或费用。"
                else if(state.selected?.task?.call=="RESPONSE_SAVED") "仅用已保存响应重试本地发布，不重新调用模型。"
                else "使用刚读取的报价恢复未开始任务，实际调用仍需预算准入。${state.preview?.budget?.quote?.reserve?.display() ?: "未定价"}") },
            confirmButton={ TextButton(onClick={ control=null;launch { state.change(command) } },modifier=Modifier.testTag("compare_control_accept")) { Text("确认操作") } },
            dismissButton={ TextButton(onClick={ control=null }) { Text("返回") } }) }
        val enabled=!state.busy && !state.writing && !searching && !state.unresolved
        Scaffold(topBar={ TopAppBar(title={ Text("主动观点比较") },navigationIcon={ TextButton(onClick=::leave,modifier=Modifier.testTag("compare_back")) { Text("返回") } },
            actions={ TextButton(enabled=!state.busy && !state.writing,onClick={ launch { state.load();(state.selected?.task?.id ?: state.lastReceipt?.id ?: readSelected())?.let { state.open(it) } } },modifier=Modifier.testTag("compare_refresh")) { Text("刷新") } }) }) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("compare_list"),state=list,
                contentPadding=PaddingValues(start=20.dp,end=20.dp,top=16.dp,bottom=LocalNavigationInset.current+24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                item { Text("用原文比较观点，不替作者判定对错。先选片、看证据和费用，再决定是否提交。",style=MaterialTheme.typography.bodyMedium) }
                if(state.busy || state.writing || searching) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                (localError ?: state.error)?.let { e -> item { Text(e,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("compare_error"));Text("读取失败时，上次内容仅供查看；重新确认前请刷新。") } }
                state.notice?.let { n -> item { Text(n,modifier=Modifier.testTag("compare_notice")) } }
                state.selected?.let { d -> item { Text("任务 #${d.task.id} · ${taskLabels.getValue(d.task.state)}",style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("compare_summary")) } }
                if(state.unresolved) item {
                    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("上次提交结果待核对，不会自动重发。",modifier=Modifier.testTag("compare_pending"))
                        state.pendingCreate?.let { original -> Text("原选片：${original.videos.joinToString()}")
                            OutlinedButton(enabled=!state.busy && !state.writing,onClick={ retry=true;create=original },modifier=Modifier.testTag("compare_retry")) { Text("手动重试同一提交") } }
                        state.pendingControl?.let { OutlinedButton(enabled=!state.busy && !state.writing,onClick={ launch { state.reconcileControl() } },modifier=Modifier.testTag("compare_reconcile")) { Text("只读取服务器核对") } }
                        TextButton(enabled=!state.writing,onClick={ leaving=false;launch { state.abandon() } },modifier=Modifier.testTag("compare_abandon")) { Text("仅放弃本地核对，不撤销任务") }
                    }
                }
                item { Text("1 · 选择 2～4 条视频",style=MaterialTheme.typography.titleMedium)
                    Text("当前：${ids.size}/4；缺少有效结构化观点的视频会在预览中标出。")
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) { ids.forEach { id -> InputChip(selected=true,onClick={ if(enabled) { ids=ArrayList(ids.filterNot { it==id });state.invalidatePreview() } },enabled=enabled,label={ Text("视频 #$id · 移除") },modifier=Modifier.testTag("compare_selected_$id")) } }
                    OutlinedTextField(query,{ query=it.take(256);choices=null },enabled=enabled,label={ Text("搜索已保存视频") },singleLine=true,modifier=Modifier.fillMaxWidth().testTag("compare_query"))
                    OutlinedButton(enabled=enabled && query.isNotBlank(),onClick={ keyboard?.hide();val term=query.trim();launch { searching=true;choices=null;try { val result=comparisonVideos(search(term));currentCoroutineContext().ensureActive();choices=result } finally { searching=false } } },modifier=Modifier.testTag("compare_search")) { Text("搜索视频") }
                    choices?.let { Text("找到 ${it.size} 条视频；勾选后预览。",modifier=Modifier.testTag("compare_search_ready")) }
                }
                if(choices?.isEmpty()==true) item { Text("没有命中视频；可更换关键词。搜索不是全库观点已提取的保证。") }
                items(choices.orEmpty(),key={ "video_${it.id}" }) { video ->
                    ListItem(headlineContent={ Text(video.title) },supportingContent={ Text(video.author ?: "作者未提供") },trailingContent={
                        Checkbox(checked=video.id in ids,enabled=enabled && (video.id in ids || ids.size<4),onCheckedChange={ selected ->
                            ids=ArrayList(if(selected) (ids+video.id).distinct().sorted() else ids.filterNot { it==video.id });state.invalidatePreview()
                        },modifier=Modifier.testTag("compare_pick_${video.id}")) })
                }
                item { Button(enabled=enabled && ids.size in 2..4,onClick={ launch { state.preview(ids.sorted()) } },modifier=Modifier.fillMaxWidth().testTag("compare_preview")) { Text(if(state.previewFresh) "证据已预览，可刷新" else "2 · 预览证据与报价（不调用模型）") } }
                state.preview?.let { p ->
                    item { Text("本次选中的观点",style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("compare_evidence_title"));Text("每视频至多3条；从近期有效观点取样，并非全片理解。")
                        if(!p.enabled) Text("服务器尚未开启主动比较；已有任务和结果仍可读取。",modifier=Modifier.testTag("compare_disabled"))
                        if(p.unavailable.isNotEmpty()) Text("缺少有效观点：${p.unavailable.joinToString { "视频 #$it" }}；不会忽略这些视频或自动调用提取。",modifier=Modifier.testTag("compare_missing"))
                        PriceExplanation(p)
                    }
                    items(p.input.sources,key={ "preview_${it.id}" }) { source -> SourceWords(source) }
                    item { Button(enabled=enabled && state.previewFresh && p.canSubmit,onClick={ retry=false;create=state.confirmation() },modifier=Modifier.fillMaxWidth().testTag("compare_review")) { Text("3 · 核对并确认提交") }
                        if(!state.previewFresh) Text("预览已过期；请重新读取，不能沿用旧确认。") }
                }
                item { HorizontalDivider();Text("比较任务",style=MaterialTheme.typography.titleMedium) }
                if(state.page?.items?.isEmpty()==true) item { Text("还没有比较任务。预览和搜索不会创建任务。",modifier=Modifier.testTag("compare_empty")) }
                items(state.page?.items.orEmpty(),key={ "task_${it.id}" }) { task ->
                    OutlinedCard(onClick={ launch { state.open(task.id) } },enabled=!state.busy && !state.writing,modifier=Modifier.fillMaxWidth().testTag("compare_job_${task.id}")) {
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) { Text("任务 #${task.id} · ${taskLabels.getValue(task.state)}");Text("${task.videos.size}条视频 · ${task.created} UTC",style=MaterialTheme.typography.bodySmall) }
                    }
                }
                state.page?.next?.let { item { TextButton(enabled=!state.busy && !state.writing,onClick={ launch { state.load(true) } },modifier=Modifier.testTag("compare_more")) { Text("更多任务") } } }
                if(state.selected==null && state.lastReceipt!=null) item { Text("已确认任务 #${state.lastReceipt!!.id}，详情暂未更新。不会重建任务。")
                    TextButton(onClick={ launch { state.open(state.lastReceipt!!.id) } }) { Text("重新读取详情") } }
                state.selected?.let { d ->
                    item { HorizontalDivider();Text("任务 #${d.task.id}",style=MaterialTheme.typography.titleLarge);Text(taskLabels.getValue(d.task.state),modifier=Modifier.testTag("compare_status"))
                        Text("版本 ${d.task.revision} · ${d.task.algorithm}\n${d.task.model ?: "尚未准入模型"}",style=MaterialTheme.typography.bodySmall)
                        Text(if(d.task.charged) "调用已准入，可能已产生费用；具体用量请查看模型用量。" else "尚未准入模型调用。")
                        d.task.error?.let { Text("处理状态：$it") }
                        if(!d.current) Text("原始输入已变化；以下是当时快照，不作为当前有效证据。",modifier=Modifier.testTag("compare_stale"))
                        if(!state.detailFresh) Text("详情待刷新，控制及精确回看暂不可用。")
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled=state.control("cancel") != null,onClick={ control=state.control("cancel") },modifier=Modifier.testTag("compare_cancel")) { Text("取消此任务") }
                            if(d.task.resumable) {
                                if(d.task.call=="NOT_STARTED") TextButton(enabled=enabled,onClick={ ids=ArrayList(d.task.videos);launch { state.preview(d.task.videos) } },modifier=Modifier.testTag("compare_requote")) { Text("读取恢复报价") }
                                TextButton(enabled=state.control("resume",state.preview?.budget?.quote?.fingerprint ?: "0".repeat(64)) != null,onClick={ control=state.control("resume",state.preview?.budget?.quote?.fingerprint ?: "0".repeat(64)) },modifier=Modifier.testTag("compare_resume")) { Text(if(d.task.call=="RESPONSE_SAVED") "重试本地发布" else "确认恢复") }
                            }
                        }
                    }
                    if(d.report?.isEmpty()==true) item { Text("本次选中样本没有返回关系；不代表视频之间没有冲突。",modifier=Modifier.testTag("compare_no_relations")) }
                    items(d.report.orEmpty(),key={ "assessment_${it.a}_${it.b}" }) { pair ->
                        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text(claimKinds.getValue(pair.kind),style=MaterialTheme.typography.titleMedium);Text("模型分析候选：${pair.explanation}")
                            SelectionContainer { Text("甲：${pair.quoteA}\n\n乙：${pair.quoteB}") }
                            if(pair.disposition=="RETAINED_USER_CHOICE") Text("已保留你的关系修正或隐藏设置；本候选未覆盖它。")
                            TextButton(enabled=state.detailFresh,onClick={ val video=d.input.sources.single { it.id==pair.a }.video;relation="$video:${pair.relationId}" },modifier=Modifier.testTag("compare_relation_${pair.relationId}")) { Text("查看已保存关系与原片回放") }
                        } }
                    }
                    items(d.input.sources,key={ "input_${it.id}" }) { source -> Column {
                        SourceWords(source)
                        TextButton(onClick={ play(VideoDestination(source.video)) },modifier=Modifier.testTag("compare_video_${source.id}")) { Text("查看完整视频") }
                    } }
                }
            }
        }
    }
    }
}

@Composable private fun PriceExplanation(p: ComparisonPreview) {
    val b=p.budget;val q=b.quote
    Text("模型：${q.model}\n${if(q.priced) "每次预留上限 ${q.reserve!!.display()} ${q.currency}（估算）" else "当前未定价，不代表免费"}")
    Text(if(b.policy.enabled) "共享预算：每日${b.policy.calls}次；今日已准入${b.admitted}次。金额上限${b.policy.cost?.display() ?: "未设置"} ${b.policy.currency}。" else "每日共享预算尚未开启；本次确认仍可能产生费用。")
    if(b.policy.blocked) Text("存在超限待核对记录，后续调用会等待预算处理。")
    Text("预览不是预算准入成功；供应商账单可能与估算不同。",style=MaterialTheme.typography.bodySmall)
}
@Composable private fun SourceWords(source: ComparisonSource) {
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(source.title,style=MaterialTheme.typography.titleSmall);Text("${source.author ?: "作者未提供"} · ${timestamp(source.start)}–${timestamp(source.end)} · ${source.words.sourceKind}",style=MaterialTheme.typography.bodySmall)
        Text(source.words.topic);Text("结论摘录：${source.words.conclusion}")
        Text("条件：${source.words.conditions.takeIf { it.isNotEmpty() }?.joinToString("；") ?: "原文未明确，不能假定相同"}")
        Text("案例：${source.words.examples.takeIf { it.isNotEmpty() }?.joinToString("；") ?: "原文未明确"}")
        SelectionContainer { Text(source.words.quote) }
    }
}
