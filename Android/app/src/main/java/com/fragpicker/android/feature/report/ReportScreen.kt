package com.fragpicker.android.feature.report

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.*
import kotlinx.coroutines.*
import java.time.LocalDate

@Composable
internal fun ReportRoute(api:JsonApi,close:()->Unit,play:(VideoDestination)->Unit){
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl){
        var analysis by rememberSaveable{mutableStateOf<Long?>(null)};var refresh by remember{mutableIntStateOf(0)}
        val client=remember(api){ReportClient{m,p,b->api.request(m,p,b)}};val journal=remember{ReportStore(context,api.userId,api.baseUrl)}
        ReportScreen(client,journal,close,play,{analysis=it},refresh)
        val dismiss:()->Unit={analysis=null;refresh++}
        analysis?.let{id->Dialog(onDismissRequest=dismiss,properties=DialogProperties(usePlatformDefaultWidth=false)){Surface(Modifier.fillMaxSize()){ReportAnalysisRoute(api,id,dismiss)}}}
    }
}
private fun reportFailure(e:Exception)=when{
    e is AuthApiFailure && e.status==409->"报告版本或待处理队列已变化，请刷新核对。原请求保留，不自动改写版本或重发。"
    e is IllegalArgumentException || e is org.json.JSONException->"日期或报告数据格式不符合要求。请使用 YYYY-MM-DD 并刷新核对；统计内容已隐藏。"
    else->failureMessage(e)
}
private fun reportState(state:String)=when(state){"PENDING"->"排队中";"RUNNING"->"生成中";"SUCCEEDED"->"生成完成（仍需核对当前依据）";"FAILED"->"生成失败";else->"已取消"}

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable
internal fun ReportScreen(client:ReportClient,journal:ReportJournal,close:()->Unit,play:(VideoDestination)->Unit,onAnalysis:((Long)->Unit)?=null,refreshToken:Int=0){
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current.lifecycle;val focus=LocalFocusManager.current
    var kind by rememberSaveable{mutableStateOf("WEEK")};var date by rememberSaveable{mutableStateOf(LocalDate.now(REPORT_ZONE).toString())};var selected by rememberSaveable{mutableStateOf<Long?>(null)}
    var lookup by remember{mutableStateOf<ReportLookup?>(null)};var detail by remember{mutableStateOf<ReportDetail?>(null)};var rows by remember{mutableStateOf<List<ReportMeta>>(emptyList())};var before by remember{mutableStateOf<Long?>(null)}
    var capabilities by remember{mutableStateOf<ReportCapabilities?>(null)};var pending by remember{mutableStateOf<ReportPending?>(null)};var confirming by remember{mutableStateOf<ReportPending?>(null)}
    var corrupt by remember{mutableStateOf(false)};var ready by remember{mutableStateOf(false)};var clearing by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)};var epoch by remember{mutableLongStateOf(0)};var work by remember{mutableStateOf<Job?>(null)}
    val writable=ready && !busy && !corrupt && pending==null
    fun readJournal(){try{pending=journal.read();corrupt=false;ready=true}catch(e:Exception){corrupt=true;ready=false;throw e}}
    fun hide(){detail=null;lookup=null}
    suspend fun load(more:Boolean=false){
        if(!more){hide();rows=emptyList();before=null}
        // A failed capabilities request must not hide already accessible reports.
        capabilities=try{client.capabilities()}catch(e:CancellationException){throw e}catch(e:Exception){null}
        val id=selected
        if(id!=null){val d=client.get(id);if(selected==id)detail=d}
        else {val page=client.list(kind,if(more)before else null);rows=if(more)(rows+page.first).distinctBy{it.id} else page.first;before=page.second}
    }
    fun operate(block:suspend()->Unit){if(busy)return;val token=++epoch;busy=true;error=null;work=scope.launch{try{block()}catch(e:CancellationException){throw e}catch(e:Exception){if(epoch==token){hide();error=reportFailure(e)}}finally{if(epoch==token)busy=false}}}
    fun send(p:ReportPending){if(!ready || corrupt || busy)return;operate{confirming=null;hide();journal.put(p);pending=p;val row=client.send(p);journal.acknowledge(p);pending=null;confirming=null;selected=row.id;notice="${if(p.kind=="BUILD")"生成／重建" else "取消"}请求已确认。统计不调用模型，不产生复习或实践事件。";load()}}
    fun open(id:Long){selected=id;operate{load()}}
    fun back(){if(selected!=null && !busy){selected=null;operate{load()}}else if(!busy)close()}
    LaunchedEffect(lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
        operate{try{readJournal()}catch(e:Exception){error=reportFailure(e)};load()}
        try{var polls=0;var pollingId:Long?=null;while(true){delay(3000);val id=selected;if(id!=pollingId){pollingId=id;polls=0};if(!busy && id!=null && detail?.report?.active==true && polls<100){polls++;operate{val old=detail?.report;val d=client.get(id);if(selected==id && (old==null || d.report.revision>=old.revision))detail=d}}}}
        finally{epoch++;work?.cancel();busy=false;hide();capabilities=null;confirming=null}
    }}
    LaunchedEffect(refreshToken){if(refreshToken>0)operate{load()}}
    BackHandler{if(!busy)back() else close()}
    Scaffold(topBar={TopAppBar(title={Text("知识成长报告")},navigationIcon={TextButton(onClick={if(busy)close() else back()}){Text("返回")}})}){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("reports_list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{Text("从真实保留的收藏、复习评分和自报实践记录生成统计。按北京时间归属，不把次数当作观看时长或掌握程度。")}
            if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            error?.let{item{Text(it,Modifier.testTag("reports_error"),color=MaterialTheme.colorScheme.error)}}
            notice?.let{item{Text(it,Modifier.testTag("reports_notice"))}}
            item{Text(when(capabilities?.enabled){true->"后台统计已开启 · 本地计算，无模型费用";false->"后台统计已关闭，新任务将等待服务恢复；已有报告仍可读取";null->"后台状态暂不可用，未假定任务会自动完成"},Modifier.testTag("reports_worker"))}
            if(corrupt || pending!=null)item{OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(if(corrupt)"本机请求记录损坏，暂停新写入，不覆盖原记录。" else "有待确认的${if(pending!!.kind=="BUILD")"生成／重建" else "取消"}请求，服务器可能已收到；不会自动重发。",Modifier.testTag("reports_pending"))
                pending?.let{p->Text("${reportLabel(p.period)} ${p.start} ～ ${p.end.minusDays(1)} · 期望版本 ${p.body().getLong("expectedRevision")}");Button(onClick={send(p)},enabled=ready && !busy && !corrupt,modifier=Modifier.testTag("reports_retry")){Text("重试原请求")}}
                TextButton(onClick={clearing=true},enabled=!busy,modifier=Modifier.testTag("reports_discard")){Text("清除本机待确认记录")}
            }}}
            item{OutlinedButton(onClick={operate{readJournal();load()}},enabled=!busy,modifier=Modifier.testTag("reports_refresh")){Text("刷新当前报告／历史")}}
            if(selected==null){
                item{FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){REPORT_KINDS.forEach{k->FilterChip(selected=kind==k,onClick={kind=k;lookup=null;operate{load()}},enabled=!busy,label={Text(reportLabel(k))},modifier=Modifier.testTag("reports_kind_$k"))}}}
                item{OutlinedTextField(value=date,onValueChange={date=it.take(10);lookup=null},label={Text("周期内任一天 · YYYY-MM-DD")},singleLine=true,enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("reports_date"))}
                item{Button(onClick={focus.clearFocus();operate{val d=reportDate(date);require(d<=LocalDate.now(REPORT_ZONE));lookup=client.lookup(kind,d)}},enabled=!busy,modifier=Modifier.testTag("reports_lookup")){Text("查询这个周期")}}
                lookup?.let{l->item{OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("${reportLabel(l.kind)} ${l.start} ～ ${l.end.minusDays(1)}",Modifier.testTag("reports_window"));Text(l.report?.let{reportState(it.state)}?:"此周期尚未创建报告")
                    l.report?.let{r->TextButton(onClick={open(r.id)},enabled=!busy,modifier=Modifier.testTag("reports_lookup_open")){Text("打开已有报告")}}
                    Button(onClick={confirming=ReportPending.build(l)},enabled=writable && l.report?.active!=true,modifier=Modifier.testTag("reports_build")){Text(if(l.report==null)"确认后生成报告" else "确认后重新生成")}
                }}}}
                item{Text("${reportLabel(kind)}历史",style=MaterialTheme.typography.titleLarge)}
                if(rows.isEmpty() && !busy && error==null)item{Text("暂无这个类型的报告。可选择日期查询并生成；没有学习记录也如实显示零。",Modifier.testTag("reports_empty"))}
                items(rows,key={it.id}){r->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){Text("${r.start} ～ ${r.end.minusDays(1)}");Text(reportState(r.state));TextButton(onClick={open(r.id)},enabled=!busy,modifier=Modifier.testTag("reports_open_${r.id}")){Text("查看报告")}}}}
                if(before!=null)item{OutlinedButton(onClick={operate{load(true)}},enabled=!busy,modifier=Modifier.testTag("reports_more")){Text("加载更多历史")}}
            }else detail?.let{d->
                item{Text("${reportLabel(d.report.kind)} ${d.report.start} ～ ${d.report.end.minusDays(1)}",Modifier.testTag("reports_title"),style=MaterialTheme.typography.titleLarge)}
                onAnalysis?.let{open->item{OutlinedButton(onClick={open(d.report.id)},enabled=!busy,modifier=Modifier.testTag("reports_analysis")){Text("AI 解读／恢复 · 先核对费用")}}}
                item{Text("${reportState(d.report.state)} · 版本 ${d.report.revision} · 已尝试 ${d.report.attempts} 次",Modifier.testTag("reports_state"));d.report.error?.let{Text("任务错误代码：$it")};d.report.built?.let{Text("上次生成：${it.atZone(REPORT_ZONE).toLocalDateTime()}")}}
                if(d.report.active)item{Text("仅在本页前台限次读取任务状态，不显示虚构进度。轮询结束后可手动刷新。",Modifier.testTag("reports_polling"));OutlinedButton(onClick={confirming=ReportPending.cancel(d.report)},enabled=writable,modifier=Modifier.testTag("reports_cancel")){Text("取消此任务")}}
                else item{Button(onClick={operate{lookup=client.lookup(d.report.kind,maxOf(d.report.start,LocalDate.of(1970,1,1)));confirming=ReportPending.build(lookup!!)}},enabled=writable,modifier=Modifier.testTag("reports_rebuild")){Text("核对最新版本并重建")}}
                if(d.status!="CURRENT")item{Text(when(d.status){"STALE"->"依据已变化，旧统计已隐藏。可等待后台检查，或确认重建。";"INVALID_WINDOW","INVALID_SNAPSHOT"->"报告依据或格式异常，旧统计已隐藏，请核对后重建。";else->"尚无可验证的报告内容，不以零或旧数字代替。"},Modifier.testTag("reports_basis"))}
                d.facts?.let{f->
                    item{Text("统计核对时间：${f.observed.atZone(REPORT_ZONE).toLocalDateTime()}${if(f.provisional)" · 当前周期尚未结束" else " · 已结束周期"}",Modifier.testTag("reports_verified"));Text("仅统计当前仍保留的记录，不是终身累计；迟到数据和删除会影响结果。")}
                    item{Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Text("收藏 ${f.counts.getValue("collectedVideos")} 条 · 保存知识片段 ${f.counts.getValue("savedSegments")} 条",Modifier.testTag("reports_collections"))
                        Text("复习评分 ${f.counts.getValue("reviewEvents")} 次 · ${f.counts.getValue("reviewedCards")} 张卡片 / ${f.counts.getValue("reviewedVideos")} 条视频",Modifier.testTag("reports_reviews"))
                        Text("忘记 ${f.ratings.getValue("again")} · 有点难 ${f.ratings.getValue("hard")} · 记住 ${f.ratings.getValue("good")} · 熟练 ${f.ratings.getValue("easy")}")
                        Text("自报实践完成 ${f.counts.getValue("practiceCompletions")} 次（${f.counts.getValue("practicedActions")} 个任务）· 重新打开 ${f.counts.getValue("practiceReopens")} 次",Modifier.testTag("reports_practice"))
                        Text("学习活动 ${f.counts.getValue("activeLearningDays")} 天 · 周期内最长连续 ${f.counts.getValue("longestLearningStreakDays")} 天；活动仅含复习评分或实践完成")
                    }}
                    item{Text("当期收藏且当期复习过：${f.cohort.numerator}/${f.cohort.denominator} · ${f.cohort.display()}（不是观看比例）");Text("相同资源重复提交：${f.duplicates.numerator}/${f.duplicates.denominator} · ${f.duplicates.display()}（不是语义知识重复率）",Modifier.testTag("reports_ratios"))}
                    item{Text("逐日记录",style=MaterialTheme.typography.titleMedium)}
                    val active=f.days.filter{listOf(it.collections,it.segments,it.reviews,it.completions,it.reopens).any{n->n>0}}
                    if(active.isEmpty())item{Text("本周期暂无已记录活动。",Modifier.testTag("reports_days_empty"))}
                    items(active,key={it.date.toString()}){day->Text("${day.date} · 收藏 ${day.collections} / 片段 ${day.segments} / 评分 ${day.reviews} / 实践完成 ${day.completions} / 重新打开 ${day.reopens}",Modifier.testTag("reports_day_${day.date}"))}
                    item{Text("复习评分最多的视频（不是最常观看）",style=MaterialTheme.typography.titleMedium)}
                    if(f.videos.isEmpty())item{Text("暂无可回溯的复习视频记录。")}
                    items(f.videos,key={it.id}){v->OutlinedButton(onClick={play(v.destination())},modifier=Modifier.testTag("reports_video_${v.id}")){Text("视频 ${v.id} · ${v.events} 次评分 / ${v.cards} 张卡片 · 查看原视频")}}
                    item{Text("暂未提供的指标",style=MaterialTheme.typography.titleMedium);Text("观看时长、视频打开次数、最常观看、历史复习完成率、客观掌握度和历史兴趣变化仍缺少对应记录，不推算、不填充。",Modifier.testTag("reports_unavailable"));Text("AI解读需另行核对报告与费用后确认，不随统计报告自动生成。")}
                }
            }
            item{Spacer(Modifier.height(LocalNavigationInset.current+32.dp))}
        }
    }
    confirming?.let{p->AlertDialog(onDismissRequest={if(!busy)confirming=null},title={Text(if(p.kind=="BUILD")"确认生成／重建报告" else "确认取消报告任务")},text={Text("${reportLabel(p.period)} ${p.start} ～ ${p.end.minusDays(1)}\n期望版本 ${p.body().getLong("expectedRevision")}。此操作不调用模型、不产生学习记录。${if(p.kind=="CANCEL")"取消后不会由自动补齐重新启用；可另行确认重建。" else "仅重算当前保留记录；当前周期的数据仍会变化。"}")},confirmButton={TextButton(onClick={send(p)},enabled=writable,modifier=Modifier.testTag("reports_confirm")){Text("确认")}},dismissButton={TextButton(onClick={confirming=null},enabled=!busy){Text("返回核对")}})}
    if(clearing)AlertDialog(onDismissRequest={clearing=false},title={Text("仅清除本机记录？")},text={Text("不会取消或删除服务器报告。服务器可能已执行原请求，清除后请先查历史核对，不会自动重新提交。")},confirmButton={TextButton(onClick={clearing=false;operate{journal.discard();pending=null;corrupt=false;ready=true}},modifier=Modifier.testTag("reports_discard_confirm")){Text("确认清除本机记录")}},dismissButton={TextButton(onClick={clearing=false}){Text("保留")}})
}
