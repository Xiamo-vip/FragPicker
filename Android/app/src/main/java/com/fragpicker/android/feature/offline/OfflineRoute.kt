package com.fragpicker.android.feature.offline

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.topic.TopicClient
import com.fragpicker.android.feature.topic.TopicRow
import kotlinx.coroutines.*
import org.json.JSONObject

internal fun offlineMessage(e:Throwable):String=when((e as? OfflineFailure)?.code?: (e as? com.fragpicker.android.core.auth.AuthApiFailure)?.code){
    "OFFLINE_ALREADY_QUEUED"->"这个专题已有下载任务，可先暂停、取消或等待完成。"
    "OFFLINE_QUEUE_FULL","OFFLINE_CACHE_FULL"->"本机缓存或任务已达上限，请清理不再需要的专题。"
    "OFFLINE_SOURCE_CHANGED","OFFLINE_SOURCE_UNAVAILABLE","OFFLINE_HTTP_410","OFFLINE_SOURCE_REVOKED"->"来源已变化或资源已到期，请重新预览并生成。"
    "OFFLINE_LOGIN_REQUIRED","SESSION_EXPIRED","OFFLINE_SESSION_CHANGED"->"登录状态已变化，请重新登录后继续。退出会清除此设备离线数据。"
    "OFFLINE_CURSOR_AHEAD","OFFLINE_HTTP_409"->"服务端版本或同步游标发生变化，请核对服务配置后重新生成。"
    "OFFLINE_SERVICE_DISABLED"->"服务端离线工作器尚未开启。"
    "OFFLINE_RESOURCE_CORRUPT","OFFLINE_TRANSFER_CHANGED","OFFLINE_INVALID_BUNDLE"->"文件校验失败，未将未完成的文件当作离线知识。"
    else->"暂时未能完成操作。已下载的本机知识仍可阅读，可联网后重试。"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun OfflineRoute(api:JsonApi,close:()->Unit,openVideo:(VideoDestination)->Unit,localOnly:Boolean=false,onClearLocal:(()->Unit)?=null){
    val context=LocalContext.current.applicationContext;val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current.lifecycle
    var library by remember(api.userId,api.baseUrl){mutableStateOf<OfflineLibrary?>(null)};var journal by remember(api.userId,api.baseUrl){mutableStateOf<OfflineDownloads?>(null)}
    var packs by remember{mutableStateOf<List<OfflinePackageRow>>(emptyList())};var tasks by remember{mutableStateOf<List<OfflineDownload>>(emptyList())};var stats by remember{mutableStateOf<OfflineLibrary.Stats?>(null)}
    var topics by remember{mutableStateOf<List<TopicRow>>(emptyList())};var nextTopic by remember{mutableStateOf<Long?>(null)};var showTopics by rememberSaveable{mutableStateOf(false)}
    var images by rememberSaveable{mutableStateOf(true)};var wifi by rememberSaveable{mutableStateOf(true)};var preview by remember{mutableStateOf<OfflinePreview?>(null)}
    var selected by rememberSaveable{mutableStateOf<Long?>(null)};var query by rememberSaveable{mutableStateOf("")};var rows by remember{mutableStateOf<List<OfflineContentRow>>(emptyList())};var more by remember{mutableStateOf(false)};var detail by remember{mutableStateOf<OfflineContentRow?>(null)}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)};var evict by remember{mutableStateOf<OfflinePackageRow?>(null)};var reset by remember{mutableStateOf(false)}
    var queueReadable by remember{mutableStateOf(false)};var showOutbox by rememberSaveable{mutableStateOf(false)};var cardsOnly by rememberSaveable{mutableStateOf(false)};var profileInstance by remember{mutableStateOf<String?>(null)};var legacyReadable by remember{mutableStateOf(false)}
    var clearLocal by remember{mutableStateOf(false)};var clipTopic by remember{mutableStateOf<TopicRow?>(null)}
    suspend fun ownedLocal(block:()->Unit){if(localOnly)block() else api.auth.whileOwned(api.userId,block)}
    val engine=remember(api.userId,api.baseUrl,journal,library,localOnly){if(localOnly || journal==null || library==null)null else OfflineDownloadEngine(journal!!,library!!,{m,p,b->api.request(m,p,b)},OfflineHttp(api)::transfer,{block->api.auth.whileOwned(api.userId,block)})}
    suspend fun refresh(){val l=library?:return;val s=journal?:return;val data=withContext(Dispatchers.IO){Triple(l.packages(),if(localOnly)emptyList() else s.tasks(),l.stats())};val binding=withContext(Dispatchers.IO){l.binding()};queueReadable=if(profileInstance==null)legacyReadable && binding==null else binding?.instanceId==profileInstance;if(!queueReadable)showOutbox=false;packs=data.first.filter{if(profileInstance==null)legacyReadable && it.serverInstanceId==null else it.serverInstanceId==profileInstance};tasks=data.second;stats=data.third;if(selected!=null && packs.none{it.id==selected}){selected=null;rows=emptyList();detail=null};if(detail!=null && packs.none{it.id==detail!!.packageId})detail=null}
    fun operation(block:suspend()->Unit){if(busy)return;busy=true;error=null;scope.launch{try{block();refresh()}catch(e:CancellationException){throw e}catch(e:Exception){error=offlineMessage(e)}finally{busy=false}}}
    suspend fun loadTopics(before:Long?=null){val result=TopicClient{m,p,b->api.request(m,p,b)}.list(before);topics=if(before==null)result.items else topics+result.items;nextTopic=result.before}
    LaunchedEffect(api.userId,api.baseUrl){try{val profile=api.auth.offlineProfile();offRequire(profile?.id==api.userId,"OFFLINE_LOGIN_REQUIRED");profileInstance=profile?.serverInstanceId;legacyReadable=profile?.legacyOffline==true;withContext(Dispatchers.IO){journal=OfflineDownloads(context,api.userId,api.baseUrl);library=OfflineLibrary(context,api.userId,api.baseUrl);library!!.recoverStorage()};refresh();if(!localOnly)for(t in tasks.filter{it.active})OfflineScheduling.enqueue(context,journal!!,t)}catch(e:Exception){error=offlineMessage(e)}}
    LaunchedEffect(library,journal){if(library!=null && journal!=null)lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){while(isActive){try{refresh()}catch(e:Exception){error=offlineMessage(e)};delay(1000)}}}
    LaunchedEffect(engine){if(engine!=null)try{withContext(Dispatchers.IO){engine.syncSources()};refresh();notice="已联网核对来源。"}catch(e:CancellationException){throw e}catch(_:Exception){notice="尚未完成来源核对，当前仅显示已下载快照。可联网后重试。"}}
    LaunchedEffect(selected,query,library,cardsOnly,packs.map{it.id to it.revision}){val l=library?:return@LaunchedEffect;try{delay(200);val data=withContext(Dispatchers.IO){if(query.isNotBlank())l.search(query,selected,limit=51,allowed=packs.map{it.id}.toSet()) else selected?.let{l.rows(it,kind=if(cardsOnly)"CARD" else null,limit=51)}?:emptyList()};rows=data.take(50);more=data.size>50}catch(e:CancellationException){throw e}catch(e:Exception){error=offlineMessage(e)}}
    BackHandler{if(detail!=null)detail=null else if(selected!=null){selected=null;query=""}else if(showTopics)showTopics=false else close()}
    Scaffold(containerColor=MaterialTheme.colorScheme.background,topBar={TopAppBar(title={Text(if(selected==null)"离线知识包" else packs.firstOrNull{it.id==selected}?.title?:"离线知识")},navigationIcon={IconButton(onClick={if(selected!=null){selected=null;query=""}else close()},modifier=Modifier.testTag("offline_back")){Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回")}})}){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("offline_screen"),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{Text("本机快照 · 不提供实时离线 AI 回答",style=MaterialTheme.typography.labelLarge);Text(if(localOnly)"本机离线模式：可播放主动下载的片段，不提供实时 AI；已确认的评分会在联网后同步。" else "图文、卡片与主动选择的视频片段；复习评分恢复网络后同步。",style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("offline_mode_notice"))}
            item{if(library!=null && queueReadable)TextButton(onClick={showOutbox=true},modifier=Modifier.testTag("offline_open_outbox")){Text("查看复习同步队列")};if(profileInstance==null && !legacyReadable)Text("本机资料来源尚未确认。可联网下载专题；旧缓存与原评分仍保留，不混入当前资料。")}
            item{stats?.let{Text("${it.packages} 个专题 · ${it.resourceBytes/1024} KiB 资源 · ${it.pendingReviews} 条待同步评分",modifier=Modifier.testTag("offline_stats"))}}
            if(error!=null)item{Text(error!!,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("offline_error"))}
            if(notice!=null)item{Text(notice!!,modifier=Modifier.testTag("offline_notice"))}
            item{OutlinedTextField(query,{query=it},label={Text("搜索本机原文、OCR 与笔记")},singleLine=true,modifier=Modifier.fillMaxWidth().testTag("offline_search"))}
            if(selected==null && query.isBlank()){
                if(localOnly && onClearLocal!=null)item{TextButton(onClick={clearLocal=true},modifier=Modifier.testTag("offline_clear_device")){Text("清除此设备离线资料并退出")}}
                if(!localOnly)item{Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(onClick={showTopics=!showTopics;if(showTopics)operation{loadTopics()}},enabled=!busy && journal!=null,modifier=Modifier.testTag("offline_choose_topic")){Text("下载专题")}
                    OutlinedButton(onClick={operation{withContext(Dispatchers.IO){engine!!.syncSources()};notice="已核对当前账号来源，撤销记录已应用。"}},enabled=!busy && engine!=null,modifier=Modifier.testTag("offline_check_sources")){Text("核对来源")}
                }}
                if(showTopics && !localOnly){
                    item{Row{Checkbox(images,{images=it},enabled=!busy,modifier=Modifier.testTag("offline_images"));Text("包含已有关键帧与图片")};Row{Checkbox(wifi,{wifi=it},enabled=!busy,modifier=Modifier.testTag("offline_wifi"));Text("仅不计费网络下载（通常为 Wi-Fi）")}}
                    if(topics.isEmpty())item{Text("暂无可选专题，或联网读取尚未完成。请先在专题中整理视频。")}
                    items(topics,key={"topic${it.id}"}){t->OutlinedCard(onClick={operation{preview=withContext(Dispatchers.IO){engine!!.preview(t.id,t.name,images)}}},modifier=Modifier.fillMaxWidth().testTag("offline_topic_${t.id}")){Column(Modifier.padding(14.dp)){Text(t.name);Text("${t.videos} 条视频 · ${t.segments} 个片段",style=MaterialTheme.typography.bodySmall);TextButton(onClick={clipTopic=t},enabled=!busy,modifier=Modifier.testTag("offline_clips_topic_${t.id}")){Text("选择要缓存的视频片段")}}}}
                    if(nextTopic!=null)item{TextButton(onClick={operation{loadTopics(nextTopic)}},enabled=!busy){Text("更多专题")}}
                }
                items(tasks.reversed(),key={"task${it.nonce}"}){t->ElevatedCard(Modifier.fillMaxWidth().testTag("offline_task_${t.nonce}")){Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text(t.title);Text(when(t.state){"QUEUED"->if(t.wifi)"等待不计费网络 / 后台调度" else "等待网络 / 后台调度";"PREPARING"->"服务端准备中";"DOWNLOADING"->"正在下载并校验";"PAUSED"->"已暂停，断点保留";"COMPLETE"->"已校验并保存到本机";"CANCELLED"->"已取消本机下载";else->"下载未完成，可重试"},modifier=Modifier.testTag("offline_task_state"))
                    if(t.total>0){LinearProgressIndicator(progress={ (t.bytes.toFloat()/t.total).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth());Text("${t.bytes/1024} / ${t.total/1024} KiB")}
                    t.error?.let{Text(if(it=="OFFLINE_RETRY_WAIT")"等待自动重试" else offlineMessage(OfflineFailure(it)),color=MaterialTheme.colorScheme.error)}
                    Row{if(t.active)TextButton(onClick={operation{withContext(Dispatchers.IO){journal!!.change(t.nonce,"pause")};OfflineScheduling.cancel(context,journal!!,t)}},enabled=!busy){Text("暂停")}
                        if(t.state in setOf("PAUSED","FAILED"))TextButton(onClick={operation{val next=withContext(Dispatchers.IO){journal!!.change(t.nonce,"resume")};OfflineScheduling.enqueue(context,journal!!,next)}},enabled=!busy){Text("继续 / 重试")}
                        if(t.state !in setOf("COMPLETE","CANCELLED"))TextButton(onClick={operation{withContext(Dispatchers.IO){journal!!.change(t.nonce,"cancel")};OfflineScheduling.cancel(context,journal!!,t)}},enabled=!busy){Text("取消下载")}}
                }}}
                if(packs.isEmpty())item{Text("尚无已下载知识包。联网选择专题，确认后才开始生成和下载。",modifier=Modifier.testTag("offline_empty"))}
                items(packs,key={"pack${it.id}"}){p->ElevatedCard(Modifier.fillMaxWidth().testTag("offline_pack_${p.id}")){Column(Modifier.padding(14.dp)){
                    Text(p.title,style=MaterialTheme.typography.titleMedium);Text("构建时快照 ${p.builtAt}",style=MaterialTheme.typography.bodySmall)
                    Row{TextButton(onClick={selected=p.id;query="";cardsOnly=false},modifier=Modifier.testTag("offline_read_${p.id}")){Text("离线阅读")};TextButton(onClick={selected=p.id;query="";cardsOnly=true},modifier=Modifier.testTag("offline_study_${p.id}")){Text("离线复习")};TextButton(onClick={evict=p}){Text("清理缓存")}}
                }}}
                if(!localOnly)item{TextButton(onClick={reset=true},enabled=!busy && journal!=null){Text("清理下载记录与未完成文件")}}
            }
            items(rows,key={"row${it.id}"}){r->OutlinedCard(onClick={detail=r},modifier=Modifier.fillMaxWidth().testTag("offline_result_${r.id}")){Column(Modifier.padding(14.dp)){Text(r.title);Text(offlineKind(r.kind)+r.startMs?.let{" · ${it/1000} 秒"}.orEmpty(),style=MaterialTheme.typography.labelMedium);Text((if(r.kind=="CARD")JSONObject(r.payload).optString("question") else offlineBody(r)).take(180),maxLines=3)}}}
            if((selected!=null || query.isNotBlank()) && rows.isEmpty())item{Text("本机没有匹配内容。离线搜索只检索已下载的资料。",modifier=Modifier.testTag("offline_no_results"))}
            if(more)item{TextButton(onClick={operation{val last=rows.last().id;val next=withContext(Dispatchers.IO){if(query.isNotBlank())library!!.search(query,selected,last,51,allowed=packs.map{it.id}.toSet()) else library!!.rows(selected!!,kind=if(cardsOnly)"CARD" else null,after=last,limit=51)};rows=rows+next.take(50);more=next.size>50}},enabled=!busy,modifier=Modifier.testTag("offline_more_rows")){Text("更多内容")}}
            item{Spacer(Modifier.height(80.dp))}
        }
    }
    clipTopic?.let{t->if(engine!=null && !localOnly)OfflineClipChoice(t,TopicClient{m,p,b->api.request(m,p,b)},{ids->engine!!.preview(t.id,t.name,images,ids)},{p->clipTopic=null;preview=p},{clipTopic=null})}
    preview?.let{p->AlertDialog(onDismissRequest={if(!busy)preview=null},title={Text("下载 ${p.title}？")},text={Text("${p.videos} 条视频 · ${p.frames} 张关键帧 · ${p.cards} 张卡片\n预计资源约 ${p.bytes/1024} KiB，最终以清单为准。\n只复制现有知识，不新增付费模型调用。${if(p.clips.isEmpty())"不缓存视频。" else "主动缓存 ${p.clips.size} 个片段；上述估算不含编码后的视频大小。"}")},confirmButton={TextButton(onClick={operation{val task=withContext(Dispatchers.IO){api.auth.whileOwned(api.userId){journal!!.create(p,wifi)}};OfflineScheduling.enqueue(context,journal!!,task);preview=null;showTopics=false;notice="已保存下载意图，后台会按网络条件执行。"}},enabled=!busy,modifier=Modifier.testTag("offline_confirm_download")){Text("确认生成并下载")}},dismissButton={TextButton(onClick={preview=null},enabled=!busy){Text("取消")}})}
    evict?.let{p->AlertDialog(onDismissRequest={evict=null},title={Text("清除此专题的本机缓存？")},text={Text("服务器资料与待同步评分保留。正在下载的同一知识包也会取消。")},confirmButton={TextButton(onClick={operation{withContext(Dispatchers.IO){ownedLocal{for(t in journal!!.tasks().filter{it.serverId==p.id && it.state!="CANCELLED"}){journal!!.change(t.nonce,"cancel");OfflineScheduling.cancel(context,journal!!,t)};library!!.remove(p.id)}};evict=null}},enabled=!busy){Text("清理")}},dismissButton={TextButton(onClick={evict=null}){Text("保留")}})}
    if(reset)AlertDialog(onDismissRequest={reset=false},title={Text("清理本机下载记录？")},text={Text("取消此账号的后台下载并删除未完成文件。已完成的离线知识与评分队列保留。")},confirmButton={TextButton(onClick={operation{withContext(Dispatchers.IO){journal!!.reset()};reset=false}},enabled=!busy){Text("确认清理")}},dismissButton={TextButton(onClick={reset=false}){Text("取消")}})
    if(clearLocal)AlertDialog(onDismissRequest={clearLocal=false},title={Text("清除此设备资料？")},text={Text("删除本机所有账号的离线知识、未完成下载和未同步评分；云端资料保留。离线操作不确认服务器会话撤销。")},confirmButton={TextButton(onClick={clearLocal=false;onClearLocal?.invoke()},modifier=Modifier.testTag("offline_clear_confirm")){Text("确认清理并退出")}},dismissButton={TextButton(onClick={clearLocal=false}){Text("保留")}})
    if(showOutbox && queueReadable && library!=null)OfflineOutbox(library!!){showOutbox=false}
    detail?.let{r->OfflineReader(library!!,r,{detail=null},{detail=null;openVideo(VideoDestination(r.videoId,r.startMs,r.endMs))},allowOnline = !localOnly)}
}
internal fun offlineKind(kind:String)=when(kind){"VIDEO_CLIP"->"已缓存视频片段";"VIDEO"->"视频知识摘要";"SEGMENT"->"个人片段笔记";"TRANSCRIPT"->"原始转写";"EVIDENCE"->"来源依据";"FRAME"->"画面文字与描述";"CARD"->"复习卡";"CONCEPT"->"知识概念";else->"知识关联"}
internal fun offlineBody(row:OfflineContentRow):String {val j=JSONObject(row.payload);return when(row.kind){
    "VIDEO"->listOf("summary","enrichedSummary","introduction","note").mapNotNull{if(j.isNull(it))null else j.optString(it).takeIf(String::isNotBlank)}.joinToString("\n\n")
    "VIDEO_CLIP"->"已缓存原视频 ${j.optLong("sourceStartMs")/1000.0}–${j.optLong("sourceEndMs")/1000.0} 秒，可在本机播放。";"SEGMENT"->j.optString("note");"TRANSCRIPT"->j.optString("content");"EVIDENCE"->j.optString("excerpt");"FRAME"->"OCR 原文：\n${j.optString("ocrText","")}\n\n画面描述（模型推断）：\n${j.optString("captionText","")}"
    "CARD"->"${j.optString("question")}\n\n参考答案：${j.optString("answer")}\n${if(j.has("typed_content"))j.get("typed_content") else ""}"
    else->j.optString("display_name","")+"\n"+j.optString("relation_kind","")+"\n"+j.optString("content","")}.ifBlank{"此条资料只有结构化元数据，未生成额外文字。"}}
@Composable private fun OfflineReader(library:OfflineLibrary,row:OfflineContentRow,close:()->Unit,online:()->Unit,allowOnline:Boolean=true){
    var links by remember(library,row.id){mutableStateOf<List<OfflineClipLink>>(emptyList())};var chosenClip by remember(library,row.id){mutableStateOf<OfflineClipLink?>(null)}
    var image by remember(row.id){mutableStateOf<android.graphics.Bitmap?>(null)};var error by remember(row.id){mutableStateOf<String?>(null)};var expanded by remember(row.id){mutableStateOf(false)}
    LaunchedEffect(library,row.id){if(row.kind!="VIDEO_CLIP")try{links=withContext(Dispatchers.IO){library.clipsFor(row)}}catch(e:CancellationException){throw e}catch(e:Exception){error=offlineMessage(e)}}
    LaunchedEffect(row.id){if(row.kind=="FRAME"){val j=JSONObject(row.payload);if(!j.isNull("assetPath"))try{image=withContext(Dispatchers.IO){val b=library.resource(row.packageId,j.getString("sha256"));val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeByteArray(b,0,b.size,bounds);val options=BitmapFactory.Options().apply{inSampleSize=1};while(maxOf(bounds.outWidth,bounds.outHeight)/options.inSampleSize>1024)options.inSampleSize*=2;BitmapFactory.decodeByteArray(b,0,b.size,options)}}catch(e:Exception){error=offlineMessage(e)}}}
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)){Surface(Modifier.fillMaxSize()){LazyColumn(Modifier.testTag("offline_reader_scroller"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
        item{TextButton(onClick=close,modifier=Modifier.testTag("offline_reader_close")){Text("返回离线资料")};Text(row.title,style=MaterialTheme.typography.titleLarge);Text(offlineKind(row.kind));Text("已下载快照；推断与 OCR 可能存在误差，请保留原始依据。",style=MaterialTheme.typography.bodySmall)}
        if(error!=null)item{Text(error!!,color=MaterialTheme.colorScheme.error)}
        if(row.kind=="VIDEO_CLIP")item{OfflineClipPlayer(library,row)}
        items(links,key={"link${it.row.id}"}){link->Column{
            Text(when(link.coverage){"FULL"->"此处命中已完整缓存：${link.coveredStartMs}–${link.coveredEndMs} 毫秒";"PARTIAL"->"本片段仅覆盖 ${link.coveredStartMs}–${link.coveredEndMs} 毫秒，其余内容不在这个缓存片段中";else->"该视频已缓存片段：${link.coveredStartMs}–${link.coveredEndMs} 毫秒"},modifier=Modifier.testTag("offline_clip_coverage"))
            TextButton(onClick={chosenClip=link},modifier=Modifier.testTag("offline_cached_clip_link")){Text("本机打开片段 · 定位原视频 ${link.seekSourceMs} 毫秒")}
        }}
        chosenClip?.let{link->item(key="linked_player_${link.row.id}_${link.seekSourceMs}"){OfflineClipPlayer(library,link.row,initialSourceMs=link.seekSourceMs)}}
        image?.let{bitmap->item{Image(bitmap.asImageBitmap(),"对应关键帧",modifier=Modifier.fillMaxWidth().testTag("offline_frame_image"))}}
        item{if(row.kind=="CARD")OfflineCardStudy(library,row) else {val body=offlineBody(row);SelectionContainer{Text(if(expanded)body else body.take(4000),modifier=Modifier.testTag("offline_reader_body"))};if(body.length>4000)TextButton(onClick={expanded=!expanded}){Text(if(expanded)"收起" else "展开完整内容")}}}
        item{if(allowOnline)TextButton(onClick=online){Text("联网打开原视频")};Text(if(row.kind=="VIDEO_CLIP")"仅缓存当前片段，不代表整条原视频已下载。" else if(allowOnline)"当前条目为本机图文。复习评分保存在本机并联网对账。" else "本机只提供已下载资料与片段；实时 AI 需联网。",style=MaterialTheme.typography.bodySmall)}
    }}}
}
