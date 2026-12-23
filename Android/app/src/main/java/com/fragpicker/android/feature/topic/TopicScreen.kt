package com.fragpicker.android.feature.topic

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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

@Composable
internal fun TopicRoute(api:JsonApi,initialVideo:Long?=null,close:()->Unit,play:(VideoDestination)->Unit) {
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl,initialVideo) {
        val journal=remember{TopicStore(context,api.userId,api.baseUrl)}
        val client=remember(api){TopicClient{m,p,b->api.request(m,p,b)}}
        var planTopic by rememberSaveable{mutableStateOf<Long?>(null)}
        if(planTopic!=null) com.fragpicker.android.feature.plan.PlanRoute(api,planTopic!!,{planTopic=null},play)
        else TopicScreen(client,journal,initialVideo,close,play,{planTopic=it},{id->com.fragpicker.android.feature.export.ExportButton(api,com.fragpicker.android.feature.export.ExportSelection("TOPIC",listOf(id)),"导出专题","topics_export")})
    }
}
internal fun topicFailure(e:Exception)=when {
    e is AuthApiFailure && e.status==409->"专题、版本或提交标识已变化，请刷新核对。原待确认请求不会自动改写。"
    e is AuthApiFailure && e.status==410->"该创建请求对应的专题已删除，不会自动重新创建。请核对后处理本机待确认记录。"
    else->failureMessage(e)
}
internal fun topicOperation(kind:String)=when(kind){"CREATE"->"创建专题";"EDIT"->"修改专题";"ADD"->"加入视频";"REMOVE"->"移出视频";else->"删除专题"}

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable
internal fun TopicScreen(client:TopicClient,journal:TopicJournal,initialVideo:Long?,close:()->Unit,play:(VideoDestination)->Unit,plans:(Long)->Unit={},exportTopic:@Composable (Long)->Unit={}) {
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current.lifecycle;val focus=LocalFocusManager.current
    var selected by rememberSaveable{mutableStateOf<Long?>(null)}
    var segmentTab by rememberSaveable{mutableStateOf(false)}
    var onlyJoined by rememberSaveable{mutableStateOf(false)}
    var query by rememberSaveable{mutableStateOf("")};var applied by rememberSaveable{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)};var ready by remember{mutableStateOf(false)};var corrupt by remember{mutableStateOf(false)}
    var pending by remember{mutableStateOf<TopicPending?>(null)};var clearing by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)}
    var rows by remember{mutableStateOf<List<TopicRow>>(emptyList())};var detail by remember{mutableStateOf<TopicRow?>(null)}
    var videos by remember{mutableStateOf<List<TopicVideo>>(emptyList())};var segments by remember{mutableStateOf<List<TopicSegment>>(emptyList())}
    var before by remember{mutableStateOf<Long?>(null)}
    var editing by rememberSaveable{mutableStateOf(false)};var editId by rememberSaveable{mutableStateOf<Long?>(null)};var editRevision by rememberSaveable{mutableStateOf<Long?>(null)}
    var name by rememberSaveable{mutableStateOf("")};var description by rememberSaveable{mutableStateOf("")}
    var confirming by remember{mutableStateOf<TopicPending?>(null)}
    var choosing by remember{mutableStateOf(false)};var candidateQuery by rememberSaveable{mutableStateOf("")}
    var candidates by remember{mutableStateOf<List<TopicVideo>?>(null)}
    val writable=ready && !corrupt && pending==null && !busy

    suspend fun reload(more:Boolean=false) {
        val id=selected;val cursor=if(more)before else null;val filter=applied;val tab=segmentTab
        if(!more){before=null;rows=emptyList();detail=null;videos=emptyList();segments=emptyList()}
        if(id==null) {
            val page=client.list(cursor,filter,if(onlyJoined)initialVideo else null)
            if(selected==null){rows=if(more)rows+page.items else page.items;before=page.before}
        } else {
            val current=client.get(id)
            if(tab){val page=client.segments(id,cursor,filter);if(selected==id && segmentTab==tab){detail=current;segments=if(more)segments+page.items else page.items;before=page.before}}
            else {val page=client.videos(id,cursor,filter);if(selected==id && segmentTab==tab){detail=current;videos=if(more)videos+page.items else page.items;before=page.before}}
        }
    }
    fun operate(work:suspend()->Unit) {
        if(busy)return
        busy=true;error=null
        scope.launch{try{work()}catch(e:CancellationException){throw e}catch(e:Exception){error=topicFailure(e)}finally{busy=false}}
    }
    fun syncJournal() {try{pending=journal.read();ready=true;corrupt=false}catch(e:Exception){ready=false;corrupt=true;throw e}}
    fun send(value:TopicPending) {
        if(!ready || busy || corrupt)return
        operate {
            journal.put(value);pending=value
            val row=client.send(value)
            journal.acknowledge(value);pending=null;confirming=null;editing=false
            selected=row?.id;segmentTab=false;query="";applied="";notice="${topicOperation(value.kind)}已确认。视频、片段和笔记仍使用原始资料。"
            reload()
        }
    }
    fun back() {if(selected!=null){selected=null;query="";applied="";operate{reload()}}else close()}
    LaunchedEffect(Unit) {
        busy=true
        try {try{syncJournal()}catch(e:Exception){error=topicFailure(e)};reload()}
        catch(e:CancellationException){throw e}catch(e:Exception){error=topicFailure(e)}finally{busy=false}
    }
    LaunchedEffect(lifecycle) {lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){
        if(ready && !busy)operate{syncJournal();reload()}
        awaitCancellation()
    }}
    BackHandler{back()}
    Scaffold(topBar={TopAppBar(title={Text(if(selected==null)"我的专题" else "专题资料")},navigationIcon={TextButton(onClick={back()},enabled=!busy){Text("返回")}})}){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("topics_list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            item{Text("把资料组织成专题，用真实片段继续学习。数量不是掌握程度；本页不自动生成计划或修改复习安排。")}
            initialVideo?.let{item{Text("当前来源视频 $it · 可加入多个专题。",Modifier.testTag("topics_source_video"))}}
            if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            error?.let{item{Text(it,Modifier.testTag("topics_error"),color=MaterialTheme.colorScheme.error)}}
            notice?.let{item{Text(it,Modifier.testTag("topics_notice"))}}
            if(corrupt || pending!=null)item{OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(if(corrupt)"本机请求记录损坏，写入暂停，不会静默覆盖。" else "有待确认的${topicOperation(pending!!.kind)}请求，可能已被服务器收到；不会自动重发。",Modifier.testTag("topics_pending"))
                pending?.let{p->Text("原操作：${topicOperation(p.kind)} · 专题 ${p.topic.takeIf{it>0}?:"待创建"}");Button(onClick={send(p)},enabled=ready && !corrupt && !busy,modifier=Modifier.testTag("topics_retry")){Text("重试原请求")}}
                TextButton(onClick={clearing=true},enabled=!busy,modifier=Modifier.testTag("topics_discard")){Text("清除本机待确认记录")}
            }}}
            item{OutlinedButton(onClick={operate{syncJournal();reload()}},enabled=!busy,modifier=Modifier.testTag("topics_refresh")){Text("刷新当前资料")}}
            if(selected==null) {
                item{Button(onClick={editId=null;editRevision=null;name="";description="";editing=true},enabled=writable,modifier=Modifier.testTag("topics_create")){Text("创建专题")}}
                if(initialVideo!=null)item{FilterChip(selected=onlyJoined,onClick={onlyJoined=!onlyJoined;operate{reload()}},enabled=!busy,label={Text("只看本视频已加入的专题")},modifier=Modifier.testTag("topics_joined_filter"))}
            }
            detail?.let{t->
                item{Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(t.name,style=MaterialTheme.typography.headlineSmall,modifier=Modifier.testTag("topics_title"));if(t.description.isNotEmpty())Text(t.description)
                    Text("${t.videos} 个视频 · ${t.segments} 个知识片段（当前库）",Modifier.testTag("topics_counts"))
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        exportTopic(t.id)
                        TextButton(onClick={editId=t.id;editRevision=t.revision;name=t.name;description=t.description;editing=true},enabled=writable,modifier=Modifier.testTag("topics_edit")){Text("编辑专题")}
                        TextButton(onClick={confirming=TopicPending.delete(t)},enabled=writable,modifier=Modifier.testTag("topics_delete")){Text("删除专题")}
                    }
                    initialVideo?.let{v->FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Button(onClick={confirming=TopicPending.member(t,v,true)},enabled=writable,modifier=Modifier.testTag("topics_add_current")){Text("加入当前视频")}
                        TextButton(onClick={confirming=TopicPending.member(t,v,false)},enabled=writable,modifier=Modifier.testTag("topics_remove_current")){Text("移出当前视频")}
                    }}
                    OutlinedButton(onClick={plans(t.id)},enabled=!busy,modifier=Modifier.testTag("topics_plans")){Text("学习计划与进度")}
                    OutlinedButton(onClick={candidateQuery="";candidates=null;choosing=true},enabled=writable,modifier=Modifier.testTag("topics_pick_video")){Text("从知识库搜索视频加入")}
                }}
            }
            if(selected!=null)item{FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                FilterChip(!segmentTab,{segmentTab=false;query="";applied="";operate{reload()}},enabled=!busy,label={Text("视频")},modifier=Modifier.testTag("topics_tab_videos"))
                FilterChip(segmentTab,{segmentTab=true;query="";applied="";operate{reload()}},enabled=!busy,label={Text("知识片段")},modifier=Modifier.testTag("topics_tab_segments"))
            }}
            item{Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(query,{query=it},label={Text(if(selected==null)"专题名称或说明" else if(segmentTab)"片段笔记或视频标题" else "视频标题或作者")},singleLine=true,modifier=Modifier.fillMaxWidth().testTag("topics_query"),enabled=!busy)
                Button(onClick={focus.clearFocus();operate{applied=topicText(query,128,false);reload()}},enabled=!busy,modifier=Modifier.testTag("topics_filter")){Text("应用字面筛选")}
            }}
            if(selected==null) {
                if(rows.isEmpty() && !busy && error==null)item{Text(if(onlyJoined)"该视频尚未加入匹配的专题。可关闭筛选后选择或创建专题。" else "暂无匹配专题。先创建一个专题，再加入已有视频。",Modifier.testTag("topics_empty"))}
                items(rows,key={"topic_${it.id}"}){t->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                    Text(t.name,style=MaterialTheme.typography.titleMedium);Text("${t.videos} 个视频 · ${t.segments} 个片段")
                    TextButton(onClick={selected=t.id;segmentTab=false;query="";applied="";operate{reload()}},enabled=!busy,modifier=Modifier.testTag("topics_open_${t.id}")){Text("打开专题")}
                }}}
            } else if(segmentTab) {
                if(segments.isEmpty() && !busy && error==null && detail!=null)item{Text("暂无匹配片段。可从原视频保存时间片段；不会复制或补造资料。",Modifier.testTag("topics_no_segments"))}
                items(segments,key={"segment_${it.id}"}){s->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text(s.title,style=MaterialTheme.typography.titleMedium);if(s.note.isNotEmpty())Text(s.note)
                    Text("${java.math.BigDecimal.valueOf(s.start,3).stripTrailingZeros().toPlainString()}–${java.math.BigDecimal.valueOf(s.end,3).stripTrailingZeros().toPlainString()} 秒 · ${if(s.origin=="USER")"个人片段" else "模型提取片段，请核对"}")
                    TextButton(onClick={focus.clearFocus();play(s.destination())},modifier=Modifier.testTag("topics_play_segment_${s.id}")){Text("回看原片段")}
                }}}
            } else {
                if(videos.isEmpty() && !busy && error==null && detail!=null)item{Text("暂无匹配视频。可搜索知识库，或从视频详情加入专题。",Modifier.testTag("topics_no_videos"))}
                items(videos,key={"video_${it.id}"}){v->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                    Text(v.title,style=MaterialTheme.typography.titleMedium);Text(v.subtitle)
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        TextButton(onClick={focus.clearFocus();play(VideoDestination(v.id))},modifier=Modifier.testTag("topics_play_video_${v.id}")){Text("查看原视频")}
                        TextButton(onClick={detail?.let{confirming=TopicPending.member(it,v.id,false)}},enabled=writable && detail!=null,modifier=Modifier.testTag("topics_remove_video_${v.id}")){Text("移出专题")}
                    }
                }}}
            }
            if(before!=null)item{TextButton(onClick={operate{reload(true)}},enabled=!busy,modifier=Modifier.testTag("topics_more")){Text("加载更多")}}
            item{Spacer(Modifier.height(LocalNavigationInset.current+24.dp))}
        }
    }
    if(editing)AlertDialog(onDismissRequest={if(!busy)editing=false},title={Text(if(editId==null)"创建专题" else "编辑专题")},text={Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        if(pending!=null)Text("原请求待确认。请关闭表单后核对资料或重试原请求，不会自动新建。")
        OutlinedTextField(name,{name=it},label={Text("专题名称（最多80字）")},modifier=Modifier.fillMaxWidth().testTag("topics_name"),enabled=!busy)
        OutlinedTextField(description,{description=it},label={Text("专题说明（最多2000字）")},minLines=2,maxLines=6,modifier=Modifier.fillMaxWidth().testTag("topics_description"),enabled=!busy)
        Text("手动整理已有资料，不会调用模型或创建学习计划。")
    }},confirmButton={TextButton(onClick={send(editId?.let{TopicPending.edit(it,editRevision!!,name,description)}?:TopicPending.create(name,description))},enabled=writable && runCatching{topicText(name,80,true);topicText(description,2000,false)}.isSuccess,modifier=Modifier.testTag("topics_save")){Text("确认保存专题")}},dismissButton={TextButton(onClick={editing=false},enabled=!busy){Text("取消")}})
    confirming?.let{p->AlertDialog(onDismissRequest={confirming=null},title={Text("确认${topicOperation(p.kind)}？")},text={Text(when(p.kind){"DELETE"->"只删除专题及其成员关系，原视频、片段、笔记和复习卡仍保留。";"REMOVE"->"只从这个专题移出视频，不删除原资料或影响其他专题。";else->"将此视频加入当前专题，共享它已有及后续保存的知识片段，不复制原资料。"})},confirmButton={TextButton(onClick={send(p)},enabled=writable,modifier=Modifier.testTag("topics_confirm")){Text("确认${topicOperation(p.kind)}")}},dismissButton={TextButton(onClick={confirming=null},enabled=!busy){Text("取消")}})}
    if(choosing)AlertDialog(onDismissRequest={if(!busy)choosing=false},title={Text("搜索已有视频")},text={Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("topics_candidate_error"))}
        OutlinedTextField(candidateQuery,{candidateQuery=it;candidates=null},label={Text("想找的视频知识")},modifier=Modifier.fillMaxWidth().testTag("topics_candidate_query"),enabled=!busy)
        Button(onClick={operate{candidates=null;candidates=client.candidates(candidateQuery)}},enabled=writable && runCatching{topicText(candidateQuery,200,true)}.isSuccess,modifier=Modifier.testTag("topics_candidate_search")){Text("搜索知识库")}
        Text("最多显示20条，可调整关键词。未整理的视频也可从详情页加入；不会自动投喂新视频。")
        if(candidates?.isEmpty()==true)Text("没有匹配视频。")
        candidates?.forEach{v->TextButton(onClick={detail?.let{confirming=TopicPending.member(it,v.id,true);choosing=false}},enabled=writable && detail!=null,modifier=Modifier.testTag("topics_candidate_${v.id}")){Text(v.title)}}
    }},confirmButton={TextButton(onClick={choosing=false},enabled=!busy){Text("关闭")}})
    if(clearing)AlertDialog(onDismissRequest={clearing=false},title={Text("只清除本机待确认记录？")},text={Text("服务器可能已完成原操作。清除不会撤销服务器修改；新建前应刷新核对，避免重复创建。")},confirmButton={TextButton(onClick={operate{journal.discard();pending=null;corrupt=false;ready=true;clearing=false;reload()}},enabled=!busy,modifier=Modifier.testTag("topics_discard_confirm")){Text("确认清除本机记录")}},dismissButton={TextButton(onClick={clearing=false}){Text("保留记录")}})
}
