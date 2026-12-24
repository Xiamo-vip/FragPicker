package com.fragpicker.android.feature.review

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.usage.display
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun GenerateReviewButton(api:JsonApi,segment:Long,openVideo:(VideoDestination)->Unit){
    var open by rememberSaveable(segment){mutableStateOf(false)}
    TextButton(onClick={open=true},modifier=Modifier.testTag("generate_review_$segment")){Text("AI 出题 · 先核对来源")}
    if(open)Dialog(onDismissRequest={open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){ReviewGenerationRoute(api,segment,{open=false},{open=false;openVideo(it)})}
    }
}
@Composable
internal fun ReviewGenerationRoute(api:JsonApi,segment:Long?,close:()->Unit,play:(VideoDestination)->Unit){
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl,segment){
        val store=remember{ReviewGenerationStore(context,api.userId,api.baseUrl)}
        val client=remember(api){ReviewGenerationClient{m,p,b,k->api.requestExact(m,p,b,k)}}
        ReviewGenerationScreen(client,segment,store::read,store::save,close,play)
    }
}
internal fun generationFailure(e:Exception):String=if(e is AuthApiFailure && e.status==409)"任务、来源或报价已变化。请刷新核对；待确认写入不会自动改成新请求。" else failureMessage(e)
internal fun jobState(state:String)=when(state){"PENDING"->"排队中";"RUNNING"->"正在生成";"BUDGET_WAIT"->"等待预算";"SUCCEEDED"->"草稿待审核";"CANCELLED"->"已取消";"UNKNOWN"->"调用结果未知，不自动重发";else->"任务失败"}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReviewGenerationScreen(client:ReviewGenerationClient,initialSegment:Long?,read:()->GenerationPending?,save:(GenerationPending?)->Unit,close:()->Unit,play:(VideoDestination)->Unit){
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current.lifecycle
    var ready by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)};var enabled by remember{mutableStateOf<Boolean?>(null)}
    var pending by remember{mutableStateOf<GenerationPending?>(null)};var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)}
    var rows by remember{mutableStateOf<List<GenerationJob>>(emptyList())};var after by remember{mutableStateOf<Long?>(null)}
    var savedDrafts by rememberSaveable{mutableStateOf(mapOf<String,Long>())}
    var selected by rememberSaveable{mutableStateOf<Long?>(null)};var detail by remember{mutableStateOf<GenerationDetail?>(null)}
    var preview by remember{mutableStateOf<GenerationPreview?>(null)};var consent by remember{mutableStateOf(false)}
    var editing by remember{mutableStateOf<Pair<GenerationDetail,Int>?>(null)};var cancelling by remember{mutableStateOf<GenerationJob?>(null)};var discard by remember{mutableStateOf(false)}
    var choosing by remember{mutableStateOf(false)};var segments by remember{mutableStateOf<List<GenerationSegment>>(emptyList())};var before by remember{mutableStateOf<Long?>(null)}
    suspend fun refresh(more:Boolean=false){
        val page=client.page(if(more)after?:0 else 0);rows=if(more)rows+page.first else page.first;after=page.second
        selected?.let{detail=null;detail=client.detail(it)}
    }
    fun operate(work:suspend()->Unit){if(busy)return;busy=true;error=null;scope.launch{try{work()}catch(e:CancellationException){throw e}catch(e:Exception){error=generationFailure(e)}finally{busy=false}}}
    fun send(value:GenerationPending,prepared:()->Unit={}) {
        if(!ready || busy) { return }
        operate {
            save(value)
            pending=value
            prepared()
            val id=client.send(value)
            save(null)
            pending=null
            if(value.kind=="APPROVE") {
                savedDrafts=savedDrafts+("${value.target}:${value.body().getLong("draftIndex")}" to id)
            }
            notice=when(value.kind){"APPROVE"->"卡片 $id 已保存，可返回主动复习。";"CANCEL"->"任务取消已确认；不代表供应商退款。";else->"任务 $id 已提交，生成完成后请逐题核对。"}
            if(value.kind!="APPROVE") { selected=id }
            refresh()
        }
    }
    LaunchedEffect(Unit){busy=true;try{
        pending=read();ready=true;enabled=client.enabled();refresh()
        if(initialSegment!=null){preview=client.preview(initialSegment);consent=false}
    }catch(e:CancellationException){throw e}catch(e:Exception){error=generationFailure(e)}finally{busy=false}}
    LaunchedEffect(selected,busy){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){while(isActive){delay(3000)
        val id=selected;if(!busy && id!=null && detail?.job?.active==true)try{detail=client.detail(id)}catch(e:CancellationException){throw e}catch(e:Exception){detail=null;error=generationFailure(e)}
    }}}
    BackHandler{close()}
    Scaffold(topBar={TopAppBar(title={Text("AI 出题与草稿")},navigationIcon={TextButton(onClick=close){Text("返回")}})}){padding->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("先确认资料与费用，再调用模型。题目是待审核草稿，不代表已证实正确或已经掌握。")
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("generation_error"))}
            notice?.let{Text(it,Modifier.testTag("generation_notice"))}
            pending?.let{p->
                Text("有待确认${when(p.kind){"SUBMIT"->"生成";"APPROVE"->"保存卡片";else->"取消"}}请求（来源片段 ${p.segment}）。不会自动重发或换 UUID。",Modifier.testTag("generation_pending"))
                Button(onClick={send(p)},enabled=ready && !busy,modifier=Modifier.testTag("generation_retry")){Text("重试原请求")}
                TextButton(onClick={discard=true},enabled=!busy){Text("放弃本机待确认请求")}
            }
            if(enabled==false)Text("后端尚未开启新增 AI 出题。已有任务和有效草稿仍可查看、审核。",Modifier.testTag("generation_disabled"))
            OutlinedButton(onClick={operate{enabled=null;consent=false;val source=preview?.segment;preview=null;detail=null;enabled=client.enabled();refresh();if(source!=null)preview=client.preview(source)}},enabled=!busy,modifier=Modifier.testTag("generation_refresh")){Text("刷新任务与能力")}
            OutlinedButton(onClick={operate{val p=client.segments();segments=p.first;before=p.second;choosing=true}},enabled=!busy && ready && pending==null,modifier=Modifier.testTag("generation_choose_source")){Text("选择已保存的知识片段")}
            preview?.let{p->
                Text("来源片段 ${p.segment} · 视频 ${p.video}",style=MaterialTheme.typography.titleMedium)
                Text("以下只采样最多六条转写和六条 OCR，每条最多五百字，并非完整视频。")
                p.sources.forEach{Text("${it.kind} · ${it.start}–${it.end} ms\n${it.text}")}
                val q=p.budget.quote
                Text("模型：${q.model}\n${if(q.priced)"每次请求预留估计 ${q.reserve!!.display()} ${q.currency}（非实际账单）" else "费用未知，不按免费处理"}",Modifier.testTag("generation_quote"))
                Text(if(p.budget.policy.enabled)"今日已用 ${p.budget.admitted} 次 / 上限 ${p.budget.policy.calls} 次；费用上限 ${p.budget.policy.cost?.display()?:"未设置"} ${p.budget.policy.currency}" else "个人预算限额尚未启用，请按需在用量设置中配置。")
                Row{Checkbox(consent,{consent=it},enabled=!busy && pending==null,modifier=Modifier.testTag("generation_consent"));Text("我确认以上来源和当前模型报价，允许提交这一条出题任务。")}
                Button(onClick={send(GenerationPending.submit(p)){preview=null;consent=false}},enabled=enabled==true && q.providerEnabled && consent && ready && !busy && pending==null,modifier=Modifier.testTag("generation_submit")){Text("确认并生成草稿")}
            }
            rows.forEach{job->OutlinedCard(Modifier.fillMaxWidth()){
                Column(Modifier.padding(12.dp)){
                    Text("任务 ${job.id} · ${jobState(job.state)} · 片段 ${job.segment}")
                    TextButton(onClick={operate{selected=job.id;detail=null;detail=client.detail(job.id)}},enabled=!busy,modifier=Modifier.testTag("generation_job_${job.id}")){Text("查看任务与草稿")}
                    if(job.active)TextButton(onClick={cancelling=job},enabled=ready && !busy && pending==null,modifier=Modifier.testTag("generation_cancel_${job.id}")){Text("取消任务")}
                }
            }}
            if(rows.isEmpty() && !busy)Text("暂无出题任务。也可从视频详情 → 笔记 → 已保存片段开始。",Modifier.testTag("generation_empty"))
            if(after!=null)TextButton(onClick={operate{refresh(true)}},enabled=!busy){Text("加载更多任务")}
            detail?.let{d->
                Text("任务 ${d.job.id}：${jobState(d.job.state)}",Modifier.testTag("generation_state"))
                if(d.job.charges)Text("可能已发生模型调用；结果未知时不自动重发，请到用量页面核对。")
                d.job.error?.let{Text("任务原因：$it")}
                if(d.evidence=="STALE" || d.evidence=="INVALID_RESPONSE")Text("来源或响应已变化，旧草稿已隐藏；请重新预览，不会自动创建新任务。",Modifier.testTag("generation_stale"))
                if(d.evidence=="CURRENT" && d.drafts.isEmpty())Text("现有资料未生成可审核题目，不强行补题。",Modifier.testTag("generation_no_drafts"))
                d.drafts.forEachIndexed{index,c->OutlinedCard(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        val card=c.card(d.job,index);Text(card.question,Modifier.testTag("generation_draft_$index"));ReviewCardContext(card);Text("参考答案：${card.answer}")
                        Text("来源 ${c.source.kind} · ${c.source.start}–${c.source.end} ms\n引文：${c.body().getString("quote")}")
                        TextButton(onClick={play(VideoDestination(d.job.video,c.source.start,if(c.source.end>c.source.start)c.source.end else null))}){Text("回看这道题的依据")}
                        Button(onClick={editing=d to index},enabled=ready && !busy && pending==null && savedDrafts["${d.job.id}:$index"]==null,modifier=Modifier.testTag("generation_review_$index")){Text(savedDrafts["${d.job.id}:$index"]?.let{"已保存卡片 $it"}?:"审核或修改后保存")}
                    }
                }}
            }
            Spacer(Modifier.height(LocalNavigationInset.current+24.dp))
        }
    }
    if(choosing)AlertDialog(onDismissRequest={choosing=false},title={Text("选择知识片段")},text={Column(Modifier.verticalScroll(rememberScrollState())){
        if(segments.isEmpty())Text("还没有已保存的片段，请先在视频详情中标记时间并写笔记。")
        segments.forEach{s->TextButton(onClick={operate{preview=client.preview(s.id);consent=false;choosing=false}},enabled=!busy,modifier=Modifier.testTag("generation_source_${s.id}")){Text("片段 ${s.id} · ${s.note.ifBlank{"已保存知识"}}")}}
        if(before!=null)TextButton(onClick={operate{val p=client.segments(before);segments=segments+p.first;before=p.second}},enabled=!busy){Text("更多知识片段")}
    }},confirmButton={TextButton(onClick={choosing=false}){Text("关闭")}})
    cancelling?.let{j->AlertDialog(onDismissRequest={cancelling=null},title={Text("取消这条任务？")},text={Text("已经发生的调用仍可能计费，取消不会自动退款；不会删除已有学习卡片。")},confirmButton={TextButton(onClick={send(GenerationPending.cancel(j)){cancelling=null}},enabled=!busy,modifier=Modifier.testTag("generation_cancel_confirm")){Text("确认取消")}},dismissButton={TextButton(onClick={cancelling=null}){Text("保留任务")}})}
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("放弃本机待确认请求？")},text={Text("服务器可能已经收到操作。放弃只清除本机请求，不撤销服务器任务或卡片；新建前请先刷新核对。")},confirmButton={TextButton(onClick={try{save(null);pending=null;discard=false}catch(e:Exception){error=generationFailure(e)}},modifier=Modifier.testTag("generation_discard_confirm")){Text("确认放弃")}},dismissButton={TextButton(onClick={discard=false}){Text("继续保留")}})
    editing?.let{(d,index)->key(d.job.id,d.job.revision,index){GenerationDraftEditor(d,index,busy,{editing=null}){edited->send(GenerationPending.approve(d.job,index,edited)){editing=null}}}}
}

@Composable
internal fun GenerationDraftEditor(detail:GenerationDetail,index:Int,busy:Boolean,close:()->Unit,save:(String)->Unit){
    val candidate=detail.drafts[index];val card=candidate.card(detail.job,index)
    ReviewCandidateEditor(candidate,card,busy,close){q,a,o,c,code->save(candidate.edited(detail.job,index,q,a,o,c,code))}
}

/** Shared six-kind editor; callers bind immutable provenance and validate before journaling. */
@Composable
internal fun ReviewCandidateEditor(candidate:GenerationCandidate,card:StudyCard,busy:Boolean,close:()->Unit,operationError:String?=null,
    save:(String,String,List<String>,Int?,String?)->Unit){
    var question by rememberSaveable{mutableStateOf(card.question)};var answer by rememberSaveable{mutableStateOf(card.answer)}
    var options by rememberSaveable{mutableStateOf(card.options)};var correct by rememberSaveable{mutableStateOf(card.correctIndex)};var code by rememberSaveable{mutableStateOf(card.code?:"")}
    var checked by rememberSaveable{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text("审核复习草稿")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("请对照原始资料核对答案。不会将审核标记当作模型语义证明。")
        Text("原文依据：${candidate.body().getString("quote")}")
        OutlinedTextField(question,{if(it.codePointCount(0,it.length)<=500)question=it;checked=false},label={Text("问题")},enabled=!busy,modifier=Modifier.testTag("generation_edit_question"))
        if(card.kind=="MULTIPLE_CHOICE")options.forEachIndexed{i,value->Row{
            RadioButton(correct==i,{correct=i;checked=false},enabled=!busy,modifier=Modifier.testTag("generation_correct_$i"))
            OutlinedTextField(value,{v->if(v.codePointCount(0,v.length)<=300)options=options.mapIndexed{n,s->if(n==i)v else s};checked=false},label={Text("选项 ${i+1}")},enabled=!busy,modifier=Modifier.testTag("generation_edit_option_$i"))
        }}else if(card.kind=="TRUE_FALSE")Row{listOf("TRUE" to "正确","FALSE" to "错误").forEach{(v,label)->RadioButton(answer==v,{answer=v;checked=false},enabled=!busy);Text(label)}}
        else OutlinedTextField(answer,{if(it.codePointCount(0,it.length)<=2000)answer=it;checked=false},label={Text("答案")},enabled=!busy,modifier=Modifier.testTag("generation_edit_answer"))
        if(card.kind=="CODE_UNDERSTANDING")OutlinedTextField(code,{if(it.codePointCount(0,it.length)<=500)code=it;checked=false},label={Text("来源代码")},enabled=!busy,modifier=Modifier.testTag("generation_edit_code"))
        Row{Checkbox(checked,{checked=it},enabled=!busy,modifier=Modifier.testTag("generation_approve_consent"));Text("我已核对原始资料和本题答案，确认保存。")}
        operationError?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("generation_operation_error"))}
        error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("generation_edit_error"))}
    }},confirmButton={Button(onClick={try{val answerValue=if(card.kind=="MULTIPLE_CHOICE")options.getOrNull(correct?:-1)?:throw IllegalArgumentException("Missing correct option") else answer
        save(question,answerValue,options,correct,if(card.kind=="CODE_UNDERSTANDING")code else null)
    }catch(e:Exception){error="题目格式或引文不匹配，请检查选项、填空、代码及答案。"}},enabled=checked && !busy,modifier=Modifier.testTag("generation_approve")){Text("确认保存学习卡片")}},dismissButton={TextButton(onClick=close,enabled=!busy){Text("取消")}})
}
