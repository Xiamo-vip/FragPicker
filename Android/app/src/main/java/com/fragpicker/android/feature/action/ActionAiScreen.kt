package com.fragpicker.android.feature.action

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.review.GenerationSegment
import com.fragpicker.android.feature.review.generationFailure
import com.fragpicker.android.feature.review.jobState
import com.fragpicker.android.feature.usage.UsageScreen
import com.fragpicker.android.feature.usage.display
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun ActionAiRoute(api:JsonApi,segment:Long?,close:()->Unit,play:(VideoDestination)->Unit,openTask:(Long)->Unit){
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl,segment){
        val client=remember(api){ActionAiClient{m,p,b,k->api.requestExact(m,p,b,k)}}
        val journal=remember{ActionAiStore(context,api.userId,api.baseUrl)}
        var usage by rememberSaveable{mutableStateOf(false)}
        if(usage)UsageScreen(api.userId,{m,p,b->api.requestExact(m,p,b)},{usage=false})
        else ActionAiScreen(client,journal,segment,close,play,openTask,{usage=true})
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionAiScreen(client:ActionAiClient,journal:ActionAiJournal,initialSegment:Long?,close:()->Unit,play:(VideoDestination)->Unit,openTask:(Long)->Unit,usage:()->Unit={}){
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current.lifecycle
    var ready by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)};var corrupt by remember{mutableStateOf(false)}
    var enabled by remember{mutableStateOf<Boolean?>(null)};var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)}
    var pending by remember{mutableStateOf<ActionAiPending?>(null)};var epoch by remember{mutableLongStateOf(0)}
    var segment by rememberSaveable{mutableStateOf(initialSegment)};var goal by rememberSaveable{mutableStateOf("")}
    var preview by remember{mutableStateOf<ActionAiPreview?>(null)};var consent by remember{mutableStateOf(false)}
    var rows by remember{mutableStateOf<List<ActionAiJob>>(emptyList())};var after by remember{mutableStateOf<Long?>(null)}
    var selected by rememberSaveable{mutableStateOf<Long?>(null)};var detail by remember{mutableStateOf<ActionAiDetail?>(null)}
    var saved by rememberSaveable{mutableStateOf(mapOf<String,Long>())}
    var choosing by remember{mutableStateOf(false)};var choices by remember{mutableStateOf<List<GenerationSegment>>(emptyList())};var before by remember{mutableStateOf<Long?>(null)}
    var editing by remember{mutableStateOf<Pair<ActionAiDetail,Int>?>(null)};var cancelling by remember{mutableStateOf<ActionAiJob?>(null)};var clearing by remember{mutableStateOf(false)}
    fun readJournal(){try{pending=journal.read();corrupt=false;ready=true}catch(e:Exception){corrupt=true;ready=true;throw e}}
    suspend fun refresh(more:Boolean=false){
        enabled=client.enabled();val page=client.page(if(more)after?:0 else 0);rows=if(more)(rows+page.first).distinctBy{it.id} else page.first;after=page.second
        selected?.let{detail=null;val latest=client.detail(it);detail=latest;rows=rows.map{j->if(j.id==latest.job.id && j.revision<=latest.job.revision)latest.job else j}}
    }
    fun operate(work:suspend()->Unit){if(busy)return;epoch++;busy=true;error=null;scope.launch{try{work()}catch(e:CancellationException){throw e}catch(e:Exception){error=generationFailure(e)}finally{busy=false}}}
    fun send(p:ActionAiPending){if(!ready || busy || corrupt)return
        operate{
            journal.put(p);pending=p
            val sent=client.send(p)
            // Keep the acknowledgement journal intact if any local persistence operation fails.
            journal.acknowledge(p);pending=null;consent=false;editing=null;cancelling=null
            sent.task?.let{saved=saved+("${p.target}:${p.body().getInt("candidateIndex")}" to it.task.id)}
            sent.job?.let{selected=it.id}
            notice=when(p.kind){"SUBMIT"->"生成请求已确认；草案仍需逐条审核，尚未创建任务。";"APPROVE"->"已创建待实践任务；未计为完成或掌握。";else->"取消已确认，已发生的供应商调用可能计费。"}
            refresh()
        }
    }
    val writable=ready && !busy && !corrupt && pending==null
    LaunchedEffect(Unit){busy=true;try{
        try{readJournal()}catch(e:Exception){error="本机请求记录损坏，暂停写入。"}
        refresh()
    }catch(e:CancellationException){throw e}catch(e:Exception){error=generationFailure(e)}finally{busy=false}}
    // Read-only, foreground-only polling. Epoch + job/revision checks reject late responses after a mutation or selection change.
    LaunchedEffect(selected,busy,detail?.job?.active){
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){var attempts=0
            while(isActive && attempts++<100 && detail?.job?.active==true){delay(3000)
                val id=selected;val token=epoch
                if(!busy && id!=null)try{val latest=client.detail(id)
                    if(token==epoch && selected==id && !busy && latest.job.revision>=(detail?.job?.revision?:0)){detail=latest;rows=rows.map{j->if(j.id==latest.job.id && j.revision<=latest.job.revision)latest.job else j}}
                }catch(e:CancellationException){throw e}catch(e:Exception){if(token==epoch && selected==id){detail=null;error=generationFailure(e)}}
            }
        }
    }
    BackHandler{close()}
    Scaffold(topBar={TopAppBar(title={Text("模型提炼行动")},navigationIcon={TextButton(onClick=close){Text("返回")}})}){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(bottom=LocalNavigationInset.current).imePadding().testTag("action_ai_list"),contentPadding=PaddingValues(start=20.dp,end=20.dp,top=20.dp,bottom=24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{Text("先核对原文与费用，再确认调用；草案经你编辑和第二次确认才创建任务。生成、采纳都不算实践完成。")}
            if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            error?.let{item{Text(it,Modifier.testTag("action_ai_error"),color=MaterialTheme.colorScheme.error)}}
            notice?.let{item{Text(it,Modifier.testTag("action_ai_notice"))}}
            if(corrupt || pending!=null)item{OutlinedCard{Column(Modifier.padding(12.dp)){
                Text(if(corrupt)"本机记录损坏，暂停写入，不覆盖原记录。" else "有待确认的 ${pending!!.kind} 请求，服务器可能已收到。不会自动重发。",Modifier.testTag("action_ai_pending"))
                pending?.let{p->Text("片段 ${p.segment} · 请求目标 ${p.target}");TextButton(onClick={send(p)},enabled=ready && !busy && !corrupt,modifier=Modifier.testTag("action_ai_retry")){Text("重试同一原请求")}}
                TextButton(onClick={clearing=true},enabled=!busy,modifier=Modifier.testTag("action_ai_discard")){Text("清除本机待确认记录")}
            }}}
            item{OutlinedButton(onClick={operate{readJournal();preview=null;consent=false;detail=null;refresh()}},enabled=!busy,modifier=Modifier.testTag("action_ai_refresh")){Text("刷新状态（不重发生成）")}}
            item{TextButton(onClick=usage,modifier=Modifier.testTag("action_ai_usage")){Text("查看全库用量与预算设置")}}
            if(ready && enabled==false)item{Text("模型行动功能当前未启用，仍可查看已有任务与手动实践；预览不调用模型。",Modifier.testTag("action_ai_disabled"))}
            item{Text("当前片段：${segment?:"尚未选择"}");OutlinedButton(onClick={operate{val p=client.segments();choices=p.first;before=p.second;choosing=true}},enabled=!busy,modifier=Modifier.testTag("action_ai_choose")){Text("选择已保存知识片段")}}
            item{OutlinedTextField(goal,onValueChange={if(!busy){goal=it;preview=null;consent=false}},label={Text("练习方向（可选，最多1000字）")},enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("action_ai_goal"))}
            item{Button(onClick={segment?.let{id->operate{preview=null;consent=false;preview=client.preview(id,goal)}}},enabled=!busy && segment!=null,modifier=Modifier.testTag("action_ai_preview")){Text("只读预览来源与费用")}}
            preview?.let{p->
                item{Text("片段 ${p.segment} · ${p.start}–${p.end} ms · 来源版本 ${p.revision}\n仅选取最多3条转写和3条OCR，每条500字，并非完整内容。无效来源排除 ${p.excluded}。未自动判定语义支持。",Modifier.testTag("action_ai_scope"))}
                items(p.sources.indices.toList(),key={"source_$it"}){i->val s=p.sources[i];OutlinedCard{Column(Modifier.padding(12.dp)){
                    Text("${s.kind} · ${s.start}–${s.end} ms${if(s.truncated)" · 已截断" else ""}");Text(s.text,Modifier.testTag("action_ai_source_$i"))
                    TextButton(onClick={play(VideoDestination(p.video,s.start,s.end.takeIf{it>s.start}))},modifier=Modifier.testTag("action_ai_source_play_$i")){Text("回看来源")}
                }}}
                item{val b=p.budget;Text("模型 ${b.quote.model}\n${if(b.quote.priced)"单次预留 ${b.quote.reserve!!.display()} ${b.quote.currency} · 输入/输出每百万 token ${b.quote.inputRate!!.display()}/${b.quote.outputRate!!.display()}" else "未配置价格：费用未知，不等于免费"}\n北京时间 ${b.day}：已准入 ${b.admitted} 次，已占用 ${b.committed.display()}\n预算${if(b.policy.enabled)"已启用 · 每日 ${b.policy.calls} 次 · 金额上限 ${b.policy.cost?.display()?:"未设"} ${b.policy.currency}" else "未启用"}${if(b.policy.blocked)" · 当前已阻止新调用" else ""}",Modifier.testTag("action_ai_cost"))}
                item{Row{Checkbox(consent,{consent=it},enabled=writable,modifier=Modifier.testTag("action_ai_consent"));Text("我已核对上述来源和费用，确认生成待审核草案。")}}
                item{Button(onClick={send(ActionAiPending.submit(p))},enabled=writable && enabled==true && p.available && !p.budget.policy.blocked && consent,modifier=Modifier.testTag("action_ai_submit")){Text("确认调用模型生成草案")}}
            }
            item{Text("全库生成历史（不限于当前片段）",style=MaterialTheme.typography.titleMedium)}
            if(rows.isEmpty() && !busy && error==null)item{Text("暂无模型行动草案。",Modifier.testTag("action_ai_empty"))}
            items(rows,key={"job_${it.id}"}){j->OutlinedButton(onClick={selected=j.id;detail=null;operate{val latest=client.detail(j.id);detail=latest;rows=rows.map{row->if(row.id==latest.job.id && row.revision<=latest.job.revision)latest.job else row}}},enabled=!busy,modifier=Modifier.testTag("action_ai_job_${j.id}")){Text("任务 ${j.id} · 片段 ${j.segment} · ${jobState(j.state)}")}}
            if(after!=null)item{TextButton(onClick={operate{refresh(true)}},enabled=!busy,modifier=Modifier.testTag("action_ai_more")){Text("更多生成记录")}}
            detail?.let{d->
                item{Text("任务 ${d.job.id} · ${jobState(d.job.state)}\n${if(d.job.charges)"可能已发生调用费用；未知结果不自动重发。" else "尚未记录供应商调用。"}${d.job.error?.let{"\n错误：$it"}?:""}",Modifier.testTag("action_ai_status"))}
                if(d.job.active)item{TextButton(onClick={cancelling=d.job},enabled=writable,modifier=Modifier.testTag("action_ai_cancel_job")){Text("取消剩余生成")}}
                if(d.evidence!="CURRENT")item{Text(when(d.evidence){"STALE"->"来源已变化，旧草案与引文已隐藏。请重新预览并明确确认新的生成请求。";"INVALID_RESPONSE"->"模型输出未通过验证，没有可采纳草案。";"INVALID_SNAPSHOT"->"来源快照无效，草案不可用。";else->"尚无已验证完成的草案。"},Modifier.testTag("action_ai_evidence_status"))}
                if(d.evidence=="CURRENT" && d.candidates.isEmpty())item{Text("未提取到行动建议；不会凭空创建任务。",Modifier.testTag("action_ai_no_suggestion"))}
                items(d.candidates,key={"candidate_${d.job.id}_${it.index}"}){c->OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text(c.title,style=MaterialTheme.typography.titleMedium);Text(c.defaultDescription());Text("原始依据（仅验证完整窗口文字一致，未证明建议必然成立）：");Text(c.quote,Modifier.testTag("action_ai_quote_${c.index}"))
                    TextButton(onClick={play(c.destination(d.job.video))},modifier=Modifier.testTag("action_ai_play_${c.index}")){Text("回看对应片段")}
                    val task=saved["${d.job.id}:${c.index}"]
                    if(task!=null)TextButton(onClick={openTask(task)},modifier=Modifier.testTag("action_ai_open_${c.index}")){Text("打开实践任务 $task")}
                    else Button(onClick={editing=d to c.index},enabled=writable,modifier=Modifier.testTag("action_ai_edit_${c.index}")){Text("编辑并审核此草案")}
                }}}
            }
        }
    }
    if(choosing)AlertDialog(onDismissRequest={choosing=false},title={Text("选择已保存片段")},text={LazyColumn(Modifier.heightIn(max=400.dp)){
        items(choices,key={it.id}){s->TextButton(onClick={segment=s.id;preview=null;consent=false;choosing=false},modifier=Modifier.testTag("action_ai_choice_${s.id}")){Text("片段 ${s.id} · ${s.note.ifBlank{"无笔记"}}")}}
        if(before!=null)item{TextButton(onClick={operate{val p=client.segments(before);choices=(choices+p.first).distinctBy{it.id};before=p.second}},enabled=!busy,modifier=Modifier.testTag("action_ai_choices_more")){Text("更多片段")}}
    }},confirmButton={TextButton(onClick={choosing=false}){Text("关闭")}})
    editing?.let{(d,i)->key(d.job.id,i){val c=d.candidates[i];var title by rememberSaveable{mutableStateOf(c.title)};var description by rememberSaveable{mutableStateOf(c.defaultDescription())};var due by rememberSaveable{mutableStateOf("")};var approved by remember{mutableStateOf(false)};var invalid by remember{mutableStateOf<String?>(null)}
        AlertDialog(onDismissRequest={if(!busy)editing=null},title={Text("人工审核 · 创建待实践任务")},text={LazyColumn(Modifier.heightIn(max=420.dp).testTag("action_ai_editor"),verticalArrangement=Arrangement.spacedBy(8.dp)){
            item{Text("条件与步骤均是模型提议，请对照原文核对；确认不会标记任务已完成。");Text(c.quote)}
            item{OutlinedTextField(title,{title=it;approved=false},label={Text("任务标题")},enabled=!busy,modifier=Modifier.testTag("action_ai_title"))}
            item{OutlinedTextField(description,{description=it;approved=false},label={Text("条件与实践步骤")},enabled=!busy,modifier=Modifier.testTag("action_ai_description"))}
            item{OutlinedTextField(due,{due=it;approved=false},label={Text("截止 YYYY-MM-DD（可选）")},enabled=!busy,modifier=Modifier.testTag("action_ai_due"))}
            item{Row{Checkbox(approved,{approved=it},enabled=!busy,modifier=Modifier.testTag("action_ai_approve_consent"));Text("我已核对来源、适用条件与编辑内容。")}}
            invalid?.let{item{Text(it,color=MaterialTheme.colorScheme.error)}}
        }},confirmButton={Button(onClick={try{val p=ActionAiPending.approve(d,i,title,description,due);send(p)}catch(e:Exception){invalid="检查标题、步骤长度与日期格式。"}},enabled=writable && approved,modifier=Modifier.testTag("action_ai_approve")){Text("确认创建待实践任务")}},dismissButton={TextButton(onClick={editing=null},enabled=!busy,modifier=Modifier.testTag("action_ai_editor_close")){Text("关闭")}})
    }}
    cancelling?.let{j->AlertDialog(onDismissRequest={cancelling=null},title={Text("确认取消生成？")},text={Text("取消不会撤回已发给供应商的调用，也不代表退款。")},confirmButton={TextButton(onClick={send(ActionAiPending.cancel(j))},enabled=writable,modifier=Modifier.testTag("action_ai_cancel_confirm")){Text("确认取消")}},dismissButton={TextButton(onClick={cancelling=null}){Text("保留任务")}})}
    if(clearing)AlertDialog(onDismissRequest={clearing=false},title={Text("清除本机记录？")},text={Text("不会撤回服务器上的生成、费用或实践任务。请先核对历史，重新提交可能产生新调用。")},confirmButton={TextButton(onClick={operate{journal.discard();pending=null;corrupt=false;ready=true;clearing=false}},enabled=!busy,modifier=Modifier.testTag("action_ai_discard_confirm")){Text("确认仅清除本机记录")}},dismissButton={TextButton(onClick={clearing=false}){Text("保留")}})
}
