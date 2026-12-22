package com.fragpicker.android.feature.review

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
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.usage.display
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun FeynmanButton(api:JsonApi,segment:Long,play:(VideoDestination)->Unit){
    var open by rememberSaveable(segment){mutableStateOf(false)}
    TextButton(onClick={open=true},modifier=Modifier.testTag("feynman_segment_$segment")){Text("费曼复述 · 试着讲明白")}
    if(open)Dialog(onDismissRequest={open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){FeynmanRoute(api,segment,{open=false},{open=false;play(it)})}
    }
}
@Composable
internal fun FeynmanRoute(api:JsonApi,segment:Long?,close:()->Unit,play:(VideoDestination)->Unit){
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl,segment){
        val store=remember{FeynmanStore(context,api.userId,api.baseUrl)}
        val client=remember(api){FeynmanClient{m,p,b,k->api.requestExact(m,p,b,k)}}
        FeynmanScreen(client,segment,store::read,store::save,close,play)
    }
}
internal fun feynmanState(state:String)=when(state){"PENDING"->"排队中";"RUNNING"->"正在对照资料";"BUDGET_WAIT"->"等待预算";"SUCCEEDED"->"反馈待核对";"CANCELLED"->"已取消";"UNKNOWN"->"调用结果未知，不自动重发";else->"处理失败"}
private fun sourceTime(s:GenerationSource):String{
    fun at(n:Long)="${n/1000}.${(n%1000).toString().padStart(3,'0')}秒"
    return if(s.end>s.start)"${at(s.start)}–${at(s.end)}" else at(s.start)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeynmanScreen(client:FeynmanClient,initialSegment:Long?,read:()->FeynmanPending?,save:(FeynmanPending?)->Unit,close:()->Unit,play:(VideoDestination)->Unit){
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current.lifecycle;val focus=LocalFocusManager.current
    var ready by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)};var enabled by remember{mutableStateOf<Boolean?>(null)}
    var pending by remember{mutableStateOf<FeynmanPending?>(null)};var corrupt by remember{mutableStateOf(false)};var discard by remember{mutableStateOf(false)}
    var segment by rememberSaveable{mutableStateOf(initialSegment)};var text by rememberSaveable{mutableStateOf("")};var selected by rememberSaveable{mutableStateOf<Long?>(null)}
    var preview by remember{mutableStateOf<FeynmanPreview?>(null)};var consent by remember{mutableStateOf(false)};var detail by remember{mutableStateOf<FeynmanDetail?>(null)}
    var rows by remember{mutableStateOf<List<FeynmanJob>>(emptyList())};var after by remember{mutableStateOf<Long?>(null)}
    var choosing by remember{mutableStateOf(false)};var sources by remember{mutableStateOf<List<GenerationSegment>>(emptyList())};var before by remember{mutableStateOf<Long?>(null)}
    var cancelling by remember{mutableStateOf<FeynmanJob?>(null)};var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)}
    val valid=runCatching{feynmanText(text)}.isSuccess
    suspend fun loadDetail(id:Long){detail=null;val d=client.detail(id);if(selected==id){detail=d;rows=rows.map{if(it.id==id)d.job else it}}}
    suspend fun refresh(more:Boolean=false){val p=client.page(if(more)after?:0 else 0);rows=if(more)rows+p.first else p.first;after=p.second;selected?.let{loadDetail(it)}}
    fun operate(work:suspend()->Unit){if(busy)return;busy=true;error=null;scope.launch{try{work()}catch(e:CancellationException){throw e}catch(e:Exception){error=generationFailure(e)}finally{busy=false}}}
    fun send(value:FeynmanPending){if(!ready || busy)return;operate{
        save(value);pending=value
        val job=client.send(value);save(null);pending=null;selected=job.id;preview=null;consent=false
        notice=if(value.kind=="SUBMIT")"任务 ${job.id} 已提交，反馈完成后请结合原片核对。" else "取消已确认，不代表已发生的调用退款。"
        refresh()
    }}
    LaunchedEffect(Unit){busy=true
        try{try{pending=read();ready=true}catch(e:Exception){corrupt=true;throw e};enabled=client.enabled();refresh()}
        catch(e:CancellationException){throw e}catch(e:Exception){error=generationFailure(e)}finally{busy=false}
    }
    LaunchedEffect(selected,lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
        val id=selected;if(id!=null && !busy)try{loadDetail(id)}catch(e:CancellationException){throw e}catch(e:Exception){detail=null;error=generationFailure(e)}
        while(isActive){delay(3000);if(!busy && selected!=null && detail?.job?.active==true)try{loadDetail(selected!!)}catch(e:CancellationException){throw e}catch(e:Exception){detail=null;error=generationFailure(e)}}
    }}
    BackHandler{close()}
    Scaffold(topBar={TopAppBar(title={Text("费曼复述")},navigationIcon={TextButton(onClick=close){Text("返回")}})}){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("feynman_list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{Text("用自己的话讲明白，再对照原片。模型反馈是建议，不证明事实正确，也不自动评分或改变复习日期。")}
            if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            error?.let{item{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("feynman_error"))}}
            notice?.let{item{Text(it,Modifier.testTag("feynman_notice"))}}
            if(corrupt || pending!=null)item{OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(if(corrupt)"本机请求记录不可读取，写入已暂停。不会自动提交或覆盖。" else "有待确认的${if(pending!!.kind=="SUBMIT")"复述提交" else "取消"}请求。可能已被服务器收到，不自动重发或换标识。",Modifier.testTag("feynman_pending"))
                pending?.takeIf{it.kind=="SUBMIT"}?.let{Text("待确认的原话：${it.body().getString("learnerText")}");Text("重试沿用原来源和报价；若服务器此前未收到，可能首次执行这一条已确认请求。")}
                if(pending!=null)Button(onClick={send(pending!!)},enabled=ready && !busy,modifier=Modifier.testTag("feynman_retry")){Text("重试原请求")}
                TextButton(onClick={discard=true},enabled=!busy,modifier=Modifier.testTag("feynman_discard")){Text("清除本机待确认记录")}
            }}}
            if(enabled==false)item{Text("服务器尚未开启新增费曼反馈。已有任务和历史反馈仍可查看。",Modifier.testTag("feynman_disabled"))}
            item{OutlinedButton(onClick={operate{preview=null;consent=false;enabled=null;detail=null;enabled=client.enabled();refresh()}},enabled=!busy,modifier=Modifier.testTag("feynman_refresh")){Text("刷新任务与能力")}}
            item{Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("我的理解",style=MaterialTheme.typography.titleLarge)
                OutlinedButton(onClick={operate{val p=client.segments();sources=p.first;before=p.second;choosing=true}},enabled=ready && !busy && pending==null,modifier=Modifier.testTag("feynman_choose_source")){Text(segment?.let{"来源片段 $it · 重新选择"}?:"选择已保存的知识片段")}
                OutlinedTextField(text,{text=it;preview=null;consent=false},enabled=ready && !busy && pending==null,label={Text("用自己的话复述这段知识")},supportingText={Text("${text.codePointCount(0,text.length)} / 4000 字；预览会发送到服务端，确认后才调用模型")},isError=text.isNotEmpty() && !valid,minLines=3,maxLines=8,modifier=Modifier.fillMaxWidth().testTag("feynman_input"))
                Button(onClick={focus.clearFocus();operate{preview=null;consent=false;preview=client.preview(segment!!,text)}},enabled=ready && !busy && pending==null && segment!=null && valid,modifier=Modifier.testTag("feynman_preview")){Text("预览来源与费用")}
            }}
            preview?.let{p->
                item{Text("本次证据摘录",style=MaterialTheme.typography.titleMedium);Text("最多六条转写与六条 OCR，每条五百字，不代表完整视频。原句时间可能略超所选范围。")}
                items(p.sources.withIndex().toList(),key={"source_${it.index}"}){(_,s)->OutlinedCard{Column(Modifier.padding(12.dp)){Text("${if(s.kind=="OCR")"画面文字" else "语音转写"} · ${sourceTime(s)}");Text(s.text)}}}
                item{Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                    val q=p.budget.quote
                    Text("模型：${q.model}\n${if(q.priced)"每次预留估计 ${q.reserve!!.display()} ${q.currency}，不是实际账单" else "费用未配置，不代表免费"}",Modifier.testTag("feynman_quote"))
                    Text(if(p.budget.policy.enabled)"今日已准入 ${p.budget.admitted} 次，上限 ${p.budget.policy.calls}；金额上限 ${p.budget.policy.cost?.display()?:"未设置"} ${q.currency}" else "个人预算限额未开启，请按需到模型用量设置中配置。")
                    if(!p.available)Text("当前功能或供应商不可用，只展示预览，不发送模型请求。")
                    Row{Checkbox(consent,{consent=it},enabled=ready && !busy && pending==null && p.available && enabled==true,modifier=Modifier.testTag("feynman_consent"));Text("我确认以上来源和报价，允许将这次复述及证据发送给当前模型分析。")}
                    Button(onClick={send(FeynmanPending.submit(p))},enabled=ready && !busy && pending==null && enabled==true && p.available && consent && text==p.explanation && segment==p.segment,modifier=Modifier.testTag("feynman_submit")){Text("确认并发送这次复述")}
                }}
            }
            item{Text("复述任务",style=MaterialTheme.typography.titleLarge)}
            if(rows.isEmpty() && !busy)item{Text("暂无复述任务。先选择一条知识片段，用自己的话试着讲一遍。",Modifier.testTag("feynman_empty"))}
            items(rows,key={"job_${it.id}"}){j->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                Text("任务 ${j.id} · ${feynmanState(j.state)}")
                TextButton(onClick={selected=j.id;operate{loadDetail(j.id)}},enabled=!busy,modifier=Modifier.testTag("feynman_job_${j.id}")){Text("查看原话与反馈")}
                if(j.active)TextButton(onClick={cancelling=j},enabled=ready && !busy && pending==null,modifier=Modifier.testTag("feynman_cancel_${j.id}")){Text("取消任务")}
            }}}
            if(after!=null)item{TextButton(onClick={operate{refresh(true)}},enabled=!busy,modifier=Modifier.testTag("feynman_more")){Text("加载更多任务")}}
            detail?.let{d->
                item{Text("任务 ${d.job.id} · ${feynmanState(d.job.state)}",style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("feynman_detail_state"));Text("任务记录与来源状态以最近一次读取为准；刷新失败时隐藏反馈。");if(d.job.charges)Text("可能已发生模型调用，取消或结果未知不代表免费，不会自动重新生成。")
                    d.job.error?.let{Text("任务原因：$it")}}
                d.explanation?.let{original->item{OutlinedCard{Column(Modifier.padding(12.dp)){Text("当时的原话");Text(original,Modifier.testTag("feynman_original"));TextButton(onClick={segment=d.job.segment;text=original;preview=null;consent=false},enabled=ready && !busy && pending==null,modifier=Modifier.testTag("feynman_reuse")){Text("用原话继续完善，不会自动提交")}}}}}
                if(d.evidence in setOf("STALE","INVALID_RESPONSE","INVALID_SNAPSHOT"))item{Text("来源或记录已变化，旧反馈已隐藏。请重新核对来源，不会自动重发。",Modifier.testTag("feynman_stale"))}
                d.feedback?.let{f->
                    item{Text("以下仅校验了逐字引用，语义建议仍须对照原片核对。",Modifier.testTag("feynman_feedback_notice"));if(f.status=="INSUFFICIENT_FOR_FEEDBACK")Text("资料不足，暂无足够反馈，不表示已经掌握。",Modifier.testTag("feynman_insufficient"))}
                    for((label,key,values) in listOf(Triple("模型建议已覆盖","covered",f.covered),Triple("建议补充的要点","missing",f.missing),Triple("需要核对的表述","checking",f.checking))){
                        if(values.isNotEmpty())item{Text(label,style=MaterialTheme.typography.titleMedium)}
                        items(values.withIndex().toList(),key={"feedback_${key}_${it.index}"}){(index,v)->OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Text(v.feedback,Modifier.testTag("feynman_feedback_${key}_$index"));Text("原文依据：${v.quote}");v.learnerQuote?.let{Text("对应复述：$it")};Text("${if(v.source.kind=="OCR")"画面文字" else "语音转写"} · ${sourceTime(v.source)}")
                            TextButton(onClick={play(v.destination(d.job.video))},modifier=Modifier.testTag("feynman_play_${key}_$index")){Text("回看这条依据")}
                        }}}
                    }
                    item{Text(when(f.suggestion){"REVISIT_SOURCE"->"建议先回看遗漏或待核对的依据。";"FOLLOW_EXISTING_SCHEDULE"->"可沿用现有复习安排；本页未更改调度。";else->"请人工回看原片，补足资料后再复述。"})}
                }
            }
            item{Spacer(Modifier.height(LocalNavigationInset.current+24.dp))}
        }
    }
    if(choosing)AlertDialog(onDismissRequest={choosing=false},title={Text("选择知识片段")},text={Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState())){
        if(sources.isEmpty())Text("还没有保存的片段，请先在视频详情中标记时间和笔记。")
        sources.forEach{s->TextButton(onClick={segment=s.id;preview=null;consent=false;choosing=false},modifier=Modifier.testTag("feynman_source_${s.id}")){Text("片段 ${s.id} · ${s.note.ifBlank{"已保存知识"}}",maxLines=3,overflow=TextOverflow.Ellipsis)}}
        if(before!=null)TextButton(onClick={operate{val p=client.segments(before);sources=sources+p.first;before=p.second}},enabled=!busy){Text("更多知识片段")}
    }},confirmButton={TextButton(onClick={choosing=false}){Text("关闭")}})
    cancelling?.let{j->AlertDialog(onDismissRequest={cancelling=null},title={Text("取消这条复述任务？")},text={Text("已发生的调用仍可能计费。取消不会删除原视频或笔记，也不代表供应商退款。")},confirmButton={TextButton(onClick={cancelling=null;send(FeynmanPending.cancel(j))},enabled=!busy,modifier=Modifier.testTag("feynman_cancel_confirm")){Text("确认取消")}},dismissButton={TextButton(onClick={cancelling=null}){Text("保留任务")}})}
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("只清除本机待确认记录？")},text={Text("服务器可能已经收到请求。此操作不撤销服务器任务；新建前请刷新核对。")},confirmButton={TextButton(onClick={operate{save(null);pending=null;corrupt=false;ready=true;discard=false;preview=null;consent=false;enabled=client.enabled();refresh()}},enabled=!busy,modifier=Modifier.testTag("feynman_discard_confirm")){Text("确认清除本机记录")}},dismissButton={TextButton(onClick={discard=false}){Text("继续保留")}})
}
