package com.fragpicker.android.feature.backfill

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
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
import java.time.*
import java.util.UUID

@Composable
internal fun BatchCenter(owner: Long, request: suspend (String,String,JSONObject?,String?) -> JSONObject,
    close: () -> Unit, openVideo: (Long) -> Unit) {
    key(owner) { BatchContent(owner,request,close,openVideo) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun BatchContent(owner: Long, request: suspend (String,String,JSONObject?,String?) -> JSONObject,
    close: () -> Unit, openVideo: (Long) -> Unit) {
    val send by rememberUpdatedState(request)
    val history = remember { BatchHistory() }
    var selected by rememberSaveable(owner, stateSaver = Saver<Long,List<Long>>(
        save = { listOf(owner,it) }, restore = { if(it[0] == owner) it[1] else 0L })) { mutableStateOf(0L) }
    var pending by rememberSaveable(owner, stateSaver = Saver<String?,List<String>>(
        save = { listOf(owner.toString(),it.orEmpty()) }, restore = { if(it[0] == owner.toString()) it[1].takeIf(String::isNotEmpty) else null })) { mutableStateOf<String?>(null) }
    var rejected by rememberSaveable { mutableStateOf(false) }
    val today = remember { LocalDate.now(ZoneId.of("Asia/Shanghai")) }
    var from by rememberSaveable { mutableStateOf(today.minusDays(29).toString()) }
    var to by rememberSaveable { mutableStateOf(today.toString()) }
    var calendar by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<BatchOperation?>(null) }
    var leaveWarning by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var epoch by remember { mutableIntStateOf(0) }
    val detailRows = remember(selected) { BatchItems() }
    var detail by remember(selected) { mutableStateOf(history.rows.find { it.id == selected }) }
    val list = key(selected) { rememberLazyListState() }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentBusy by rememberUpdatedState(busy)
    val locked = busy || pending != null
    fun backNow() { if(selected != 0L) { selected = 0; notice = null; error = null } else close() }
    fun back() { if(locked) leaveWarning = true else backNow() }
    BackHandler { back() }
    fun refresh() {
        if(selected == 0L) history.reset() else detailRows.reset()
        epoch++
    }
    suspend fun batch(id: Long): IndexBatch {
        val value = IndexBatch.read(send("GET","$INDEX_BATCHES/$id",null,null))
        require(value.id == id); history.merge(value); return value
    }
    suspend fun historyPage(after: Long) { history.page(send("GET","$INDEX_BATCHES?after=$after&limit=20",null,null),after) }
    suspend fun itemPage(id: Long, after: Int, advance: Boolean = true) {
        detailRows.page(send("GET","$INDEX_BATCHES/$id/items?after=$after&limit=20",null,null),after,advance)
    }
    fun failed(e: Exception) {
        error = when((e as? AuthApiFailure)?.code) {
            "BATCH_RANGE_TOO_LARGE" -> "范围超过1000条，请缩小日期范围后重新生成预览。"
            "BATCH_ALREADY_ACTIVE" -> "已有运行或暂停的批次，请先处理该批次，再重新确认。"
            "BATCH_PREVIEW_EXPIRED" -> "预览已过期，请新建预览。"
            "BATCH_CHANGED" -> "批次状态已变化，请刷新后按最新状态重新确认。"
            else -> failureMessage(e)
        }
    }
    fun submit(op: BatchOperation) {
        if(busy) return
        pending = op.json(); rejected = false; busy = true
        scope.launch {
            try {
                val b = IndexBatch.read(send("POST",op.path,op.body(),op.key.takeIf(String::isNotEmpty)))
                require(op.action == "preview" && b.from == op.from && b.to == op.to || op.action != "preview" && b.id == op.id)
                history.merge(b)
                if(selected == b.id) detail = b
                if(op.action == "preview") selected = b.id
                pending = null; error = null
                notice = when {
                    op.action != "preview" -> "操作已确认；已有知识仍可访问。"
                    b.state == "DRAFT" -> "预览已生成，尚未开始处理。"
                    else -> "已找回原批次：${batchLabel(b.state)}，没有另建批次。"
                }
                epoch++
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                rejected = e is AuthApiFailure && e.status in setOf(400,401,403,404,409)
                failed(e)
            } finally { busy = false }
        }
    }
    fun more() {
        if(loading) return
        val id = selected
        loading = true
        scope.launch {
            try { if(id == 0L) historyPage(history.cursor) else itemPage(id,detailRows.cursor); if(selected == id && pending == null) error = null }
            catch(e: CancellationException) { throw e }
            catch(e: Exception) { if(selected == id) failed(e) }
            finally { if(selected == id) loading = false }
        }
    }
    LaunchedEffect(owner,selected,epoch) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            loading = true
            try {
                if(selected == 0L) historyPage(0) else { detail = batch(selected); itemPage(selected,0,advance=!detailRows.loaded) }
                if(pending == null) error = null
            } catch(e: CancellationException) { throw e }
            catch(e: Exception) {
                if(selected > 0 && e is AuthApiFailure && e.status == 404) { detail = null; detailRows.reset() }
                failed(e)
            } finally { loading = false }
            var rotation = 0
            while(true) {
                delay(5_000)
                if(currentBusy || loading) continue
                try {
                    if(selected == 0L) {
                        val watch = history.rows.filter { it.watch }
                        if(watch.isNotEmpty()) {
                            for(i in 0 until minOf(5,watch.size)) {
                                val id = watch[(rotation+i)%watch.size].id
                                try { batch(id) } catch(e: AuthApiFailure) { if(e.status == 404) history.remove(id) else throw e }
                            }
                            rotation = (rotation + minOf(5,watch.size)) % watch.size
                        }
                        if(history.loaded && !history.more) historyPage(history.cursor)
                    } else {
                        detail = batch(selected)
                        val pages = ((detailRows.cursor + 19)/20).coerceAtLeast(1)
                        val visible = list.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Int }.firstOrNull()
                        val after = if(rotation % 2 == 0 && visible != null) ((visible-1)/20)*20 else ((rotation/2)%pages)*20
                        itemPage(selected,after,advance=!detailRows.loaded)
                        rotation = (rotation+1)%(pages*2)
                    }
                    if(pending == null) error = null
                } catch(e: CancellationException) { throw e }
                catch(e: Exception) {
                    if(selected > 0 && e is AuthApiFailure && e.status == 404) { detail = null; detailRows.reset() }
                    failed(e)
                }
            }
        }
    }
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, topBar = {
        TopAppBar(title = { Text(if(selected == 0L) "历史分批升级" else "升级批次 #$selected") }, navigationIcon = {
            TextButton(onClick = ::back, modifier = Modifier.testTag("batch_back")) { Text("返回") }
        }, actions = { TextButton(onClick = ::refresh, enabled = !busy && !loading, modifier = Modifier.testTag("batch_refresh")) { Text("刷新") } })
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("batch_list"),state=list,
            contentPadding=PaddingValues(start=20.dp,end=20.dp,top=16.dp,bottom=24.dp+LocalNavigationInset.current),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            item {
                Text("本地 BGE 索引 · 无新增付费调用",style=MaterialTheme.typography.titleMedium)
                Text("重新整理已有原文和已完成 OCR；旧知识保留至新版成功。日期包含起止日，最多1000条，不重新转写。专题及其他升级类型尚未开放。")
            }
            if(loading) item { LinearProgressIndicator(Modifier.fillMaxWidth().testTag("batch_loading")) }
            error?.let { item { Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("batch_error")) } }
            notice?.let { item { Text(it,Modifier.testTag("batch_notice")) } }
            pending?.let { raw -> item {
                OutlinedCard { Column(Modifier.padding(16.dp)) {
                    Text(if(busy) "正在确认操作结果…" else if(rejected) "旧操作已被拒绝，请放弃重试、刷新后重新确认。"
                        else "上次操作结果待确认。重试保留原请求；页面重建不会自动提交。")
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick={submit(BatchOperation.read(raw))},enabled=!busy && !rejected,modifier=Modifier.testTag("batch_repeat")) { Text("重试原操作") }
                        TextButton(onClick={pending=null;rejected=false;error=null;refresh()},enabled=!busy,modifier=Modifier.testTag("batch_discard")) { Text("放弃重试并刷新") }
                    }
                } }
            } }
            if(selected == 0L) {
                item { ElevatedCard { Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("选择收藏日期",style=MaterialTheme.typography.titleMedium)
                    OutlinedTextField(from,{from=it},singleLine=true,label={Text("开始日期 YYYY-MM-DD")},enabled=!locked,modifier=Modifier.fillMaxWidth().testTag("batch_from"))
                    OutlinedTextField(to,{to=it},singleLine=true,label={Text("结束日期 YYYY-MM-DD")},enabled=!locked,modifier=Modifier.fillMaxWidth().testTag("batch_to"))
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick={calendar=true},enabled=!locked,modifier=Modifier.testTag("batch_calendar")) { Text("日历选择") }
                        for(days in listOf(7L,30L)) TextButton(onClick={from=today.minusDays(days-1).toString();to=today.toString()},enabled=!locked) { Text("最近${days}天") }
                    }
                    Button(onClick={
                        try { dateRange(from,to);submit(BatchOperation("preview",from=from,to=to,key=UUID.randomUUID().toString())) }
                        catch(e: IllegalArgumentException) { error="请输入有效日期（YYYY-MM-DD），开始日期不得晚于结束日期。" }
                        catch(e: java.time.format.DateTimeParseException) { error="日期不存在，请检查年月日。" }
                    },enabled=!locked,modifier=Modifier.testTag("batch_preview")) { Text("生成预览（不开始处理）") }
                    Text("确认前不会安排索引。旧预览不会自动开始，可在详情取消。",style=MaterialTheme.typography.bodySmall)
                } } }
                item { Text("历史批次 · 按创建顺序分页",style=MaterialTheme.typography.titleMedium) }
                if(history.loaded && history.rows.isEmpty()) item { Text("暂无批次，请先选择日期生成预览。",Modifier.testTag("batch_empty")) }
                items(history.rows,key={it.id}) { b -> ElevatedCard(Modifier.fillMaxWidth().testTag("batch_row_${b.id}")) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("${b.from} 至 ${b.to}")
                        Text("#${b.id} · ${batchLabel(b.state)}${if(b.expired) " · 预览已过期" else ""}")
                        Text(b.summary,style=MaterialTheme.typography.bodySmall)
                        b.error?.let { Text("后台等待检查：$it",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
                        TextButton(onClick={selected=b.id;notice=null;error=null},enabled=!locked,modifier=Modifier.testTag("batch_view_${b.id}")) { Text("查看清单与进度") }
                    }
                } }
                if(history.more) item { OutlinedButton(onClick=::more,enabled=!loading,modifier=Modifier.testTag("batch_more")) { Text("加载更多批次") } }
            } else detail?.let { b ->
                item { ElevatedCard { Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("${b.from} 至 ${b.to}",style=MaterialTheme.typography.titleMedium)
                    Text(batchLabel(b.state),Modifier.testTag("batch_state")); Text(b.summary)
                    if(b.state == "DRAFT") Text(if(b.expired) "预览已过期，请返回新建。" else "预览有效至 ${beijingTime(b.expiresAt)}；新增收藏不会加入本清单。")
                    Text(if(b.duration == null) "暂无耗时基准，不估算完成时间。" else "服务端基准估计：${b.duration} 秒，仅供参考。")
                    if(b.error != null) Text("批次错误：${b.error}",color=MaterialTheme.colorScheme.error)
                    if(b.error != null && b.nextCheck != null) Text("下次调度检查：${beijingTime(b.nextCheck)}")
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        val actions=when(b.state) {
                            "DRAFT" -> listOf("confirm" to "确认开始升级","cancel" to "取消预览")
                            "PENDING","RUNNING" -> listOf("pause" to "暂停批次","cancel" to "取消剩余任务")
                            "PAUSED" -> listOf("resume" to "恢复批次","cancel" to "取消剩余任务")
                            else -> emptyList()
                        }
                        for((action,title) in actions) TextButton(onClick={confirm=BatchOperation(action,b.id,b.state,b.revision)},
                            enabled=!locked && !(action == "confirm" && b.expired),modifier=Modifier.testTag("batch_$action")) { Text(title) }
                    }
                } } }
                item { Text("固定资料清单 · 成功项不会在本批次重试时重复处理",style=MaterialTheme.typography.titleSmall) }
                if(detailRows.loaded && detailRows.rows.isEmpty()) item { Text("此日期范围没有资料。",Modifier.testTag("batch_items_empty")) }
                items(detailRows.rows,key={it.ordinal}) { item -> OutlinedCard(Modifier.fillMaxWidth().testTag("batch_item_${item.ordinal}")) {
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text("${item.ordinal}. ${if(item.video == null) "资料已删除" else item.title ?: "资料 #${item.video}"}")
                        Text("${itemLabel(item.state)} · 手动重试 ${item.attempt} 次")
                        item.reason?.let { Text("原因：$it",style=MaterialTheme.typography.bodySmall) }
                        item.task?.let { Text("子任务 #$it",style=MaterialTheme.typography.bodySmall) }
                        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick={item.video?.let(openVideo)},enabled=!locked && item.video != null,modifier=Modifier.testTag("batch_source_${item.ordinal}")) { Text("查看原视频") }
                            if(item.state in setOf("FAILED","SKIPPED") && b.canRetry && item.video != null)
                                TextButton(onClick={confirm=BatchOperation("retry",b.id,b.state,b.revision,item.ordinal)},enabled=!locked,
                                    modifier=Modifier.testTag("batch_retry_${item.ordinal}")) { Text("仅重试此项") }
                        }
                    }
                } }
                if(detailRows.more) item { OutlinedButton(onClick=::more,enabled=!loading,modifier=Modifier.testTag("batch_items_more")) { Text("加载更多资料") } }
            }
        }
    }
    confirm?.let { op -> AlertDialog(onDismissRequest={confirm=null},title={Text("确认批次操作？")},text={Text(when(op.action) {
        "confirm" -> "将按固定清单升级 ${detail?.queued ?: 0} 条资料；跳过 ${detail?.skipped ?: 0} 条。无新增付费调用，旧知识保持可用。"
        "pause" -> "暂停批次及它持有的当前子任务；已有知识不受影响。"
        "resume" -> "恢复此批次及它持有的暂停子任务，继续处理剩余清单。"
        "retry" -> "只重新排队第 ${op.ordinal} 项，成功项不重复处理。"
        else -> "停止本批次当前项并取消剩余排队项；已成功的知识保留。独立任务不受影响。"
    })},confirmButton={TextButton(onClick={confirm=null;submit(op)},modifier=Modifier.testTag("batch_accept")) { Text("确认") }},
        dismissButton={TextButton(onClick={confirm=null}) { Text("暂不操作") }}) }
    if(leaveWarning) AlertDialog(onDismissRequest={leaveWarning=false},title={Text("操作结果尚待确认")},
        text={Text("离开不会取消服务器批次。留在此页可重试原请求；离开后请刷新实际状态。")},
        confirmButton={TextButton(onClick={leaveWarning=false;backNow()}) { Text("离开并稍后查看") }},
        dismissButton={TextButton(onClick={leaveWarning=false}) { Text("留在此页") }})
    if(calendar) {
        val parsed=runCatching { dateRange(from,to) }.getOrDefault(today.minusDays(29) to today)
        fun millis(day: LocalDate)=day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val dates=rememberDateRangePickerState(initialSelectedStartDateMillis=millis(parsed.first),initialSelectedEndDateMillis=millis(parsed.second))
        DatePickerDialog(onDismissRequest={calendar=false},confirmButton={TextButton(onClick={
            from=Instant.ofEpochMilli(dates.selectedStartDateMillis!!).atZone(ZoneOffset.UTC).toLocalDate().toString()
            to=Instant.ofEpochMilli(dates.selectedEndDateMillis!!).atZone(ZoneOffset.UTC).toLocalDate().toString();calendar=false
        },enabled=dates.selectedStartDateMillis != null && dates.selectedEndDateMillis != null,modifier=Modifier.testTag("batch_calendar_accept")) { Text("选择此范围") }},
            dismissButton={TextButton(onClick={calendar=false}) { Text("取消") }}) {
            DateRangePicker(dates,modifier=Modifier.height(480.dp).testTag("batch_date_picker"),title={Text("选择收藏日期")})
        }
    }
}
