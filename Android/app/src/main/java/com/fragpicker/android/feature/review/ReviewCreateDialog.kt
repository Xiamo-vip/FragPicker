package com.fragpicker.android.feature.review

import android.content.Context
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
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.failureMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

internal data class CardDraft(val segment: Long,val request: String,val question: String,val answer: String) {
    init {
        require(segment>0 && UUID.fromString(request).toString()==request)
        require(question.isNotBlank() && question.codePointCount(0,question.length)<=500 && '\u0000' !in question)
        require(answer.isNotBlank() && answer.codePointCount(0,answer.length)<=2000 && '\u0000' !in answer)
    }
    fun body()=JSONObject().put("segmentId",segment).put("requestId",request).put("question",question).put("answer",answer)
    override fun toString()="CardDraft[segment=$segment]"
    companion object {
        fun read(raw: String): CardDraft {
            val j=JSONObject(raw);val id=when(val n=j.get("segmentId")){is Int->n.toLong();is Long->n;else->error("Invalid segment")}
            return CardDraft(id,j.getString("requestId"),j.getString("question"),j.getString("answer"))
        }
    }
}
internal class CardDraftStore(context: Context,owner: Long,base: String) {
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init {require(owner>0)}
    fun read()=prefs.getString(key,null)?.let(CardDraft::read)
    fun save(draft: CardDraft?) {check(prefs.edit().putString(key,draft?.body()?.toString()).commit())}
    companion object {
        private const val NAME="review_card_creations_v1"
        fun clearAll(context: Context){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}
    }
}
@Composable
internal fun CreateReviewButton(api: JsonApi,segment: Long) {
    var open by rememberSaveable(segment){mutableStateOf(false)}
    var saved by remember(segment){mutableStateOf(false)}
    val context=LocalContext.current.applicationContext
    val store=remember(api.userId,api.baseUrl){CardDraftStore(context,api.userId,api.baseUrl)}
    TextButton(onClick={open=true},modifier=Modifier.testTag("create_review_$segment")){Text(if(saved)"已制卡 · 可到设置复习" else "制作复习卡")}
    if(open) key(api.userId,api.baseUrl,segment) {
        ReviewCreateDialog(segment,store::read,store::save,{ draft ->
            val result=api.request("POST","/api/v1/reviews/cards",draft.body())
            require(result.get("reused") is Boolean)
            StudyCard.read(result.getJSONObject("detail").getJSONObject("card")).also { require(it.segmentId==draft.segment);saved=it.segmentId==segment }
        },{open=false},{open=false})
    }
}
@Composable
internal fun ReviewCreateDialog(segment: Long,read: ()->CardDraft?,save: (CardDraft?)->Unit,
    create: suspend (CardDraft)->StudyCard,close: ()->Unit,done: ()->Unit) {
    var pending by remember{mutableStateOf<CardDraft?>(null)}
    var question by rememberSaveable{mutableStateOf("")}
    var answer by rememberSaveable{mutableStateOf("")}
    var ready by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var discard by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(Unit){try{pending=read();ready=true}catch(e:Exception){error=failureMessage(e)}}
    fun submit(){if(busy || !ready)return
        val draft=try{pending?:CardDraft(segment,UUID.randomUUID().toString(),question.trim(),answer.trim())}catch(e:Exception){error="问题限500字，答案限2000字，均不能为空。";return}
        busy=true;error=null
        scope.launch {try{save(draft);pending=draft;val receipt=create(draft);require(receipt.segmentId==draft.segment);save(null);pending=null;done()}
            catch(e:CancellationException){throw e}catch(e:Exception){error=failureMessage(e)}finally{busy=false}}
    }
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text("制作复习卡")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("手工填写问题与答案，原文依据仍需自行核对。保存后在设置 → 主动复习查看。")
            pending?.let {Text("待确认创建：来源片段 ${it.segment}。不会自动提交，重试保留原请求 ID。")}
            OutlinedTextField(pending?.question?:question,{if(it.codePointCount(0,it.length)<=500)question=it},enabled=ready && !busy && pending==null,label={Text("问题")},modifier=Modifier.testTag("review_create_question"))
            OutlinedTextField(pending?.answer?:answer,{if(it.codePointCount(0,it.length)<=2000)answer=it},enabled=ready && !busy && pending==null,label={Text("答案")},modifier=Modifier.testTag("review_create_answer"))
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            if(pending!=null)TextButton(onClick={discard=true},enabled=!busy){Text("放弃待确认创建")}
        }
    },confirmButton={Button(onClick=::submit,enabled=ready && !busy,modifier=Modifier.testTag("review_create_submit")){Text(if(busy)"保存中…" else if(pending!=null)"重试原创建" else "保存卡片")}},
        dismissButton={TextButton(onClick=close,enabled=!busy){Text("关闭")}})
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("放弃本机请求？")},text={Text("服务器可能已保存卡片。放弃不删除服务端卡片，请先核对再新建，避免重复。")},
        confirmButton={TextButton(onClick={try{save(null);pending=null;discard=false}catch(e:Exception){error=failureMessage(e)}}){Text("确认放弃")}},dismissButton={TextButton(onClick={discard=false}){Text("保留")}})
}
