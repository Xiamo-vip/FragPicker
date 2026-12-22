package com.fragpicker.android.feature.plan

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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.*
import com.fragpicker.android.feature.review.StudyCard
import com.fragpicker.android.feature.review.ReviewCardContext
import com.fragpicker.android.feature.topic.topicText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun PlanRoute(api:JsonApi,topic:Long,close:()->Unit,play:(VideoDestination)->Unit){
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl,topic){val client=remember(api){PlanClient{m,p,b->api.request(m,p,b)}};val journal=remember{PlanStore(context,api.userId,api.baseUrl)};PlanScreen(client,journal,topic,close,play)}
}
private fun planFailure(e:Exception)=when{
    e is AuthApiFailure && e.status==409->"计划、来源或提交版本已变化。请刷新核对；原待确认请求不会自动改写。"
    e is AuthApiFailure && e.status==410->"原请求对应的计划已删除，不会重新创建。请核对后清理本机记录。"
    e is AuthApiFailure && e.status==413->"当前资料范围过大，请填写较小的视频 ID 范围再预览，不会截掉部分资料冒充完整计划。"
    else->failureMessage(e)
}
internal fun planKind(kind:String)=when(kind){"LEARN"->"回看片段";"RECALL"->"闭卷复述";"QUIZ"->"原卡自测";else->"间隔回顾"}
private fun operation(p:PlanPending)=when(p.kind){"CREATE"->"保存计划";"COMPLETE"->if(p.body().getBoolean("completed"))"标记完成" else "取消完成";else->"删除计划"}
private fun chosenIds(raw:String,max:Int):List<Long>{if(raw.isBlank())return emptyList();val ids=raw.split(',','，').map{it.trim().also{s->require(s.matches(Regex("[1-9][0-9]*")))}.toLong()};require(ids.size<=max && ids.distinct().size==ids.size);return ids.sorted()}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlanScreen(client:PlanClient,journal:PlanJournal,topic:Long,close:()->Unit,play:(VideoDestination)->Unit){
    val scope=rememberCoroutineScope();val focus=LocalFocusManager.current;val lifecycle=LocalLifecycleOwner.current.lifecycle
    var selected by rememberSaveable{mutableStateOf<Long?>(null)};var creating by rememberSaveable{mutableStateOf(false)}
    var goal by rememberSaveable{mutableStateOf("")};var days by rememberSaveable{mutableStateOf("7")};var minutes by rememberSaveable{mutableStateOf("20")}
    var start by rememberSaveable{mutableStateOf(LocalDate.now(ZoneId.of("Asia/Shanghai")).toString())};var videos by rememberSaveable{mutableStateOf("")};var concepts by rememberSaveable{mutableStateOf("")}
    var rows by remember{mutableStateOf<List<PlanSummary>>(emptyList())};var before by remember{mutableStateOf<Long?>(null)}
    var detail by remember{mutableStateOf<PlanDetail?>(null)};var draft by remember{mutableStateOf<PlanDraft?>(null)}
    var pending by remember{mutableStateOf<PlanPending?>(null)};var confirming by remember{mutableStateOf<PlanPending?>(null)}
    var busy by remember{mutableStateOf(false)};var ready by remember{mutableStateOf(false)};var corrupt by remember{mutableStateOf(false)};var clearing by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)}
    var quiz by remember{mutableStateOf<StudyCard?>(null)};var revealed by remember{mutableStateOf(false)}
    var evidence by remember{mutableStateOf<PlanMaterial?>(null)}
    var choosing by remember{mutableStateOf(false)};var choices by remember{mutableStateOf<List<com.fragpicker.android.feature.topic.TopicVideo>>(emptyList())}
    var choiceBefore by remember{mutableStateOf<Long?>(null)};var chosen by remember{mutableStateOf<Set<Long>>(emptySet())}
    val writable=ready && !busy && !corrupt && pending==null
    fun readJournal(){try{pending=journal.read();ready=true;corrupt=false}catch(e:Exception){ready=false;corrupt=true;throw e}}
    suspend fun reload(more:Boolean=false){
        val id=selected
        if(!more){rows=emptyList();before=null;detail=null;draft=null;quiz=null;evidence=null}
        if(id!=null){val value=client.get(id);require(value.summary.topic==topic);if(selected==id){detail=value;draft=value.draft}}
        else{val page=client.list(topic,if(more)before else null);if(selected==null){rows=if(more)rows+page.first else page.first;before=page.second}}
    }
    fun operate(work:suspend()->Unit){if(busy)return;busy=true;error=null;scope.launch{try{work()}catch(e:CancellationException){throw e}catch(e:Exception){error=planFailure(e)}finally{busy=false}}}
    fun send(p:PlanPending){if(!ready || corrupt || busy)return;operate{
        journal.put(p);pending=p
        val result=client.send(p);journal.acknowledge(p);pending=null;confirming=null;creating=false;quiz=null
        if(result!=null && result.summary.topic==topic){selected=result.summary.id;detail=result;draft=result.draft}
        else{selected=null;reload()}
        notice="${operation(p)}已确认。完成项为自我记录，不代表实际观看时长、答题评分或知识掌握。"
    }}
    fun back(){if(creating || selected!=null){creating=false;selected=null;operate{reload()}}else close()}
    LaunchedEffect(Unit){busy=true;try{try{readJournal()}catch(e:Exception){error=planFailure(e)};reload()}catch(e:CancellationException){throw e}catch(e:Exception){error=planFailure(e)}finally{busy=false}}
    LaunchedEffect(lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){if(ready && !busy)operate{readJournal();reload()};awaitCancellation()}}
    BackHandler{if(!busy)back()}
    Scaffold(topBar={TopAppBar(title={Text("专题学习计划")},navigationIcon={TextButton(onClick={back()},enabled=!busy){Text("返回")}})}){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("plans_list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{Text("专题 $topic · 用真实资料安排学习。估时不是观看记录，勾选不是掌握度；本页不自动改变 FSRS 复习安排。")}
            if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            error?.let{item{Text(it,Modifier.testTag("plans_error"),color=MaterialTheme.colorScheme.error)}}
            notice?.let{item{Text(it,Modifier.testTag("plans_notice"))}}
            if(corrupt || pending!=null)item{OutlinedCard{Column(Modifier.padding(12.dp)){
                Text(if(corrupt)"本机请求记录损坏，写入暂停，不会覆盖。" else "有待确认的${operation(pending!!)}请求，服务器可能已收到；不会自动重发。",Modifier.testTag("plans_pending"))
                pending?.let{p->Text("原专题 ${p.topic} · 原计划 ${p.plan.takeIf{it>0}?:"待创建"}");if(p.kind=="CREATE")Text(PlanRequest.read(p.body().getJSONObject("request")).goal)
                    Button(onClick={send(p)},enabled=ready && !corrupt && !busy,modifier=Modifier.testTag("plans_retry")){Text("重试原请求")}}
                TextButton(onClick={clearing=true},enabled=!busy,modifier=Modifier.testTag("plans_discard")){Text("清除本机待确认记录")}
            }}}
            item{OutlinedButton(onClick={operate{readJournal();reload()}},enabled=!busy,modifier=Modifier.testTag("plans_refresh")){Text("刷新当前资料")}}
            if(selected==null && !creating){
                item{Button(onClick={creating=true;draft=null},enabled=writable,modifier=Modifier.testTag("plans_new")){Text("制定学习计划")}}
                if(rows.isEmpty() && !busy && error==null)item{Text("暂无已保存计划。先生成草案，核对日期、时长和来源后再确认。",Modifier.testTag("plans_empty"))}
                items(rows,key={"plan_${it.id}"}){p->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                    Text(p.goal,style=MaterialTheme.typography.titleMedium);Text("${p.start} 起 ${p.days} 天 · 每日上限 ${p.budget/60} 分钟")
                    Text("当前自报完成 ${p.completed}/${p.current} 项 · 最初 ${p.original} 项")
                    TextButton(onClick={selected=p.id;operate{reload()}},enabled=!busy,modifier=Modifier.testTag("plans_open_${p.id}")){Text("查看计划与来源")}
                }}}
                if(before!=null)item{TextButton(onClick={operate{reload(true)}},enabled=!busy,modifier=Modifier.testTag("plans_more")){Text("加载更多计划")}}
            }
            if(creating){
                item{Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("目标是用户标签，不证明当前资料覆盖整门课程。未选视频时使用当前专题全部范围；超过配额会明确报错。")
                    OutlinedTextField(goal,{goal=it;draft=null},label={Text("学习目标")},enabled=!busy,modifier=Modifier.fillMaxWidth().testTag("plans_goal"))
                    OutlinedTextField(days,{days=it;draft=null},label={Text("天数（1～28）")},singleLine=true,enabled=!busy,modifier=Modifier.testTag("plans_days"))
                    OutlinedTextField(minutes,{minutes=it;draft=null},label={Text("每日分钟（1～240）")},singleLine=true,enabled=!busy,modifier=Modifier.testTag("plans_minutes"))
                    OutlinedTextField(start,{start=it;draft=null},label={Text("开始日期 YYYY-MM-DD（北京时间）")},singleLine=true,enabled=!busy,modifier=Modifier.testTag("plans_start"))
                    OutlinedTextField(videos,{videos=it;draft=null},label={Text("可选视频 ID，逗号分隔，最多50个")},enabled=!busy,modifier=Modifier.testTag("plans_videos"))
                    OutlinedButton(onClick={operate{chosen=chosenIds(videos,50).toSet();val page=client.videos(topic);choices=page.items;choiceBefore=page.before;choosing=true}},enabled=!busy,modifier=Modifier.testTag("plans_choose_videos")){Text("从专题视频选择范围")}
                    OutlinedTextField(concepts,{concepts=it;draft=null},label={Text("可选概念 ID，逗号分隔，最多32个")},enabled=!busy,modifier=Modifier.testTag("plans_concepts"))
                    Button(onClick={focus.clearFocus();operate{draft=null;val r=PlanRequest(topic,topicText(goal,500,true),days.toInt(),minutes.toInt(),LocalDate.parse(start),chosenIds(videos,50),chosenIds(concepts,32));draft=client.preview(r)}},enabled=writable,modifier=Modifier.testTag("plans_preview")){Text("只读生成草案")}
                }}
            }
            detail?.let{d->item{Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(d.summary.goal,style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("plans_title"));Text("自报完成 ${d.summary.completed}/${d.summary.current} 项 · 最初 ${d.summary.original} 项",Modifier.testTag("plans_progress"))
                if(d.status!="CURRENT")Text("来源已变化或版本待升级（${d.status}），旧草案不再展示，暂停标记完成。请回专题重新预览；不会复制旧结论。",Modifier.testTag("plans_stale"))
                TextButton(onClick={confirming=PlanPending.delete(d.summary)},enabled=writable,modifier=Modifier.testTag("plans_delete")){Text("删除此计划")}
            }}}
            draft?.let{d->
                item{Text("${d.topicName} · ${d.request.start} 起 ${d.request.days} 天 · 每日上限 ${d.request.minutes} 分钟",Modifier.testTag("plans_draft"))}
                item{Text("${if(creating)"尚未保存的草案" else "当前来源核验通过"} · ${when(d.status){"INSUFFICIENT"->"资料不足，不能保存";"READY_WITH_GAPS"->"存在缺口，请核对";else->"有据排程"}}。原文/OCR为抽样依据，不等同于完整理解。",Modifier.testTag("plans_status"))}
                if(d.relationReview)item{Text("前置关系带有原文依据，但关系本身仍需人工核对。",Modifier.testTag("plans_relation_review"))}
                items(d.issues.indices.toList(),key={"issue_$it"}){i->Text(d.issues[i],Modifier.testTag("plans_issue_$i"),style=MaterialTheme.typography.bodySmall)}
                if(creating)item{Button(onClick={confirming=PlanPending.create(d)},enabled=writable && d.status!="INSUFFICIENT",modifier=Modifier.testTag("plans_save")){Text("核对并保存计划")}}
                d.days.forEach{day->
                    item(key="day_${day.number}"){Text("第${day.number}天 · ${day.date} · 预计 ${day.seconds} 秒 / 上限 ${day.budget} 秒",Modifier.testTag("plans_day_${day.number}"),style=MaterialTheme.typography.titleMedium);day.objectives.forEach{Text(it)}}
                    if(day.steps.isEmpty())item{Text("暂无可安排资料，不补造学习成果。")}
                    items(day.steps,key={"step_${it.ordinal}"}){s->val m=d.material(s.key);val saved=detail?.steps?.firstOrNull{it.spec.ordinal==s.ordinal}
                        OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                            Text("${planKind(s.kind)} · ${s.seconds} 秒（估计）",Modifier.testTag("plans_step_${s.ordinal}"));Text(m.title);Text("视频 ${m.video} · ${m.start}–${m.end} 毫秒")
                            if(s.kind=="LEARN"){
                                Text(m.evidence.first().text,maxLines=4,overflow=TextOverflow.Ellipsis)
                                TextButton(onClick={evidence=m},enabled=!busy,modifier=Modifier.testTag("plans_evidence_${s.ordinal}")){Text("展开全部 ${m.evidence.size} 条原文/OCR 依据")}
                            }
                            if(s.kind=="RECALL")Text("先闭卷用自己的话解释，再对照原文；不自动评分。")
                            if(s.kind=="REVIEW")Text("再次回忆并核对来源。计划回顾不等于已提交 FSRS 评分。")
                            if(s.kind=="QUIZ"){Text(m.quiz!!.question);TextButton(onClick={operate{quiz=null;revealed=false;quiz=client.quiz(m)}},enabled=!busy,modifier=Modifier.testTag("plans_quiz_${s.ordinal}")){Text("打开原卡自测（不评分）")}}
                            TextButton(onClick={play(m.destination())},enabled=!busy,modifier=Modifier.testTag("plans_play_${s.ordinal}")){Text("回看原始片段")}
                            if(saved!=null)OutlinedButton(onClick={detail?.let{confirming=PlanPending.complete(it,saved)}},enabled=writable && detail?.status=="CURRENT",modifier=Modifier.testTag("plans_complete_${saved.id}")){Text(if(saved.completed)"取消完成记录" else "标记我已完成")}
                        }}
                    }
                }
            }
            item{Spacer(Modifier.height(LocalNavigationInset.current+24.dp))}
        }
    }
    confirming?.let{p->AlertDialog(onDismissRequest={if(!busy)confirming=null},title={Text("确认${operation(p)}？")},text={Column(Modifier.verticalScroll(rememberScrollState())){
        Text(if(p.kind=="CREATE")"仅保存刚才核对的真实来源草案。来源改变会拒绝保存，请重新预览。" else if(p.kind=="DELETE")"删除计划及其勾选记录，原视频、专题、知识片段和复习卡保留。" else "这是完成状态的自我记录，不生成观看时长、复习评分或知识掌握结论。")
        if(p.kind=="CREATE")PlanRequest.read(p.body().getJSONObject("request")).let{Text(it.goal);Text("${it.start} 起 ${it.days} 天，每日上限 ${it.minutes} 分钟")}
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={TextButton(onClick={send(p)},enabled=writable,modifier=Modifier.testTag("plans_confirm")){Text("确认提交")}},dismissButton={TextButton(onClick={confirming=null},enabled=!busy){Text("取消")}})}
    if(clearing)AlertDialog(onDismissRequest={clearing=false},title={Text("只清除本机记录？")},text={Text("服务器可能已完成原操作。清除不会撤销服务器结果；请先刷新核对，避免重复创建。")},confirmButton={TextButton(onClick={operate{journal.discard();pending=null;corrupt=false;ready=true;clearing=false}},enabled=!busy,modifier=Modifier.testTag("plans_discard_confirm")){Text("确认清除")}},dismissButton={TextButton(onClick={clearing=false}){Text("保留记录")}})
    if(choosing)AlertDialog(onDismissRequest={if(!busy)choosing=false},title={Text("选择专题资料范围")},text={Column{
        Text("已选 ${chosen.size}/50 条。未选任何视频表示使用专题全范围，不是空计划。")
        LazyColumn(Modifier.heightIn(max=360.dp).testTag("plans_choices"),verticalArrangement=Arrangement.spacedBy(4.dp)){
            if(choices.isEmpty())item{Text("当前专题没有可选视频。")}
            items(choices,key={it.id}){v->FilterChip(selected=v.id in chosen,onClick={chosen=if(v.id in chosen)chosen-v.id else chosen+v.id},enabled=!busy && (v.id in chosen || chosen.size<50),label={Text(v.title,maxLines=2,overflow=TextOverflow.Ellipsis)},modifier=Modifier.testTag("plans_choice_${v.id}"))}
            if(choiceBefore!=null)item{TextButton(onClick={operate{val page=client.videos(topic,choiceBefore);choices=choices+page.items;choiceBefore=page.before}},enabled=!busy,modifier=Modifier.testTag("plans_choices_more")){Text("加载更多专题视频")}}
        }
        TextButton(onClick={chosen=emptySet()},enabled=!busy){Text("清空选择，使用专题全部范围")}
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
    }},confirmButton={TextButton(onClick={videos=chosen.sorted().joinToString(",");draft=null;choosing=false},enabled=!busy,modifier=Modifier.testTag("plans_choices_apply")){Text("应用资料范围")}},dismissButton={TextButton(onClick={choosing=false},enabled=!busy){Text("取消")}})
    evidence?.let{m->AlertDialog(onDismissRequest={evidence=null},title={Text("原始依据（抽样窗口）")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){m.evidence.forEachIndexed{i,e->Text("${if(e.kind=="OCR")"画面文字" else "原始转写"} [${e.start}–${e.end}ms]：${e.text}",Modifier.testTag("plans_evidence_full_$i"))}}},confirmButton={TextButton(onClick={evidence=null},modifier=Modifier.testTag("plans_evidence_close")){Text("返回日程")}})}
    quiz?.let{card->AlertDialog(onDismissRequest={quiz=null},title={Text("原卡自测 · 不评分")},text={Column(Modifier.verticalScroll(rememberScrollState())){Text(card.question);ReviewCardContext(card);if(revealed){Text(if(card.kind=="TRUE_FALSE")if(card.answer=="TRUE")"正确" else "错误" else card.answer,Modifier.testTag("plans_quiz_answer"));Text("参考答案未自动核实，核对原文。此处没有提交复习评分。")}}},confirmButton={TextButton(onClick={revealed=true},modifier=Modifier.testTag("plans_quiz_reveal")){Text("我已尝试，查看参考答案")}},dismissButton={TextButton(onClick={quiz=null}){Text("返回计划")}})}
}
