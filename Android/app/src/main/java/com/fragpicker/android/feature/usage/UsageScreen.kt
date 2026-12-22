package com.fragpicker.android.feature.usage

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.ui.LocalNavigationInset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

private data class UsageSnapshot(val budget: UsageBudget, val from: LocalDate, val to: LocalDate,
    val days: List<UsageDay>, val records: List<UsageRecord>, val next: Long?)

@Composable
internal fun UsageScreen(owner: Long, request: suspend (String, String, JSONObject?) -> JSONObject, close: () -> Unit) {
    key(owner) { UsageContent(owner, request, close) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun UsageContent(owner: Long, request: suspend (String, String, JSONObject?) -> JSONObject, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current
    var snapshot by remember { mutableStateOf<UsageSnapshot?>(null) }
    var fresh by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var paging by remember { mutableStateOf(false) }
    var days by rememberSaveable { mutableIntStateOf(7) }
    var epoch by remember { mutableIntStateOf(0) }
    var readError by remember { mutableStateOf<String?>(null) }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var initialized by rememberSaveable { mutableStateOf(false) }
    var dirty by rememberSaveable { mutableStateOf(false) }
    var enabled by rememberSaveable { mutableStateOf(false) }
    var calls by rememberSaveable { mutableStateOf("0") }
    var cost by rememberSaveable { mutableStateOf("") }
    var acknowledge by rememberSaveable { mutableStateOf(false) }
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    var confirm by remember { mutableStateOf<BudgetIntent?>(null) }
    var discardConfirm by remember { mutableStateOf(false) }
    fun adopt(budget: UsageBudget) {
        enabled = budget.policy.enabled; calls = budget.policy.calls.toString(); cost = budget.policy.cost?.display().orEmpty()
        acknowledge = false; initialized = true; dirty = false
    }
    fun leave() { if (saving || pending != null) notice = "提交结果待核对，请读取服务器配置并采用当前状态后返回。" else close() }
    BackHandler(onBack = ::leave)
    LaunchedEffect(owner, days, epoch) {
        lifecycle.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            snapshotFlow { saving }.first { !it }
            loading = true; fresh = false
            try {
                val budget = UsageBudget.read(request("GET", "$USAGE_PATH/budget", null))
                val from = budget.day.minusDays(days - 1L); val to = budget.day
                val query = "fromDate=$from&toDate=$to"
                val summary = request("GET", "$USAGE_PATH?$query", null)
                require(summary.getBoolean("newRequestsOnly") && summary.coverage().toSet() == budget.coverage.toSet())
                require(LocalDate.parse(summary.getString("fromDate")) == from && LocalDate.parse(summary.getString("toDate")) == to)
                val array = summary.getJSONArray("days")
                val daily = (0 until array.length()).map { UsageDay.read(array.getJSONObject(it)) }
                require(daily.size <= days * 100 && daily.all { it.date in from..to } && daily.map { it.date to it.currency }.distinct().size == daily.size)
                val page = UsagePage.read(request("GET", "$USAGE_PATH/records?$query&after=0&limit=20", null), owner, 0)
                require(page.records.all { it.day in from..to })
                if(snapshot?.budget?.policy?.revision != budget.policy.revision || snapshot?.budget?.quote?.fingerprint != budget.quote.fingerprint) acknowledge = false
                snapshot = UsageSnapshot(budget, from, to, daily, page.records, page.next)
                if (!initialized || !dirty && pending == null) adopt(budget)
                fresh = true; readError = null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { readError = usageFailure(e) }
            finally { loading = false }
            awaitCancellation() // Refresh on foreground re-entry or explicit request; no background polling/writes.
        }
    }
    fun submit(intent: BudgetIntent) {
        if (saving) return
        pending = intent.body().toString(); saving = true; fresh = false; confirm = null
        scope.launch {
            try {
                val result = UsageBudget.read(request("PUT", "$USAGE_PATH/budget", intent.body()))
                require(result.policy.revision == intent.revision + 1 && intent.matches(result.policy))
                snapshot = snapshot?.copy(budget = result)
                pending = null; adopt(result); notice = "预算已保存。设置只影响后续准入，不停止已获准调用，也不自动退款。"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = "${usageFailure(e)} 提交结果待核对，不会自动重发。" }
            finally { saving = false; epoch++ }
        }
    }
    val current = snapshot
    val intent = pending?.let { runCatching { BudgetIntent.read(it) }.getOrNull() }
    val locked = saving || pending != null || !fresh || loading
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, topBar = {
        TopAppBar(title = { Text("模型用量与预算") }, navigationIcon = {
            TextButton(onClick = ::leave, modifier = Modifier.testTag("usage_close")) { Text("返回") }
        }, actions = {
            TextButton(onClick = { epoch++ }, enabled = !saving && !loading && !paging, modifier = Modifier.testTag("usage_refresh")) { Text("刷新") }
        })
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("usage_list"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp + LocalNavigationInset.current),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Text("让每次调用都有迹可循", style = MaterialTheme.typography.headlineSmall)
                Text("仅记录升级后已接入的新调用。以下金额来自配置费率估算，不是供应商账单；未接入服务和历史调用不补造费用。", style = MaterialTheme.typography.bodyMedium)
            }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth().testTag("usage_loading")) }
            readError?.let { item { Text(it + if (current != null) " 当前显示上次读取的数据，不是实时结果。" else " 暂不展示任何零费用结论。",
                color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("usage_error")) } }
            notice?.let { item { Text(it, modifier = Modifier.testTag("usage_notice")) } }
            current?.let { view ->
                val budget = view.budget; val quote = budget.quote; val policy = budget.policy
                item {
                    ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("统计覆盖", style = MaterialTheme.typography.titleMedium)
                        Text(budget.coverage.joinToString(" · ", transform = ::purpose), Modifier.testTag("usage_coverage"))
                        Text("覆盖仅限上列类型；未列出的服务与资源不计入，不是供应商总账单。", style = MaterialTheme.typography.bodySmall)
                        Text("截至本次刷新 · 北京时间 ${budget.day}")
                        Text("今日已准入 ${budget.admitted} 次", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.testTag("usage_today"))
                        Text("未定价 ${budget.unpriced} 次；未定价金额未知。", Modifier.testTag("usage_unpriced"))
                        if(budget.currencies > 1) Text("今日存在多币种记录，不合并金额；请分别查看下方统计。", Modifier.testTag("usage_mixed_currency"))
                        else Text("已定价占用 ${budget.totalsCurrency ?: quote.currency} ${budget.committed.display()}（包含未完成预留）")
                        Text("SDK耗时不等于观看时长、CPU时间或峰值内存。", style = MaterialTheme.typography.bodySmall)
                    } }
                }
                item {
                    OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("服务器当前预算", style = MaterialTheme.typography.titleMedium)
                        Text(if(policy.enabled) "已开启 · 每日 ${policy.calls} 次" else "未开启 · 不限制受管调用", Modifier.testTag("usage_policy"))
                        Text(policy.cost?.let { "金额上限 ${policy.currency} ${it.display()} / 日" } ?: "未设置金额上限")
                        if(policy.blocked) { Text("超限暂停：请先核对记录，再显式确认恢复。", color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("usage_blocked")) }
                        if(policy.fingerprint != quote.fingerprint) { Text("模型、费率或覆盖范围已变化；已启用的预算需要重新确认。", Modifier.testTag("usage_changed")) }
                        Text("当前模型 ${quote.model}")
                        if(!quote.providerEnabled) { Text("文本模型当前关闭；保存预算不会启动服务。") }
                        Text(if(quote.priced) "每百万输入 ${quote.currency} ${quote.inputRate!!.display()} / 输出 ${quote.outputRate!!.display()}"
                            else "当前模型未定价；不是免费，仅能启用次数上限。", Modifier.testTag("usage_rates"))
                        quote.reserve?.let { Text("每次保守预留 ${quote.currency} ${it.display()}；上限 ${quote.inputCap}/${quote.outputCap} token。") }
                    } }
                }
                pending?.let {
                    item { OutlinedCard(Modifier.fillMaxWidth().testTag("usage_pending")) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("提交结果待核对", style = MaterialTheme.typography.titleMedium)
                        Text(if(intent?.matches(policy) == true && policy.revision > intent.revision) "服务器当前配置与提交目标一致；这不证明由本设备写入。可采用当前配置。"
                            else "先核对上方服务器当前配置。不会自动重发，也不会以旧版本覆盖新设置。", Modifier.testTag("usage_reconcile"))
                        if(intent != null) Text("提交目标：${if(intent.enabled) "开启" else "关闭"}，每日 ${intent.calls} 次，金额 ${intent.cost?.display() ?: "不限额"}。")
                        TextButton(onClick = { if(intent != null) submit(intent) }, enabled = fresh && !loading && !saving && intent?.retryable(budget) == true,
                            modifier = Modifier.testTag("usage_retry")) { Text("重试已确认的原提交") }
                        TextButton(onClick = { pending = null; adopt(budget); notice = "已采用服务器当前配置，未发送更改。" }, enabled = fresh && !loading && !saving,
                            modifier = Modifier.testTag("usage_adopt")) { Text("采用服务器当前配置") }
                        TextButton(onClick = { discardConfirm = true }, enabled = !saving,
                            modifier = Modifier.testTag("usage_discard")) { Text("放弃本机重试") }
                    } } }
                }
                item {
                    ElevatedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("编辑每日预算", style = MaterialTheme.typography.titleMedium)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("启用限额", Modifier.weight(1f)); Switch(enabled = !locked, checked = enabled,
                                onCheckedChange = { enabled = it; dirty = true }, modifier = Modifier.testTag("usage_enabled"))
                        }
                        OutlinedTextField(calls, { calls = it; dirty = true }, enabled = !locked, label = { Text("每日调用次数（0会暂停新调用）") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().testTag("usage_calls"))
                        OutlinedTextField(cost, { cost = it; dirty = true }, enabled = !locked, label = { Text("每日金额上限（留空不限制金额）") }, singleLine = true,
                            supportingText = { Text("按 ${quote.currency} 配置费率估算，最多8位小数。") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth().testTag("usage_cost"))
                        if(policy.blocked) Row {
                            Checkbox(acknowledge, { acknowledge = it }, enabled = !locked, modifier = Modifier.testTag("usage_ack"))
                            Text("我已核对超限记录，确认恢复受管调用。", Modifier.weight(1f))
                        }
                        Button(onClick = { focus.clearFocus();keyboard?.hide();try { confirm = BudgetIntent.create(budget, enabled, calls, cost, acknowledge); notice = null }
                            catch(e: IllegalArgumentException) { notice = e.message ?: "请检查预算输入。" } }, enabled = !locked, modifier = Modifier.testTag("usage_review")) { Text("核对并保存") }
                        Text("不会启用新增付费服务，不自动重发聊天；日总结和知识增强等待任务可能因预算恢复而继续。", style = MaterialTheme.typography.bodySmall)
                    } }
                }
                item {
                    Text("近期记录", style = MaterialTheme.typography.titleLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(7,30).forEach { count -> FilterChip(days == count, onClick = { days = count }, enabled = !saving && pending == null && !loading && !paging,
                            label = { Text("近${count}天") }, modifier = Modifier.testTag("usage_range_$count")) }
                    }
                    Text("${view.from} 至 ${view.to} · 北京时间准入日")
                }
                if(view.days.isEmpty()) item { Text("所选日期暂无已记录调用，不代表其他服务没有费用。", Modifier.testTag("usage_empty")) }
                items(view.days, key = { "${it.date}-${it.currency}" }) { day ->
                    OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${day.date} · ${day.currency}", style = MaterialTheme.typography.titleMedium)
                        Text("准入 ${day.admitted} · 已报告 ${day.reported} · 待核对 ${day.unresolved}")
                        Text("已定价部分估算 ${day.currency} ${day.knownCost.display()}；保留预留 ${day.held.display()}")
                        if(day.unpriced > 0) { Text("未定价 ${day.unpriced} 次，金额未知。", Modifier.testTag("usage_day_unpriced")) }
                        Text("已报告输入/输出 ${day.input}/${day.output} token · SDK累计 ${day.elapsed} ms", style = MaterialTheme.typography.bodySmall)
                    } }
                }
                items(view.records, key = { "record-${it.id}" }) { record ->
                    OutlinedCard(Modifier.fillMaxWidth().testTag("usage_record_${record.id}")) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val state = when(record.state) { "STARTED" -> "已准入，结果待核对"; "UNKNOWN" -> "用量未知，保留预留"; "OVERRUN" -> "超过声明上限"; else -> "已报告用量" }
                        Text("${purpose(record.purpose)} · $state", style = MaterialTheme.typography.titleMedium)
                        Text("${record.model} · #${record.id}")
                        Text(record.created.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDateTime().toString().replace('T',' ') + " 北京时间")
                        Text(if(record.cost != null) "配置费率估算 ${record.currency} ${record.cost.display()}"
                            else if(record.reserve != null) "金额待核对，保留预留 ${record.currency} ${record.reserve.display()}" else "未定价，金额未知")
                        record.input?.let { Text("输入 $it / 输出 ${record.output} token · ${record.elapsed?.let { ms -> "$ms ms" } ?: "耗时未知"}") }
                        record.reason?.let { Text(if(it == "LATE_STREAM_USAGE") "迟到用量已校准；未恢复取消的回答。" else "状态原因：$it", style = MaterialTheme.typography.bodySmall) }
                    } }
                }
                view.next?.let { after -> item {
                    TextButton(onClick = {
                        paging = true
                        scope.launch {
                            try {
                                val query = "fromDate=${view.from}&toDate=${view.to}&after=$after&limit=20"
                                val page = UsagePage.read(request("GET", "$USAGE_PATH/records?$query", null), owner, after)
                                require(page.records.all { it.day in view.from..view.to })
                                if(snapshot === view) snapshot = view.copy(records = view.records + page.records, next = page.next)
                            } catch(e: CancellationException) { throw e }
                            catch(e: Exception) { readError = usageFailure(e) }
                            finally { paging = false }
                        }
                    }, enabled = !paging && !saving && !loading, modifier = Modifier.testTag("usage_more")) { Text(if(paging) "正在读取…" else "加载更多调用记录") }
                } }
            }
        }
    }
    if(discardConfirm) {
        AlertDialog(onDismissRequest = { discardConfirm = false }, title = { Text("仅放弃本机重试？") },
            text = { Text("这不会撤销服务器上可能已经生效的预算，也不会发送新更改。稍后重新进入页面读取服务器配置核对。") },
            confirmButton = { TextButton(onClick = { pending = null; discardConfirm = false; notice = "已放弃本机重试，未撤销或更改服务器预算。" },
                modifier = Modifier.testTag("usage_discard_accept")) { Text("仅放弃本机重试") } },
            dismissButton = { TextButton(onClick = { discardConfirm = false }) { Text("取消") } })
    }
    confirm?.let { action ->
        val budget = current?.budget
        val valid = fresh && budget != null && action.retryable(budget)
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("确认预算变更") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if(action.enabled) "开启限额：每日 ${action.calls} 次；金额 ${action.cost?.let { "${budget?.quote?.currency} ${it.display()}" } ?: "不设金额上限"}。" else "关闭预算限制：后续受管调用将不受本预算限制。")
                Text("覆盖：${budget?.coverage?.joinToString(" · ", transform = ::purpose)}")
                Text("模型：${budget?.quote?.model}；按当前配置费率估算，不是供应商账单。")
                budget?.quote?.let { quote ->
                    Text(if(quote.priced) "每百万输入 ${quote.currency} ${quote.inputRate!!.display()} / 输出 ${quote.outputRate!!.display()}；每次保守预留 ${quote.reserve!!.display()}。"
                        else "当前模型未定价，金额未知；仅按次数限制。")
                }
                Text("恢复限额可能唤醒等待任务；不启用已关闭服务，不停止在途调用，不自动退款。")
                if(!valid) { Text("服务器配置已变化，请取消后重新刷新核对。", color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = { TextButton(onClick = { submit(action) }, enabled = valid && !saving, modifier = Modifier.testTag("usage_accept")) { Text("确认保存") } },
            dismissButton = { TextButton(onClick = { confirm = null }, modifier = Modifier.testTag("usage_cancel")) { Text("取消") } })
    }
}
