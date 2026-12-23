package com.fragpicker.android.feature.offline

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

internal fun offlineSyncMessage(code:String?)=when(code){
    null->"等待联网后同步";"OFFLINE_INSTANCE_UNBOUND"->"旧版来源未绑定，原评分保留，不自动上传";"SYNC_INSTANCE_CHANGED","OFFLINE_INSTANCE_CHANGED"->"服务器资料实例已变化，原评分保留且未重新绑定。请核对服务器；退出账号会清理本机资料。"
    "REVIEW_CARD_CHANGED"->"卡片已修改，原评分未套用到新版本";"REVIEW_CARD_UNAVAILABLE"->"原卡片或来源已删除/不可用";"OFFLINE_EVIDENCE_CHANGED"->"原始依据已变化，请重新下载核对";"REVIEW_SCHEDULER_VERSION","OFFLINE_SCHEDULER_VERSION"->"调度版本需要核对，未替换原算法"
    "OFFLINE_LOGIN_REQUIRED"->"需要重新登录后继续同步";"OFFLINE_CARD_PENDING"->"这张卡片已有未确认评分，请先在同步队列中核对";"INVALID_REVIEW_EVENT"->"原复习时间未被接受，请核对设备时间；不会自动改写原记录"
    "OFFLINE_RECEIPT_INVALID","OFFLINE_SYNC_INVALID"->"同步回执校验未通过，原事件保留";"OFFLINE_SOURCE_CHECK_PENDING"->"评分对账已执行，其他来源核对尚待完成";else->"尚未确认同步，可使用原事件重试；记录未自动改写"
}
private fun typed(row:OfflineContentRow):JSONObject? {val v=JSONObject(row.payload).opt("typed_content");return when(v){is JSONObject->v;is String->runCatching{JSONObject(v)}.getOrNull();else->null}}
@Composable internal fun OfflineCardStudy(library:OfflineLibrary,row:OfflineContentRow){
    val context=LocalContext.current.applicationContext;val scope=rememberCoroutineScope();val c=remember(row.payload){JSONObject(row.payload)};val id=c.getLong("id");val revision=c.getLong("revision")
    var state by remember(row.id){mutableStateOf<OfflineCardState?>(null)};var pending by remember(row.id){mutableStateOf<List<OfflineReviewEvent>>(emptyList())};var bound by remember(row.id){mutableStateOf(false)}
    var revealed by rememberSaveable(row.id){mutableStateOf(false)};var nonce by rememberSaveable(row.id){mutableStateOf(UUID.randomUUID().toString())};var at by rememberSaveable(row.id){mutableStateOf<Long?>(null)};var saved by rememberSaveable(row.id){mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)};var image by remember(row.id){mutableStateOf<android.graphics.Bitmap?>(null)}
    LaunchedEffect(row.id){while(isActive){try{val data=withContext(Dispatchers.IO){Triple(library.cardState(id),library.cardEvents(id),library.packages().firstOrNull{it.id==row.packageId}?.serverInstanceId)};state=data.first;pending=data.second;bound=data.third!=null && data.first?.serverInstanceId==data.third}catch(e:CancellationException){throw e}catch(_:Exception){error="资料已变化，请返回知识包重新打开。"};delay(1000)}}
    val content=remember(row.payload){typed(row)};val kind=c.optString("kind","QUESTION_ANSWER")
    LaunchedEffect(row.id){if(kind=="IMAGE_QUESTION")try{image=withContext(Dispatchers.IO){val source=content?.optJSONObject("source");val frame=source?.takeIf{it.optString("sourceKind")=="OCR"}?.let{library.frameForCard(row,it.getLong("sourceOrdinal"))};frame?.let{val j=JSONObject(it.payload);if(j.isNull("assetPath"))null else {val bytes=library.resource(row.packageId,j.getString("sha256"));val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds);val options=BitmapFactory.Options().apply{inSampleSize=1};while(maxOf(bounds.outWidth,bounds.outHeight)/options.inSampleSize>1024)options.inSampleSize*=2;BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)}}}}catch(e:CancellationException){throw e}catch(_:Exception){error="题目关键帧暂不可读，可重新下载含图片的专题。"}}
    val payload=state?.let{JSONObject(it.payload)};val canGrade=bound && state?.availability=="AVAILABLE" && state?.cardRevision==revision && payload?.optString("evidenceStatus")=="CURRENT" && payload.optJSONObject("memory")?.optString("algorithmVersion")==OFFLINE_ALGORITHM
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text(c.getString("question").replace("{{blank}}","____"),style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("offline_card_question"))
        content?.optJSONArray("options")?.let{options->for(i in 0 until options.length())Text("${('A'.code+i).toChar()}. ${options.getString(i)}")}
        if(kind=="CODE_UNDERSTANDING")content?.optString("code")?.takeIf{it.isNotBlank()}?.let{Text(it,style=MaterialTheme.typography.bodyMedium)}
        image?.let{Image(it.asImageBitmap(),"题目来源关键帧",Modifier.fillMaxWidth().heightIn(max=280.dp).testTag("offline_question_image"))}
        if(kind=="IMAGE_QUESTION" && image==null)Text("此题图片尚未显示；可重新下载包含图片的专题。")
        if(!revealed)Button(onClick={revealed=true},modifier=Modifier.testTag("offline_card_reveal")){Text("查看已保存答案")}
        else {Text(if(kind=="TRUE_FALSE")if(c.getString("answer")=="TRUE")"正确" else "错误" else c.getString("answer"),modifier=Modifier.testTag("offline_card_answer"));Text("答案沿用已保存卡片，不是本机重新生成或自动核实。")
            for((rating,label) in listOf("AGAIN" to "忘记了","HARD" to "有点难","GOOD" to "记住了","EASY" to "非常熟练"))OutlinedButton(onClick={if(!busy){busy=true;error=null;if(at==null)at=System.currentTimeMillis();scope.launch{try{withContext(Dispatchers.IO){library.grade(row,rating,nonce,Instant.ofEpochMilli(at!!))};saved=true;runCatching{withContext(Dispatchers.IO){OfflineReviewsScheduling.enqueue(context,library.owner,library.base)}}}catch(e:CancellationException){throw e}catch(e:Exception){error=offlineSyncMessage((e as? OfflineFailure)?.code)}finally{busy=false}}}},enabled=canGrade && !busy && !saved && pending.isEmpty(),modifier=Modifier.fillMaxWidth().testTag("offline_card_rate_$rating")){Text(label)}
        }
        if(!bound)Text("此包尚未确认服务器实例，保留阅读；联网重新下载后可评分。")
        if(pending.isNotEmpty())Text("本机已保存 ${pending.size} 条评分，等待确认。恢复网络后自动同步；不会在本机猜测新调度。",modifier=Modifier.testTag("offline_card_pending"))
        if(saved)Text("本次评分已持久写入本机队列。",modifier=Modifier.testTag("offline_card_saved"))
        state?.let{st->val memory=JSONObject(st.payload).optJSONObject("memory");if(memory!=null){Text("服务器上次调度：${memory.optString("dueAt")} · 已记录 ${memory.optLong("reviewCount")} 次",modifier=Modifier.testTag("offline_card_memory"));Text("记忆状态是模型估计，不代表实际掌握度；待同步评分尚未计入此快照。")}}
        if(saved && pending.isEmpty())TextButton(onClick={saved=false;revealed=false;nonce=UUID.randomUUID().toString();at=null}){Text("再进行一次新的复习")}
        error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("offline_card_error"))}
        Text("评分会先保存在此设备，联网后以原事件同步；退出账号会清除未同步记录。",style=MaterialTheme.typography.bodySmall)
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun OfflineOutbox(library:OfflineLibrary,close:()->Unit){
    val context=LocalContext.current.applicationContext;val scope=rememberCoroutineScope();var events by remember{mutableStateOf<List<OfflineReviewEvent>>(emptyList())};var deliveries by remember{mutableStateOf<Map<String,OfflineReviewDelivery>>(emptyMap())};var binding by remember{mutableStateOf<OfflineBinding?>(null)};var error by remember{mutableStateOf<String?>(null)};var discard by remember{mutableStateOf<OfflineReviewEvent?>(null)}
    LaunchedEffect(library){while(isActive){try{withContext(Dispatchers.IO){events=library.pending(64);deliveries=library.deliveryFor(events.map{it.eventId}).associateBy{it.eventId};binding=library.binding()}}catch(e:CancellationException){throw e}catch(_:Exception){error="队列暂不可读，请返回重试。"};delay(1000)}}
    fun operation(block:()->Unit){scope.launch{try{withContext(Dispatchers.IO){block()}}catch(e:CancellationException){throw e}catch(e:Exception){error=offlineSyncMessage((e as? OfflineFailure)?.code)}}}
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)){Scaffold(topBar={TopAppBar(title={Text("复习同步队列")},navigationIcon={TextButton(onClick=close,modifier=Modifier.testTag("offline_outbox_close")){Text("返回")}})}){padding->LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("offline_outbox"),contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{Text("恢复网络后自动同步原评分。冲突保留原事件，不改时间、题目版本或服务器来源。");Text("上次完成状态对账：${binding?.lastSyncedAt?.let{Instant.ofEpochMilli(it)}?:"尚无"}");binding?.lastCode?.let{Text(offlineSyncMessage(it))};Button(onClick={operation{OfflineReviewsScheduling.enqueue(context,library.owner,library.base)}},modifier=Modifier.testTag("offline_sync_now")){Text("安排联网同步")}}
        error?.let{item{Text(it,color=MaterialTheme.colorScheme.error)}}
        if(events.isEmpty())item{Text("没有待确认评分。此处为空不表示撤销了服务器历史。",modifier=Modifier.testTag("offline_outbox_empty"))}
        items(events,key={it.eventId}){e->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
            Text("卡片 ${e.cardId} · 版本 ${e.cardRevision} · ${e.rating}");Text(e.reviewedAt);Text("事件 ${e.eventId}",style=MaterialTheme.typography.bodySmall);val d=deliveries[e.eventId];Text(offlineSyncMessage(d?.errorCode),modifier=Modifier.testTag("offline_delivery_${e.eventId}"))
            if(e.serverInstanceId!=null && d?.state !in setOf("PENDING","RETRY"))TextButton(onClick={operation{library.retryEvent(e.eventId);OfflineReviewsScheduling.enqueue(context,library.owner,library.base)}}){Text("使用原事件重试")}
            TextButton(onClick={discard=e},modifier=Modifier.testTag("offline_discard_${e.eventId}")){Text("放弃本机待确认记录")}
        }}}
        item{Text("最多显示前64条；确认或放弃后自动显示下一批。旧版未绑定记录仅保留，不会自动上传。")}
    }}}
    discard?.let{e->AlertDialog(onDismissRequest={discard=null},title={Text("放弃这条本机记录？")},text={Text("服务器可能已保存该事件。此操作不撤销服务器评分，只停止本机重试；不生成替代事件。")},confirmButton={TextButton(onClick={operation{library.discardEvent(e.eventId)};discard=null},modifier=Modifier.testTag("offline_discard_confirm")){Text("确认放弃")}},dismissButton={TextButton(onClick={discard=null}){Text("保留")}})}
}
