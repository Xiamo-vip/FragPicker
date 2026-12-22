package com.fragpicker.android.feature.review

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReviewCardsScreen(request:suspend (String,String,JSONObject?)->JSONObject,close:()->Unit,play:(VideoDestination)->Unit){
    val scope=rememberCoroutineScope()
    var rows by remember{mutableStateOf<List<StudyCard>>(emptyList())}
    var before by remember{mutableStateOf<Long?>(null)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var edit by remember{mutableStateOf<StudyCard?>(null)}
    var delete by remember{mutableStateOf<StudyCard?>(null)}
    var notice by remember{mutableStateOf<String?>(null)}
    suspend fun load(more:Boolean=false){
        val cursor=if(more)before else null
        if(!more){rows=emptyList();before=null}
        val page=request("GET","/api/v1/reviews/cards?limit=20"+(cursor?.let{"&before=$it"}?:""),null)
        val a=page.getJSONArray("items");require(a.length()<=20)
        val items=(0 until a.length()).map{StudyCard.read(a.getJSONObject(it))}
        require(items.map{it.id}.distinct().size==items.size)
        require(items.zipWithNext().all{(a,b)->a.id>b.id} && (cursor==null || items.all{it.id<cursor}))
        val next=if(page.isNull("nextBefore")) null else when(val n=page.get("nextBefore")){is Long->n;is Int->n.toLong();else->error("Invalid review cursor")}
        require(next==null || (items.isNotEmpty() && next==items.last().id && next>0))
        rows=if(more)rows+items else items;before=next
    }
    fun operate(work:suspend ()->Unit){if(busy)return;busy=true;error=null;scope.launch{
        try{work()}catch(e:CancellationException){throw e}catch(e:Exception){error=if(e is AuthApiFailure && e.status==409)"卡片版本已变化或上次操作可能已成功，请关闭对话框并刷新核对，不会自动覆盖。" else failureMessage(e)}finally{busy=false}
    }}
    LaunchedEffect(Unit){busy=true;try{load()}catch(e:CancellationException){throw e}catch(e:Exception){error=failureMessage(e)}finally{busy=false}}
    BackHandler{if(edit!=null)edit=null else if(delete!=null)delete=null else close()}
    Scaffold(topBar={TopAppBar(title={Text("复习卡片")},navigationIcon={TextButton(onClick=close){Text("返回")}})}){padding->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("修改问题或答案会开启新的学习周期，旧版评分历史保留。")
            OutlinedButton(onClick={operate{load()}},enabled=!busy,modifier=Modifier.testTag("cards_refresh")){Text("刷新卡片")}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("cards_error"))}
            notice?.let{Text(it,Modifier.testTag("cards_notice"))}
            if(rows.isEmpty() && !busy && error==null)Text("暂无卡片。到视频详情的片段笔记制作复习卡。",Modifier.testTag("cards_empty"))
            rows.forEach{card->OutlinedCard(Modifier.fillMaxWidth()){
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    Text(card.question,modifier=Modifier.testTag("card_question_${card.id}"))
                    ReviewCardContext(card)
                    Text("版本 ${card.revision} · 来源片段 ${card.segmentId}")
                    TextButton(onClick={play(VideoDestination(card.videoId,card.startMs,card.endMs))},enabled=!busy){Text("回看来源片段")}
                    Row{TextButton(onClick={edit=card},enabled=!busy,modifier=Modifier.testTag("card_edit_${card.id}")){Text("编辑")}
                        TextButton(onClick={delete=card},enabled=!busy,modifier=Modifier.testTag("card_delete_${card.id}")){Text("删除")}}
                }
            }}
            if(before!=null)TextButton(onClick={operate{load(true)}},enabled=!busy){Text("加载更多卡片")}
            Spacer(Modifier.height(LocalNavigationInset.current+24.dp))
        }
    }
    edit?.let{card->key(card.id,card.revision){
        var question by rememberSaveable{mutableStateOf(card.question)}
        var answer by rememberSaveable{mutableStateOf(card.answer)}
        AlertDialog(onDismissRequest={if(!busy)edit=null},title={Text("编辑复习卡")},text={Column(Modifier.verticalScroll(rememberScrollState())){
            ReviewCardContext(card)
            Text("保存后重新安排本问题的学习周期，不覆盖其他设备已更新的版本。")
            OutlinedTextField(question,{if(it.codePointCount(0,it.length)<=500)question=it},enabled=!busy,label={Text("问题")},modifier=Modifier.testTag("card_edit_question"))
            OutlinedTextField(answer,{if(it.codePointCount(0,it.length)<=2000)answer=it},enabled=!busy,label={Text("答案")},modifier=Modifier.testTag("card_edit_answer"))
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }},confirmButton={Button(enabled=!busy && question.isNotBlank() && answer.isNotBlank(),onClick={operate{
            val response=request("PUT","/api/v1/reviews/cards/${card.id}",JSONObject().put("revision",card.revision).put("question",question.trim()).put("answer",answer.trim()))
            val saved=StudyCard.read(response.getJSONObject("card"));require(saved.id==card.id && saved.segmentId==card.segmentId && saved.revision==Math.addExact(card.revision,1))
            edit=null;notice="卡片已修改，新学习周期待复习。";load()
        }},modifier=Modifier.testTag("card_edit_save")){Text("保存并重启学习周期")}},dismissButton={TextButton(onClick={edit=null},enabled=!busy){Text("取消")}})
    }}
    delete?.let{card->AlertDialog(onDismissRequest={if(!busy)delete=null},title={Text("删除复习卡片？")},text={Text("将删除此卡片的评分和调度，原视频及片段笔记保留。删除后迟到的评分不会恢复卡片。")},
        confirmButton={TextButton(onClick={operate{request("DELETE","/api/v1/reviews/cards/${card.id}?revision=${card.revision}",null);delete=null;notice="卡片已删除。";load()}},enabled=!busy,modifier=Modifier.testTag("card_delete_confirm")){Text("确认删除")}},
        dismissButton={TextButton(onClick={delete=null},enabled=!busy){Text("取消")}})}
}
