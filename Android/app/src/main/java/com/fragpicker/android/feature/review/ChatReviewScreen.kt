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
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ChatReviewButton(api:JsonApi,session:Long,turn:Long,play:(VideoDestination)->Unit){
    var open by rememberSaveable(api.userId,api.baseUrl,session,turn){mutableStateOf(false)}
    TextButton(onClick={open=true},modifier=Modifier.testTag("chat_review_open_$turn")){Text("查看复习草稿 · 核对后保存")}
    if(open)Dialog(onDismissRequest={open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Surface(Modifier.fillMaxSize()){
            key(api.userId,api.baseUrl,session,turn){
                val context=LocalContext.current.applicationContext
                val store=remember{ChatReviewStore(context,api.userId,api.baseUrl)}
                val client=remember(api){ChatReviewClient{m,p,b->api.request(m,p,b)}}
                var reviewing by rememberSaveable{mutableStateOf(false)}
                if(reviewing)ReviewRoute(api,{reviewing=false}){open=false;play(it)}
                else ChatReviewScreen(client,session,turn,
                    {withContext(Dispatchers.IO){api.auth.whileOwned(api.userId){store.read()}}},
                    {value->withContext(Dispatchers.IO){api.auth.whileOwned(api.userId){store.save(value)}}},
                    {open=false},{open=false;play(it)},{reviewing=true})
            }
        }
    }
}
internal fun chatReviewFailure(e:Exception)=when{
    e is AuthApiFailure && e.status==409->"来源、卡片或审批状态已变化。请刷新核对；待确认请求不会自动更换 UUID 或覆盖。"
    e is AuthApiFailure && e.status==404->"消息或草稿已不可用，可能已被删除。旧请求不会重建资料。"
    else->failureMessage(e)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatReviewScreen(client:ChatReviewClient,session:Long,turn:Long,read:suspend()->ChatReviewPending?,save:suspend(ChatReviewPending?)->Unit,
    close:()->Unit,play:(VideoDestination)->Unit,review:()->Unit){
    val scope=rememberCoroutineScope()
    var ready by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
    var pending by remember{mutableStateOf<ChatReviewPending?>(null)};var view by remember{mutableStateOf<ChatReviewDrafts?>(null)}
    var target by remember{mutableStateOf(session to turn)}
    var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)}
    var editing by remember{mutableStateOf<ChatReviewItem?>(null)};var discarding by remember{mutableStateOf(false)}
    suspend fun load(){view=null;view=client.get(target.first,target.second)}
    fun operate(work:suspend()->Unit){if(busy)return;busy=true;error=null;scope.launch{
        try{work()}catch(e:CancellationException){throw e}catch(e:Exception){error=chatReviewFailure(e)}finally{busy=false}
    }}
    fun send(p:ChatReviewPending){operate{
        save(p);pending=p;editing=null
        val card=client.send(p)
        // Do not forget an uncertain write if local receipt clearing fails.
        save(null);pending=null;notice="卡片 ${card.id} 已保存。尚未评分，不代表已掌握。";load()
    }}
    LaunchedEffect(Unit){busy=true;try{pending=read();ready=true;load()}
        catch(e:CancellationException){throw e}catch(e:Exception){error=chatReviewFailure(e)}finally{busy=false}}
    BackHandler{if(editing!=null)editing=null else if(discarding)discarding=false else close()}
    Scaffold(topBar={TopAppBar(title={Text("聊天复习草稿")},navigationIcon={TextButton(onClick=close){Text("返回")}})}){padding->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("消息 ${target.second} · 对话 ${target.first}")
            Text("草稿来自有限原文采样，格式与逐字引文校验不代表答案正确。请回看并逐题核对；不会自动保存、评分或再次调用模型。")
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("chat_review_error"))}
            notice?.let{Text(it,Modifier.testTag("chat_review_notice"))}
            OutlinedButton(enabled=!busy,onClick={operate{pending=read();ready=true;load()}},modifier=Modifier.testTag("chat_review_refresh")){Text("刷新草稿与保存状态")}
            if(!ready && !busy)TextButton(onClick={discarding=true},modifier=Modifier.testTag("chat_review_clear_corrupt")){Text("清除无法读取的本机待确认记录")}
            pending?.let{p->
                Text("对话 ${p.session} 的消息 ${p.turn} 有待确认保存。退出页面或重启不会自动重发；原 UUID 和编辑内容已保留。",Modifier.testTag("chat_review_pending"))
                Button(enabled=ready && !busy,onClick={send(p)},modifier=Modifier.testTag("chat_review_retry")){Text("重试原确认请求")}
                TextButton(enabled=!busy,onClick={operate{target=p.session to p.turn;load()}},modifier=Modifier.testTag("chat_review_pending_source")){Text("查看待确认请求的来源草稿")}
                TextButton(enabled=!busy,onClick={discarding=true},modifier=Modifier.testTag("chat_review_discard")){Text("放弃本机待确认请求")}
            }
            view?.let{v->
                if(v.status!="CURRENT")Text(when(v.status){"STALE"->"原文或版本已变化，旧草稿不可确认。";"INVALID_RESPONSE"->"草稿格式不可读取。";"UNAVAILABLE"->"草稿暂时不可用，请稍后刷新。";else->"本消息没有可用复习草稿。"},Modifier.testTag("chat_review_unavailable"))
                else{
                    Text("视频 ${v.video} · ${v.start}–${v.end} ms"+(v.segment?.let{" · 片段 $it"}?:" · 确认前不保存新片段"))
                    TextButton(enabled=!busy,onClick={play(VideoDestination(v.video!!,v.start,v.end))},modifier=Modifier.testTag("chat_review_play")){Text("回看完整来源区间")}
                    if(v.items.isEmpty())Text("当前资料不足，未生成题目。",Modifier.testTag("chat_review_empty"))
                    v.items.forEach{item->OutlinedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                            val card=item.draft.chatCard(v.video!!,v.segment,target.second,item.index)
                            Text("草稿 ${item.index+1}");Text(card.question);ReviewCardContext(card)
                            Text("${item.draft.source.kind} · ${item.draft.source.start}–${item.draft.source.end} ms\n原文依据：${item.draft.body().getString("quote")}")
                            TextButton(onClick={play(VideoDestination(v.video,item.draft.source.start,if(item.draft.source.end>item.draft.source.start)item.draft.source.end else null))},enabled=!busy){Text("播放本题原文位置")}
                            if(item.approved!=null)Text("已审批卡片 ${item.approved}；卡片可能后来被修改或删除，请到复习页核对。",Modifier.testTag("chat_review_saved_${item.index}"))
                            else Button(onClick={editing=item},enabled=ready && !busy && pending==null,modifier=Modifier.testTag("chat_review_edit_${item.index}")){Text("编辑并核对本题")}
                        }
                    }}
                }
            }
            OutlinedButton(onClick=review,enabled=!busy && ready && pending==null,modifier=Modifier.testTag("chat_review_study")){Text("进入主动复习")}
            Spacer(Modifier.height(LocalNavigationInset.current+24.dp))
        }
    }
    editing?.let{item->view?.let{v->key(target,item.index,v.fingerprint){
        ReviewCandidateEditor(item.draft,item.draft.chatCard(v.video!!,v.segment,target.second,item.index),busy,{editing=null},operationError=error){q,a,o,c,code->
            send(ChatReviewPending.create(target.first,target.second,v,item,q,a,o,c,code))
        }
    }}}
    if(discarding)AlertDialog(onDismissRequest={discarding=false},title={Text("放弃本机待确认记录？")},text={Text("这不会撤销服务器可能已保存的卡片，也不会退款或删除资料。放弃后请刷新原消息审批状态再核对；不会自动另建请求。")},
        confirmButton={TextButton(enabled=!busy,onClick={operate{save(null);pending=null;ready=true;discarding=false;load()}},modifier=Modifier.testTag("chat_review_discard_confirm")){Text("只清除本机记录")}},dismissButton={TextButton(onClick={discarding=false}){Text("保留")}})
}
