package com.fragpicker.android.feature.action

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.*
import com.fragpicker.android.feature.review.GenerationSegment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import java.time.LocalDate

@Composable
internal fun ActionButton(api:JsonApi,segment:Long,play:(VideoDestination)->Unit){
    var open by rememberSaveable(segment){mutableStateOf(false)}
    TextButton(onClick={open=true},modifier=Modifier.testTag("action_segment_$segment")){Text("收藏转行动 · 实践任务")}
    if(open)Dialog(onDismissRequest={open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){ActionRoute(api,segment,{open=false},{open=false;play(it)})}
    }
}
@Composable
internal fun ActionRoute(api:JsonApi,segment:Long?=null,close:()->Unit,play:(VideoDestination)->Unit){
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl,segment){
        var model by rememberSaveable{mutableStateOf(false)}
        var openedTask by rememberSaveable{mutableStateOf<Long?>(null)}
        val client=remember(api){ActionClient{m,p,b->api.request(m,p,b)}}
        val journal=remember{ActionStore(context,api.userId,api.baseUrl)}
        if(model)ActionAiRoute(api,segment,{model=false},play,{openedTask=it;model=false})
        else key(openedTask){ActionScreen(client,journal,segment,close,play,{openedTask=null;model=true},openedTask)}
    }
}
private fun actionFailure(e:Exception)=when{
    e is AuthApiFailure && e.status==409->"任务、来源或候选已变化。请刷新核对；待确认请求保留原内容，不会自动改写。"
    e is AuthApiFailure && e.status==410->"原任务已删除，不会重新创建。请核对后清理本机记录。"
    e is IllegalArgumentException->"请检查标题、结果和日期（YYYY-MM-DD），完成任务前需填写实践结果。"
    else->failureMessage(e)
}
internal fun actionOrigin(origin:String)=when(origin){"USER_REVIEWED_MODEL"->"创建时采纳了模型草案；后续编辑不代表仍有语义支持。";"USER_REVIEWED_LOCAL"->"创建时采纳了本地规则候选；后续编辑不代表仍有语义支持。";else->"用户手动创建；未自动判断语义支持。"}
private fun actionOperation(p:ActionPending)=when(p.kind){"CREATE"->"创建手动任务";"APPROVE"->"采纳本地候选";"EDIT"->"保存任务与结果";"STATUS"->if(p.body().getBoolean("completed"))"标记实践完成" else "重新打开任务";"SOURCE"->"重新确认来源";else->"删除任务"}
private fun dueDate(raw:String)=raw.trim().takeIf{it.isNotEmpty()}?.let{LocalDate.parse(it).also{d->require(d.year in 1000..9999)}}

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable
internal fun ActionScreen(client:ActionClient,journal:ActionJournal,initialSegment:Long?,close:()->Unit,play:(VideoDestination)->Unit,onAi:()->Unit={},initialTask:Long?=null){
    val scope=rememberCoroutineScope();val focus=LocalFocusManager.current;val lifecycle=LocalLifecycleOwner.current.lifecycle
    var selected by rememberSaveable{mutableStateOf<Long?>(initialTask)};var creating by rememberSaveable{mutableStateOf(false)}
    var segment by rememberSaveable{mutableStateOf(initialSegment)};var filter by rememberSaveable{mutableStateOf<String?>("OPEN")};var overdue by rememberSaveable{mutableStateOf(false)}
    var title by rememberSaveable{mutableStateOf("")};var description by rememberSaveable{mutableStateOf("")};var due by rememberSaveable{mutableStateOf("")};var result by rememberSaveable{mutableStateOf("")}
    var rows by remember{mutableStateOf<List<PracticeTask>>(emptyList())};var before by remember{mutableStateOf<Long?>(null)};var counts by remember{mutableStateOf<ActionCounts?>(null)}
    var detail by remember{mutableStateOf<PracticeDetail?>(null)};var source by remember{mutableStateOf<ActionSource?>(null)};var draft by remember{mutableStateOf<ActionDraft?>(null)};var candidate by remember{mutableStateOf<ActionCandidate?>(null)}
    var rebound by remember{mutableStateOf<ActionSource?>(null)};var localEnabled by remember{mutableStateOf<Boolean?>(null)}
    var ready by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)};var corrupt by remember{mutableStateOf(false)}
    var pending by remember{mutableStateOf<ActionPending?>(null)};var confirming by remember{mutableStateOf<ActionPending?>(null)};var clearing by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)}
    var choosing by remember{mutableStateOf(false)};var choices by remember{mutableStateOf<List<GenerationSegment>>(emptyList())};var choiceBefore by remember{mutableStateOf<Long?>(null)}
    val writable=ready && !busy && !corrupt && pending==null
    fun readJournal(){try{pending=journal.read();ready=true;corrupt=false}catch(e:Exception){corrupt=true;ready=false;throw e}}
    fun fields(d:PracticeDetail){title=d.task.title;description=d.task.description;due=d.task.due?.toString().orEmpty();result=d.task.result}
    suspend fun reload(more:Boolean=false){
        if(!more){rows=emptyList();before=null;counts=null;detail=null;source=null;draft=null;candidate=null;rebound=null}
        counts=client.counts()
        val id=selected
        if(id!=null){val d=client.get(id);if(selected==id){detail=d;fields(d)}}
        else if(!creating){val page=client.list(filter,overdue,initialSegment,if(more)before else null);rows=if(more)rows+page.first else page.first;before=page.second}
        // Capability failure must not suppress manual tasks or previously stored actions.
        localEnabled=try{client.enabled()}catch(e:CancellationException){throw e}catch(e:Exception){null}
    }
    fun operate(work:suspend()->Unit){if(busy)return;busy=true;error=null;scope.launch{try{work()}catch(e:CancellationException){throw e}catch(e:Exception){error=actionFailure(e)}finally{busy=false}}}
    fun send(p:ActionPending){if(!ready || corrupt || busy)return;operate{
        journal.put(p);pending=p
        val d=client.send(p);journal.acknowledge(p);pending=null;confirming=null;creating=false;source=null;draft=null;candidate=null;rebound=null
        if(d!=null){selected=d.task.id;detail=d;fields(d);counts=client.counts()}else{selected=null;reload()}
        notice="${actionOperation(p)}已确认。完成与结果为用户自报，不代表观看时长或知识掌握。"
    }}
    fun newSource(id:Long){operate{source=null;draft=null;candidate=null;val s=client.source(id);segment=id;source=s;creating=true;selected=null;detail=null;title="";description="";due="";result=""}}
    fun back(){if(creating || selected!=null){creating=false;selected=null;operate{reload()}}else close()}
    LaunchedEffect(Unit){busy=true;try{try{readJournal()}catch(e:Exception){error=actionFailure(e)};reload()}catch(e:CancellationException){throw e}catch(e:Exception){error=actionFailure(e)}finally{busy=false}}
    LaunchedEffect(lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){if(ready && !busy && !creating)operate{readJournal();reload()};awaitCancellation()}}
    BackHandler{if(!busy)back()}
    Scaffold(topBar={TopAppBar(title={Text("收藏转行动")},navigationIcon={TextButton(onClick={back()},enabled=!busy){Text("返回")}})}){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("actions_list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{Text("把片段变成可实践的任务。建议仅是待核对草案，所有任务和完成状态均由你确认。")}
            if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            error?.let{item{Text(it,Modifier.testTag("actions_error"),color=MaterialTheme.colorScheme.error)}}
            notice?.let{item{Text(it,Modifier.testTag("actions_notice"))}}
            if(corrupt || pending!=null)item{OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(if(corrupt)"本机请求记录损坏，暂停写入，不覆盖原记录。" else "有待确认的${actionOperation(pending!!)}请求，服务器可能已收到；不会自动重发。",Modifier.testTag("actions_pending"))
                pending?.let{p->Text("原片段 ${p.segment} · 原任务 ${p.target.takeIf{it>0}?:"待创建"}");val b=p.body();for(k in listOf("title","editedTitle","resultNote"))if(b.has(k) && !b.isNull(k))Text(b.getString(k))
                    Button(onClick={send(p)},enabled=ready && !corrupt && !busy,modifier=Modifier.testTag("actions_retry")){Text("重试原请求")}}
                TextButton(onClick={clearing=true},enabled=!busy,modifier=Modifier.testTag("actions_discard")){Text("清除本机待确认记录")}
            }}}
            item{OutlinedButton(onClick=onAi,enabled=writable,modifier=Modifier.testTag("actions_ai")){Text("模型提炼行动 · 先看来源和费用")}}
            item{OutlinedButton(onClick={operate{readJournal();reload()}},enabled=!busy,modifier=Modifier.testTag("actions_refresh")){Text("刷新（清除未提交编辑）")}}
            counts?.let{c->item{Text("${c.date} 北京时间 · 全库待实践 ${c.open} · 已完成 ${c.completed} · 逾期 ${c.overdue}\n保留的历史完成记录 ${c.transitions} · 重新打开 ${c.reopens}（自报次数，不是掌握度）",Modifier.testTag("actions_counts"))}}
            if(selected==null && !creating){
                item{FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    listOf(null to "全部","OPEN" to "待实践","COMPLETED" to "已完成").forEach{(v,label)->FilterChip(selected=filter==v,onClick={filter=v;operate{reload()}},enabled=!busy,label={Text(label)},modifier=Modifier.testTag("actions_filter_${v?:"ALL"}"))}
                    FilterChip(selected=overdue,onClick={overdue=!overdue;if(overdue)filter="OPEN";operate{reload()}},enabled=!busy,label={Text("仅逾期")},modifier=Modifier.testTag("actions_overdue"))
                }}
                item{Button(onClick={if(initialSegment!=null)newSource(initialSegment) else operate{val page=client.segments();choices=page.first;choiceBefore=page.second;choosing=true}},enabled=writable,modifier=Modifier.testTag("actions_new")){Text("从知识片段创建任务")}}
                if(initialSegment!=null)item{Text("当前仅列出片段 $initialSegment 的任务；上方统计为全库。")}
                if(rows.isEmpty() && !busy && error==null)item{Text("当前条件下暂无任务。先选择已保存片段，核对原文再创建。",Modifier.testTag("actions_empty"))}
                items(rows,key={it.id}){t->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                    Text(t.title,style=MaterialTheme.typography.titleMedium);Text("${if(t.status=="COMPLETED")"已完成（自报）" else "待实践"} · ${t.due?.let{"截止 $it"}?:"未设截止日期"}${if(t.overdue)" · 已逾期" else ""}")
                    TextButton(onClick={selected=t.id;operate{reload()}},enabled=!busy,modifier=Modifier.testTag("actions_open_${t.id}")){Text("查看任务与来源")}
                }}}
                if(before!=null)item{TextButton(onClick={operate{reload(true)}},enabled=!busy,modifier=Modifier.testTag("actions_more")){Text("加载更多任务")}}
            }
            if(creating){
                source?.let{s->item{ActionSourceBody(s,play)}
                    item{Text(when(localEnabled){true->"可用免费 CPU 字面规则生成候选；没有调用模型，不保证完整适用条件。";false->"本地候选已停用，仍可手动创建。";null->"候选能力暂不可读取，仍可手动创建。"})
                        OutlinedButton(onClick={operate{draft=null;candidate=null;val d=client.suggestions(s.segment);if(d.source.hash!=s.hash){source=d.source;title="";description=""};draft=d}},enabled=writable && localEnabled==true,modifier=Modifier.testTag("actions_suggest")){Text("只读提取操作候选")}}
                    draft?.let{d->item{Text(when(d.status){"INSUFFICIENT_EVIDENCE"->"当前没有可用原文/OCR，不能生成候选；仍可明确创建手动任务。";"NO_EXPLICIT_ACTION_FOUND"->"未发现明确操作，不表示视频没有实践价值。";else->"最多展示五条候选，尚未保存；条件仅为前缀抽取，需要人工核对。"},Modifier.testTag("actions_draft"));if(d.hasMore)Text("还有其他匹配原句，本次只展示前五条；不是完整分析。")}
                        items(d.candidates,key={"candidate_${it.index}"}){c->OutlinedCard{Column(Modifier.padding(12.dp)){
                            Text(c.title);Text("原句：${c.quote}",Modifier.testTag("actions_quote_${c.index}"));c.conditions.forEach{Text("待核对条件：$it")};if(c.editRequired)Text("原句较长，采纳前请编辑短标题。")
                            TextButton(onClick={candidate=c;title=c.title;description=c.description},enabled=writable,modifier=Modifier.testTag("actions_pick_${c.index}")){Text("填入草稿（不会创建）")}
                        }}}
                    }
                    item{Text(if(candidate==null)"手动任务草稿" else "本地候选 ${candidate!!.index+1} · 仍需逐项确认",Modifier.testTag("actions_form"))
                        if(candidate!=null)TextButton(onClick={candidate=null;title="";description=""},enabled=writable,modifier=Modifier.testTag("actions_manual")){Text("改为手动任务")}}
                    item{ActionFields(title,{title=it},description,{description=it},due,{due=it},null,{},writable)}
                    item{Button(onClick={focus.clearFocus();operate{val current=requireNotNull(source);val d=draft;confirming=ActionPending.create(current,title,description,dueDate(due),if(candidate!=null)d else null,candidate)}},enabled=writable,modifier=Modifier.testTag("actions_save")){Text("核对并创建任务")}}
                }
                if(source==null && !busy)item{Text("请重新选择来源；重建页面不会自动沿用未核对的草案。",Modifier.testTag("actions_reload_source"));Button(onClick={segment?.let{newSource(it)}},enabled=writable && segment!=null){Text("重新读取来源")}}
            }
            detail?.let{d->val t=d.task
                item{Text(t.title,style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("actions_title"));Text("${if(t.status=="COMPLETED")"已完成（自报）" else "待实践"} · 版本 ${t.revision}",Modifier.testTag("actions_status"));Text(actionOrigin(t.origin))}
                if(d.source!=null)item{ActionSourceBody(d.source,play)}else item{Text("来源已变化，旧原文不展示，暂停完成／重新打开。可编辑自己的任务，或核对最新来源后重新确认。",Modifier.testTag("actions_stale"))}
                item{ActionFields(title,{title=it},description,{description=it},due,{due=it},result,{result=it},writable)}
                item{Button(onClick={focus.clearFocus();operate{confirming=ActionPending.edit(d,title,description,dueDate(due),result)}},enabled=writable,modifier=Modifier.testTag("actions_edit")){Text("保存任务与结果笔记")}}
                item{Button(onClick={focus.clearFocus();operate{confirming=ActionPending.status(d,result)}},enabled=writable && d.source!=null,modifier=Modifier.testTag("actions_complete")){Text(if(t.status=="COMPLETED")"重新打开任务" else "标记我已完成实践")};Text("状态操作只提交实践结果；标题、说明和日期请用上方保存按钮。")}
                if(d.source==null)item{OutlinedButton(onClick={operate{rebound=null;rebound=client.source(t.segment)}},enabled=writable,modifier=Modifier.testTag("actions_rebind_preview")){Text("只读核对最新来源")}}
                rebound?.let{s->item{ActionSourceBody(s,play);Button(onClick={confirming=ActionPending.source(d,s)},enabled=writable,modifier=Modifier.testTag("actions_rebind")){Text("确认改用此来源")}}}
                item{TextButton(onClick={confirming=ActionPending.delete(d)},enabled=writable,modifier=Modifier.testTag("actions_delete")){Text("删除此任务")}}
            }
            item{Spacer(Modifier.height(LocalNavigationInset.current+24.dp))}
        }
    }
    confirming?.let{p->AlertDialog(onDismissRequest={if(!busy)confirming=null},title={Text("确认${actionOperation(p)}？")},text={Column(Modifier.verticalScroll(rememberScrollState())){
        val b=p.body();Text(if(p.kind=="DELETE")"删除任务与实践事件；原视频、知识片段和复习卡保留。" else "确认当前原文、适用环境和自己的任务。服务器会再校验来源或任务版本，不会自动改写旧请求。")
        for(k in listOf("title","editedTitle","description","editedDescription","dueDate","resultNote"))if(b.has(k) && !b.isNull(k))Text(b.getString(k))
        if(p.kind=="STATUS")Text("结果为用户自报；不生成观看时长或知识掌握结论。")
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={TextButton(onClick={send(p)},enabled=writable,modifier=Modifier.testTag("actions_confirm")){Text("确认提交")}},dismissButton={TextButton(onClick={confirming=null},enabled=!busy,modifier=Modifier.testTag("actions_cancel")){Text("取消")}})}
    if(clearing)AlertDialog(onDismissRequest={clearing=false},title={Text("只清除本机记录？")},text={Text("服务器可能已完成原请求。清除不撤销服务器结果，请先刷新核对，避免重复创建。")},confirmButton={TextButton(onClick={operate{journal.discard();pending=null;corrupt=false;ready=true;clearing=false}},enabled=!busy,modifier=Modifier.testTag("actions_discard_confirm")){Text("确认清除")}},dismissButton={TextButton(onClick={clearing=false}){Text("保留记录")}})
    if(choosing)AlertDialog(onDismissRequest={if(!busy)choosing=false},title={Text("选择已保存知识片段")},text={LazyColumn(Modifier.heightIn(max=400.dp).testTag("actions_choices")){
        if(choices.isEmpty())item{Text("还没有知识片段。请在视频详情先标记一段内容。")}
        items(choices,key={it.id}){s->TextButton(onClick={choosing=false;newSource(s.id)},enabled=writable,modifier=Modifier.testTag("actions_choice_${s.id}")){Text(s.note.ifBlank{"片段 ${s.id}"},maxLines=3,overflow=TextOverflow.Ellipsis)}}
        if(choiceBefore!=null)item{TextButton(onClick={operate{val page=client.segments(choiceBefore);choices=choices+page.first;choiceBefore=page.second}},enabled=!busy,modifier=Modifier.testTag("actions_choices_more")){Text("加载更多片段")}}
    }},confirmButton={TextButton(onClick={choosing=false},enabled=!busy){Text("返回")}})
}
@Composable
private fun ActionFields(title:String,onTitle:(String)->Unit,description:String,onDescription:(String)->Unit,due:String,onDue:(String)->Unit,result:String?,onResult:(String)->Unit,enabled:Boolean){
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
        OutlinedTextField(title,onTitle,label={Text("任务标题（最多200字）")},enabled=enabled,modifier=Modifier.fillMaxWidth().testTag("actions_title_input"))
        OutlinedTextField(description,onDescription,label={Text("步骤与适用环境（最多2000字）")},enabled=enabled,modifier=Modifier.fillMaxWidth().testTag("actions_description"))
        OutlinedTextField(due,onDue,label={Text("可选截止日期 YYYY-MM-DD（北京时间）")},singleLine=true,enabled=enabled,modifier=Modifier.fillMaxWidth().testTag("actions_due"))
        if(result!=null)OutlinedTextField(result,onResult,label={Text("实践结果与完成笔记（最多2000字）")},enabled=enabled,modifier=Modifier.fillMaxWidth().testTag("actions_result"))
    }
}
@Composable
private fun ActionSourceBody(s:ActionSource,play:(VideoDestination)->Unit){
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("来源：${s.title} · 片段 ${s.segment}",Modifier.testTag("actions_source"));Text("${s.start}–${s.end}ms · 片段版本 ${s.revision}")
        TextButton(onClick={play(s.destination())},modifier=Modifier.testTag("actions_play")){Text("回看原始片段")}
        Text("以下为最多三条转写、三条 OCR 抽样窗口；没有评估语义支持。时间属于完整原句／画面，不是词级操作定位。")
        if(s.evidence.isEmpty())Text("没有可用原文/OCR，请自行回看核对；不冒充 AI 提取。")
        s.evidence.forEachIndexed{i,e->Text("${if(e.kind=="OCR")"画面文字" else "原始转写"} [${e.start}–${e.end}ms]${if(e.start<s.start || e.end>s.end)"（上下文超出所选片段）" else ""}${if(e.truncated)"（有截断）" else ""}：${e.text}",Modifier.testTag("actions_evidence_$i"))}
    }
}
