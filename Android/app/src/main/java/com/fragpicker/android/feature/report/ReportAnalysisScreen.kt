package com.fragpicker.android.feature.report

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.*
import com.fragpicker.android.feature.chat.ChatStream
import com.fragpicker.android.feature.chat.chatError
import com.fragpicker.android.feature.usage.UsageScreen
import com.fragpicker.android.feature.usage.display
import kotlinx.coroutines.*

@Composable
internal fun ReportAnalysisRoute(api:JsonApi,report:Long,close:()->Unit){
    val context=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl,report){
        var usage by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(false)}
        val client=remember(api){ReportAnalysisClient({m,p,b,k->api.requestExact(m,p,b,k)},{session,key,body->ChatStream(api).sendReport(session,key,body.getString("message"),body.getJSONObject("report"))})}
        val journal=remember{ReportAnalysisStore(context,api.userId,api.baseUrl)}
        if(usage)UsageScreen(api.userId,{m,p,b->api.requestExact(m,p,b)},{usage=false}) else ReportAnalysisScreen(report,client,journal,close,{usage=true})
    }
}
private fun analysisFailure(e:Exception)=when{
    e is AuthApiFailure && e.status==409->"报告、版本、报价或原请求已变化。原确认保留，不会更新后自动重发；请先读取结果并核对用量。"
    e is AuthApiFailure && e.status==404->"报告或确认接口暂不可用，未退回普通聊天；保留原请求，可先在对话历史核对。"
    e is IllegalArgumentException || e is org.json.JSONException->"报告解读响应或本机记录格式异常，内容已隐藏，不会自动重发。"
    else->failureMessage(e)
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReportAnalysisScreen(report:Long,client:ReportAnalysisClient,journal:AnalysisJournal,close:()->Unit,usage:()->Unit={}){
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current.lifecycle
    var preview by remember{mutableStateOf<AnalysisPreview?>(null)};var pending by remember{mutableStateOf<AnalysisPending?>(null)};var last by remember{mutableStateOf<AnalysisLast?>(null)};var result by remember{mutableStateOf<AnalysisTurn?>(null)}
    var ready by remember{mutableStateOf(false)};var corrupt by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)};var consent by remember{mutableStateOf(false)};var confirm by remember{mutableStateOf<AnalysisPending?>(null)};var discard by remember{mutableStateOf(false)}
    var phase by remember{mutableStateOf("")};var error by remember{mutableStateOf<String?>(null)};var job by remember{mutableStateOf<Job?>(null)};var epoch by remember{mutableLongStateOf(0)}
    suspend fun persist(p:AnalysisPending){withContext(Dispatchers.IO){journal.put(p)};pending=p}
    suspend fun adopt(p:AnalysisPending,t:AnalysisTurn){
        if(t.terminal){withContext(Dispatchers.IO){journal.finish(p,t.state)};pending=null;last=AnalysisLast(p,t.state);preview=null;preview=client.preview(report)}
        result=t;phase=if(t.state=="COMPLETED")"解读已保存" else if(t.state=="FAILED")"解读未完成；已有调用仍可能计费" else "服务器仍在处理；只读核对中"
    }
    suspend fun poll(p:AnalysisPending){repeat(80){val t=client.read(p);adopt(p,t);if(t.terminal)return;delay(3000)};phase="本轮只读核对已结束，请主动刷新；不会重新提交。"}
    suspend fun reload(){
        preview=null;result=null;consent=false;confirm=null
        try{pending=withContext(Dispatchers.IO){journal.pending()};last=withContext(Dispatchers.IO){journal.last(report)};ready=true;corrupt=false}catch(e:Exception){ready=false;corrupt=true;throw e}
        try{preview=client.preview(report)}catch(e:CancellationException){throw e}catch(e:Exception){error=analysisFailure(e)}
        val p=pending
        if(p?.report==report && p.turn!=null)poll(p)
        else if(p==null)last?.let{val t=client.read(it.request);require(t.terminal && t.state==it.state);preview=null;preview=client.preview(report);result=t;phase="已读取上次解读，不重新调用模型"}
    }
    fun operate(block:suspend()->Unit){if(busy)return;val token=++epoch;busy=true;error=null;consent=false;job=scope.launch{try{block()}catch(e:CancellationException){throw e}catch(e:Exception){if(epoch==token){preview=null;result=null;error=analysisFailure(e)}}finally{if(epoch==token)busy=false}}}
    fun send(original:AnalysisPending){if(!ready || corrupt || busy)return;confirm=null;operate{
        var p=original;result=null;phase="保存原确认，核对接口版本"
        persist(p)
        if(p.turn!=null){poll(p);return@operate}
        // Verify server support; never replace original hashes/versions with the new preview.
        preview=client.preview(p.report)
        if(p.session==null){phase="创建或恢复专用会话";p=p.copy(session=client.session(p));persist(p)}
        phase="连接解读；可能已经发生调用";var terminal=false
        client.stream(p).collect{event->if(!terminal)when(event.name){
            "accepted"->{val j=event.data;val sid=j.get("sessionId");val tid=j.get("turnId");require(sid is Number && tid is Number && (sid is Long || sid is Int) && (tid is Long || tid is Int) && sid.toLong()==p.session && tid.toLong()>0 && j.get("replayed") is Boolean && j.getString("state") in setOf("RUNNING","COMPLETED","FAILED"));p=p.copy(turn=tid.toLong());persist(p)}
            "delta"->throw IllegalArgumentException("Unexpected report draft")
            "round_start"->{require(event.data.getInt("round")==0);phase="正在解读；模型原始输出不展示"}
            "round_end"->require(event.data.getInt("round")==0 && event.data.get("intermediate")==false)
            "heartbeat"->Unit
            "done","failed","pending"->{require(p.turn!=null);val t=AnalysisTurn.read(event.data,p);adopt(p,t);terminal=t.terminal}
            "error"->throw AuthApiFailure(409,event.data.getString("code"))
            else->throw IllegalArgumentException("Unexpected report event")
        }}
        if(!terminal){if(p.turn!=null)poll(p)else throw java.io.IOException("Unconfirmed report request")}
    }}
    fun pause(){epoch++;job?.cancel();busy=false;preview=null;result=null;confirm=null;consent=false;phase="连接已暂停，原请求保留；暂停不等于取消供应商调用。"}
    LaunchedEffect(lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){operate{reload()};try{awaitCancellation()}finally{pause()}}}
    BackHandler{close()}
    val visible=last?.request?.let{p->preview?.matches(p)==true && result?.state=="COMPLETED" && result?.id==p.turn}==true
    Scaffold(topBar={TopAppBar(title={Text("AI 报告解读")},navigationIcon={TextButton(onClick=close){Text("返回")}})}){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("analysis_list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{Text("先核对报告与费用，再确认解读。模型选择分析重点，数字和限定说明由服务端生成；复习与自报实践不是观看时长或客观掌握。")}
            if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            if(phase.isNotEmpty())item{Text(phase,Modifier.testTag("analysis_phase"))}
            error?.let{item{Text(it,Modifier.testTag("analysis_error"),color=MaterialTheme.colorScheme.error)}}
            item{OutlinedButton(onClick={operate{reload()}},enabled=!busy,modifier=Modifier.testTag("analysis_refresh")){Text("读取预览与上次结果（不提交）")}}
            item{OutlinedButton(onClick=usage,enabled=!busy,modifier=Modifier.testTag("analysis_usage")){Text("模型用量与预算")}}
            if(busy)item{OutlinedButton(onClick={pause()},modifier=Modifier.testTag("analysis_pause")){Text("暂停连接，保留原请求")}}
            if(corrupt || pending!=null)item{OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(if(corrupt)"本机记录损坏，暂停新提交，不覆盖原记录。" else "有待核对的原请求，服务器可能已收到；不会自动重发。",Modifier.testTag("analysis_pending"))
                pending?.let{p->Text("原报告 ${p.report} · ${p.start} ～ ${p.end.minusDays(1)} · 版本 ${p.revision}\n原报价指纹已保存，重试不更新原确认。");if(p.report!=report)Text("请返回原报告恢复页核对；当前报告的新提交已暂停。")
                    Button(onClick={send(p)},enabled=ready && !busy && !corrupt && p.report==report,modifier=Modifier.testTag("analysis_retry")){Text(if(p.turn!=null)"读取原请求结果" else "确认重试原请求")}}
                TextButton(onClick={discard=true},enabled=!busy,modifier=Modifier.testTag("analysis_discard")){Text("清除本机记录（不撤销服务器解读）")}
            }}}
            preview?.let{p->
                item{Text("${reportLabel(p.period)} ${p.start} ～ ${p.end.minusDays(1)} · 版本 ${p.revision}",Modifier.testTag("analysis_source"));Text(if(p.status=="CURRENT")"当前依据已核对；只发送有界统计，不发送原文、笔记或视频。" else "当前报告尚无有效依据（${p.status}），不能开始新解读。")}
                val q=p.budget.quote
                item{Text("模型：${q.model} · ${q.currency}",Modifier.testTag("analysis_model"));Text(if(q.priced)"输入每百万token ${q.inputRate!!.display()} · 输出 ${q.outputRate!!.display()}\n单次预留上界 ${q.reserve!!.display()} ${q.currency}（不是实际账单）" else "价格未知，不代表免费；已有调用可能计费。",Modifier.testTag("analysis_price"));Text("最多启动一次SDK调用；今日已准入 ${p.budget.admitted} 次，金额占用 ${p.budget.committed.display()} ${q.currency}。")}
                item{Text(if(p.budget.policy.enabled)"个人预算：每日 ${p.budget.policy.calls} 次，金额上限 ${p.budget.policy.cost?.display()?:"未设置"}；${if(p.budgetBlocked)"当前需要核对额度或计价" else "实际调用前仍会再次检查"}" else "个人预算限制未开启；实际调用仍计量，不等于免费。");if(!p.available)Text("暂不可生成：${p.reason}，不会退回普通聊天。",Modifier.testTag("analysis_unavailable"))}
                if(ready && !corrupt && pending==null){
                    item{Row{Checkbox(checked=consent,onCheckedChange={consent=it},enabled=!busy && p.available && !p.budgetBlocked,modifier=Modifier.testTag("analysis_consent"));Text("已核对报告范围、模型和费用，确认可能产生一次新调用。")}}
                    item{Button(onClick={confirm=AnalysisPending.create(p)},enabled=consent && !busy && p.available && !p.budgetBlocked,modifier=Modifier.testTag("analysis_start")){Text(if(last==null)"确认后解读" else "重新确认，生成新解读")}}
                }
            }
            if(result?.state=="FAILED")item{Text(chatError(result!!.error.orEmpty())+" 已发生的调用仍可能计费。新解读须重新预览并确认。",Modifier.testTag("analysis_failed"))}
            if(result?.state=="COMPLETED" && !visible)item{Text("上次解读与当前依据不同或尚未核对，旧文本已隐藏。先刷新／重建统计报告，再决定是否重新确认解读。",Modifier.testTag("analysis_stale"))}
            if(visible)item{Column(Modifier.testTag("analysis_answer")){Text("已保存的服务端结构化解读",style=MaterialTheme.typography.titleMedium);MarkdownText(result!!.answer!!)}}
            item{Spacer(Modifier.height(LocalNavigationInset.current+32.dp))}
        }
    }
    confirm?.let{p->AlertDialog(onDismissRequest={confirm=null},title={Text("确认解读这份报告？")},text={Text("${reportLabel(p.period)} ${p.start} ～ ${p.end.minusDays(1)} · 版本 ${p.revision}\n绑定当前依据与原报价，最多启动一次SDK调用。失败也可能已产生费用，不自动重试。")},confirmButton={TextButton(onClick={send(p)},modifier=Modifier.testTag("analysis_confirm")){Text("确认并开始")}},dismissButton={TextButton(onClick={confirm=null}){Text("返回核对")}})}
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("仅清除本机记录？")},text={Text("只清除待确认记录与当前报告的本机历史指针，不取消服务器调用或删除聊天。可先在对话历史核对；之后新解读可能产生新调用。")},confirmButton={TextButton(onClick={discard=false;operate{withContext(Dispatchers.IO){journal.discard(report)};pending=null;last=null;result=null;corrupt=false;ready=true}},modifier=Modifier.testTag("analysis_discard_confirm")){Text("确认清除本机记录")}},dismissButton={TextButton(onClick={discard=false}){Text("保留")}})
}
