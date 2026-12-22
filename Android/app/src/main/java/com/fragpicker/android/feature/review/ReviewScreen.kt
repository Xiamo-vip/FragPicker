package com.fragpicker.android.feature.review

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
internal fun ReviewRoute(api: JsonApi,close: () -> Unit,play: (VideoDestination) -> Unit) {
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl) {
        val store=remember { ReviewPendingStore(context,api.userId,api.baseUrl) }
        val client=remember(api) { ReviewClient(api) }
        var managing by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        var generating by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        var explaining by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        if(explaining) FeynmanRoute(api,null,{explaining=false},play)
        else if(generating) ReviewGenerationRoute(api,null,{generating=false},play)
        else if(managing) ReviewCardsScreen({m,p,b->api.request(m,p,b)},{managing=false},play)
        else ReviewScreen(client::due,client::next,client::submit,store::read,store::save,close,play,{managing=true},{generating=true},{explaining=true})
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReviewScreen(load: suspend () -> StudyQueue,next: suspend (StudyQueue) -> StudyQueue,
    submit: suspend (StudySubmission) -> StudyMemory,read: () -> StudySubmission?,save: (StudySubmission?) -> Unit,
    close: () -> Unit,play: (VideoDestination) -> Unit,manage: () -> Unit = {},generate: () -> Unit = {},explain: () -> Unit = {}) {
    val scope=rememberCoroutineScope()
    var queue by remember { mutableStateOf<StudyQueue?>(null) }
    var index by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<StudySubmission?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var receipt by remember { mutableStateOf<String?>(null) }
    var discard by remember { mutableStateOf(false) }
    var journalReady by remember { mutableStateOf(false) }
    suspend fun refresh() { queue=null;index=0;revealed=false;queue=load() }
    LaunchedEffect(Unit) {
        busy=true
        try { pending=read();journalReady=true;refresh() } catch(e: CancellationException){throw e} catch(e: Exception){error=failureMessage(e)} finally { busy=false }
    }
    fun send(value: StudySubmission) { if(busy || !journalReady)return;busy=true;scope.launch {
        error=null
        try {
            // Persist before network. Keep it on any failure, including an uncertain acknowledgement.
            save(value);pending=value
            val result=submit(value)
            save(null);pending=null
            receipt="评分已保存，下次复习：${result.dueAt.atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()}"
            refresh()
        } catch(e: CancellationException){throw e} catch(e: Exception){error=failureMessage(e)} finally {busy=false}
    } }
    BackHandler { close() }
    Scaffold(topBar={TopAppBar(title={Text("主动复习")},navigationIcon={TextButton(onClick=close){Text("返回")}})}) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Text("先回忆，再看答案。记忆状态是模型估计，不代表真实掌握程度。")
            OutlinedButton(onClick=manage,enabled=!busy,modifier=Modifier.testTag("review_manage")){Text("管理复习卡片")}
            OutlinedButton(onClick=generate,enabled=!busy,modifier=Modifier.testTag("review_generation")){Text("AI 出题与草稿")}
            OutlinedButton(onClick=explain,enabled=!busy,modifier=Modifier.testTag("review_feynman")){Text("费曼复述 · 试着讲明白")}
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("review_error")) }
            receipt?.let { Text(it,Modifier.testTag("review_receipt")) }
            pending?.let { request ->
                Text("有一条尚未确认的评分。不会自动重发或改成新的复习记录。")
                Button(onClick={send(request)},enabled=!busy,modifier=Modifier.testTag("review_retry")){Text("重试原评分")}
                TextButton(onClick={discard=true},enabled=!busy){Text("放弃待确认请求")}
            }
            OutlinedButton(onClick={scope.launch {busy=true;error=null;journalReady=false;try {pending=read();journalReady=true;refresh()}catch(e: CancellationException){throw e}catch(e:Exception){error=failureMessage(e)}finally{busy=false}}},enabled=!busy){Text("刷新到期队列")}
            val item=queue?.items?.getOrNull(index)
            if(item!=null) {
                Text("本页 ${index+1} / ${queue!!.items.size}")
                Text(item.card.question,style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("review_question"))
                ReviewCardContext(item.card)
                if(revealed) {
                    Text(if(item.card.kind=="TRUE_FALSE") {if(item.card.answer=="TRUE")"正确" else "错误"} else item.card.answer,Modifier.testTag("review_answer"))
                    Text(if(item.card.origin=="AI_REVIEWED")"AI 草稿经用户审核保存，未自动证实语义正确性。" else "答案由用户填写，未自动核实其正确性。")
                    StudyRating.entries.forEach { rating ->
                        OutlinedButton(onClick={send(StudySubmission(item.card.id,item.card.revision,UUID.randomUUID().toString(),rating,null))},
                            enabled=!busy && journalReady && pending==null,modifier=Modifier.fillMaxWidth().testTag("review_rate_${rating.name}")){Text(rating.label)}
                    }
                } else Button(onClick={revealed=true},enabled=!busy,modifier=Modifier.testTag("review_reveal")){Text("查看答案")}
                TextButton(onClick={play(VideoDestination(item.card.videoId,item.card.startMs,item.card.endMs))},enabled=!busy){Text("回看来源片段")}
                TextButton(onClick={index++;revealed=false},enabled=!busy && index+1<queue!!.items.size){Text("下一张（不评分）")}
                if(index==queue!!.items.lastIndex && queue!!.afterId!=null) TextButton(onClick={scope.launch {
                    busy=true;error=null;try {queue=next(queue!!);index=0;revealed=false}catch(e: CancellationException){throw e}catch(e:Exception){error=failureMessage(e)}finally{busy=false}
                }},enabled=!busy){Text("加载下一页")}
            } else if(queue!=null && !busy) Text("暂无到期卡片。到视频详情 → 笔记，从已保存片段制作复习卡。",Modifier.testTag("review_empty"))
            Spacer(Modifier.height(LocalNavigationInset.current+24.dp))
        }
    }
    if(discard) AlertDialog(onDismissRequest={discard=false},title={Text("放弃待确认请求？")},text={Text("服务端可能已经收到评分。放弃只清除本机待确认请求，不撤销服务器记录；请先核对复习状态，避免重新评分。")},
        confirmButton={TextButton(onClick={try {save(null);pending=null;discard=false}catch(e:Exception){error=failureMessage(e)}}){Text("确认放弃")}},dismissButton={TextButton(onClick={discard=false}){Text("保留请求")}})
}

@Composable
internal fun ReviewCardContext(card:StudyCard){
    val label=when(card.kind){"MULTIPLE_CHOICE"->"选择题";"TRUE_FALSE"->"判断题";"CLOZE"->"填空题";"IMAGE_QUESTION"->"看图回答";"CODE_UNDERSTANDING"->"代码理解";else->"问答题"}
    Text(label,modifier=Modifier.testTag("review_kind"))
    card.options.forEachIndexed{index,option->Text("${index+1}. $option",modifier=Modifier.testTag("review_option_$index"))}
    card.code?.let{Text(it,fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace,modifier=Modifier.testTag("review_code"))}
    if(card.kind=="IMAGE_QUESTION")Text("请回看来源片段 ${card.sourceOrdinal?.div(1000)} 秒处的原始画面，再回答问题。",modifier=Modifier.testTag("review_image_source"))
}
