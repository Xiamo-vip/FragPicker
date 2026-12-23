package com.fragpicker.android.feature.export

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.ui.LocalNavigationInset
import kotlinx.coroutines.*

internal fun exportFailure(e:Exception)=when {
    e is AuthApiFailure && e.status==409->"原请求或来源已变化，请读取任务状态核对；不会自动更新确认或重发。"
    e is AuthApiFailure && e.status==410->"文件已到期或来源已变化，请重新预览后确认新的导出。"
    e is AuthApiFailure && e.status==413->"所选材料超过处理上限，请分批选择或关闭图片后重新预览。"
    e is AuthApiFailure && e.status==429->"待处理或可用文件较多，可先核对并清除旧任务。"
    e is AuthApiFailure && e.status==401->"登录状态已变化，请重新登录后核对。"
    e is AuthApiFailure && e.status==404->"导出或来源暂不可用；未尝试其他下载地址。"
    e is IllegalArgumentException || e is org.json.JSONException || e is IllegalStateException->"导出协议、本机记录或文件校验未通过。没有把未验证内容标记为保存成功。"
    else->"请求未完成，请检查连接或存储空间后重试；原确认记录保留。"
}
private fun exportState(s:String)=when(s){"PENDING"->"排队中";"RUNNING"->"生成中";"SUCCEEDED"->"文件已生成，下载时仍会核对来源";"FAILED"->"生成失败";"CANCELLED"->"已取消／清除";"INVALIDATED"->"来源已变化，文件失效";else->"文件已到期"}

@OptIn(ExperimentalMaterial3Api::class,ExperimentalLayoutApi::class)
@Composable
internal fun ExportScreen(client:ExportClient,journal:ExportJournal,initial:ExportSelection?,close:()->Unit,
    save:(ExportMeta)->Unit,share:(ExportMeta)->Unit,externalBusy:Boolean=false,externalPending:Boolean=false,deliveryPanel:@Composable ()->Unit={}){
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current.lifecycle
    var kind by rememberSaveable{mutableStateOf(initial?.scope?:"LIBRARY")};var idsText by rememberSaveable{mutableStateOf(initial?.ids?.joinToString(",").orEmpty())};var images by rememberSaveable{mutableStateOf(initial?.includeImages?:false)};var format by rememberSaveable{mutableStateOf("MARKDOWN")}
    var query by rememberSaveable{mutableStateOf("")};var chosen by rememberSaveable{mutableStateOf<Long?>(null)}
    var choices by remember{mutableStateOf<List<ExportChoice>>(emptyList())};var choiceBefore by remember{mutableStateOf<Long?>(null)};var applied by remember{mutableStateOf("")}
    var rows by remember{mutableStateOf<List<ExportMeta>>(emptyList())};var before by remember{mutableStateOf<Long?>(null)};var detail by remember{mutableStateOf<ExportMeta?>(null)};var preview by remember{mutableStateOf<ExportPreview?>(null)}
    var pending by remember{mutableStateOf<ExportPending?>(null)};var confirming by remember{mutableStateOf<ExportPending?>(null)};var discard by remember{mutableStateOf(false)}
    var ready by remember{mutableStateOf(false)};var corrupt by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)};var epoch by remember{mutableLongStateOf(0)};var work by remember{mutableStateOf<Job?>(null)}
    fun ids()=if(idsText.isBlank())emptyList() else idsText.split(',').map{it.toLong()}
    fun selection()=ExportSelection(kind,ids(),images)
    fun clearPreview(){preview=null;confirming=null}
    suspend fun reload(more:Boolean=false){
        preview=null;confirming=null;detail=null
        if(!more){rows=emptyList();before=null;try{pending=journal.pending();ready=true;corrupt=false}catch(e:Exception){ready=false;corrupt=true;error=exportFailure(e)}}
        val id=chosen;if(id!=null)detail=client.get(id) else {val page=client.list(if(more)before else null);rows=if(more)(rows+page.items).distinctBy{it.id} else page.items;before=page.before}
    }
    fun operate(block:suspend()->Unit){if(busy || externalBusy)return;val token=++epoch;busy=true;error=null;work=scope.launch{try{block()}catch(e:CancellationException){throw e}catch(e:Exception){if(token==epoch){detail=null;preview=null;confirming=null;error=exportFailure(e)}}finally{if(token==epoch)busy=false}}}
    fun send(p:ExportPending){if(!ready || corrupt || busy || externalBusy)return;operate{confirming=null;clearPreview();withContext(Dispatchers.IO){journal.put(p)};pending=p;val m=client.send(p);withContext(Dispatchers.IO){journal.acknowledge(p)};pending=null;chosen=m.id;detail=m;notice=if(p.kind=="CREATE")"导出请求已确认；不是已保存到设备。" else "服务器任务或文件已清除；已另存的用户文档不受影响。"}}
    fun chooseKind(s:String){kind=s;idsText="";query="";applied="";choices=emptyList();choiceBefore=null;clearPreview()}
    fun loadChoices(more:Boolean=false){operate{clearPreview();val q=if(more)applied else query.trim();val p=client.choices(kind,q,if(more)choiceBefore else null);choices=if(more)(choices+p.items).distinctBy{it.id} else p.items;choiceBefore=p.before;applied=q}}
    LaunchedEffect(lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){operate{reload()};try{var polls=0;var last:Long?=null;while(true){delay(3000);if(chosen!=last){polls=0;last=chosen};if(!busy && !externalBusy && detail?.active==true && polls<80){polls++;operate{detail=client.get(chosen!!)}}}}finally{epoch++;work?.cancel();busy=false;detail=null;preview=null;confirming=null;choices=emptyList()}}}
    BackHandler{if(chosen!=null && !busy && !externalBusy){chosen=null;operate{reload()}}else close()}
    val writable=ready && !corrupt && pending==null && !busy && !externalBusy && !externalPending
    Scaffold(topBar={TopAppBar(title={Text("知识导出")},navigationIcon={TextButton(onClick={if(chosen!=null && !busy && !externalBusy){chosen=null;operate{reload()}}else close()}){Text("返回")}})}){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("exports_list"),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{Text("把知识带走：包含原文、个人笔记与当前复习卡。导出不调用 AI；图片复制会使用网络和既有存储流量。")}
            item{deliveryPanel()}
            if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
            error?.let{item{Text(it,Modifier.testTag("exports_error"),color=MaterialTheme.colorScheme.error)}}
            notice?.let{item{Text(it,Modifier.testTag("exports_notice"))}}
            item{OutlinedButton(onClick={operate{reload()}},enabled=!busy && !externalBusy,modifier=Modifier.testTag("exports_refresh")){Text("读取任务与原请求（不提交）")}}
            if(busy)item{TextButton(onClick={epoch++;work?.cancel();busy=false;clearPreview();notice="本机请求已暂停，原确认保留；服务器任务可能仍在处理。"},modifier=Modifier.testTag("exports_pause")){Text("暂停本机请求")}}
            if(corrupt || pending!=null)item{OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(if(corrupt)"本机记录格式异常，新提交已暂停。" else "有待核对的原确认，不会自动重发。",Modifier.testTag("exports_pending"));pending?.let{p->Text("${if(p.kind=="CREATE")"生成导出" else "取消／清除导出"} · ${formatLabel(p.format)}");Button(onClick={send(p)},enabled=ready && !corrupt && !busy && !externalBusy,modifier=Modifier.testTag("exports_retry")){Text("确认重试原请求")}}
                TextButton(onClick={discard=true},enabled=!busy && !externalBusy,modifier=Modifier.testTag("exports_discard")){Text("清除本机请求记录（不取消服务器任务）")}
            }}}
            if(chosen==null){
                item{Text("新建导出",style=MaterialTheme.typography.titleLarge);FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){EXPORT_SCOPES.forEach{s->FilterChip(kind==s,{chooseKind(s)},label={Text(scopeLabel(s))},enabled=!busy && !externalBusy,modifier=Modifier.testTag("exports_scope_$s"))}}}
                if(kind!="LIBRARY"){
                    item{Text("已选择：${ids().size} 项${if(ids().isNotEmpty())" · ID ${idsText.take(160)}" else "，请从实际资料中选择"}",Modifier.testTag("exports_selected"));OutlinedTextField(query,{query=it.take(200)},label={Text(if(kind=="VIDEO")"搜索视频内容或标题" else if(kind=="TOPIC")"专题名称或说明（可留空）" else "片段笔记（可留空）")},enabled=!busy && !externalBusy,modifier=Modifier.fillMaxWidth().testTag("exports_query"));Button(onClick={loadChoices()},enabled=!busy && !externalBusy && (kind!="VIDEO" || query.isNotBlank()),modifier=Modifier.testTag("exports_choices")){Text("读取可选资料")}}
                    items(choices,key={"choice_${it.id}"}){c->OutlinedCard(Modifier.fillMaxWidth()){Row(Modifier.padding(12.dp)){Checkbox(ids().contains(c.id),{checked->val next=if(kind=="TOPIC")if(checked)listOf(c.id) else emptyList() else if(checked)(ids()+c.id).distinct().sorted().also{require(it.size<=200)} else ids()-c.id;idsText=next.joinToString(",");clearPreview()},enabled=!busy && !externalBusy && (ids().contains(c.id) || kind=="TOPIC" || ids().size<200),modifier=Modifier.testTag("exports_choice_${c.id}"));Column(Modifier.weight(1f)){Text(c.title);Text(c.subtitle,style=MaterialTheme.typography.bodySmall)}}}}
                    if(choiceBefore!=null)item{TextButton(onClick={loadChoices(true)},enabled=!busy && !externalBusy,modifier=Modifier.testTag("exports_more_choices")){Text("读取更多资料")}}
                }
                item{Row{Checkbox(images,{images=it;clearPreview()},enabled=!busy && !externalBusy,modifier=Modifier.testTag("exports_images"));Text("包含已有关键帧图片；不自动触发新的视觉分析")};FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){EXPORT_FORMATS.forEach{f->FilterChip(format==f,{format=f;confirming=null},label={Text(formatLabel(f))},enabled=!busy && !externalBusy,modifier=Modifier.testTag("exports_format_$f"))}}}
                item{Button(onClick={operate{preview=client.preview(selection())}},enabled=!busy && !externalBusy && (kind=="LIBRARY" || ids().isNotEmpty()),modifier=Modifier.testTag("exports_preview")){Text("只读预览范围与体积")}}
                preview?.let{p->item{OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text("${scopeLabel(p.selection.scope)} · 视频 ${p.videos} · 片段 ${p.segments} · 卡片 ${p.cards}",Modifier.testTag("exports_preview_counts"));Text("关键帧 ${p.frames}；图片资源 ${sizeLabel(p.assetBytes)}；知识正文 ${sizeLabel(p.documentBytes)}。最终文件还包含索引与格式开销。")
                    Text(if(p.worker)"后台导出已开启，确认后排队生成。" else "后台导出已暂停；确认后排队等待恢复，不代表正在生成。",Modifier.testTag("exports_worker"));Text("Markdown／Obsidian 为 ZIP，JSON 可内嵌图片。不是原视频备份、账号聊天备份或离线 AI；PDF、Anki 等格式尚未接入。")
                    Button(onClick={confirming=ExportPending.create(p,format)},enabled=writable && format in p.formats && p.selection==runCatching{selection()}.getOrNull(),modifier=Modifier.testTag("exports_create")){Text("核对后确认生成")}
                }}}}
                item{Text("导出任务",style=MaterialTheme.typography.titleLarge)}
                if(rows.isEmpty() && !busy && error==null)item{Text("暂无可读任务。先选择范围并预览，不会自动生成或下载。",Modifier.testTag("exports_empty"))}
                items(rows,key={"job_${it.id}"}){m->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){Text("${formatLabel(m.format)} · 任务 ${m.id}");Text(exportState(m.state));TextButton(onClick={chosen=m.id;operate{reload()}},enabled=!busy && !externalBusy,modifier=Modifier.testTag("exports_open_${m.id}")){Text("查看状态／保存文件")}}}}
                if(before!=null)item{TextButton(onClick={operate{reload(true)}},enabled=!busy && !externalBusy,modifier=Modifier.testTag("exports_more")){Text("读取更多任务")}}
            }else detail?.let{m->
                item{Text("${formatLabel(m.format)} · 任务 ${m.id}",style=MaterialTheme.typography.titleLarge,modifier=Modifier.testTag("exports_title"));Text(exportState(m.state),Modifier.testTag("exports_state"));Text("版本 ${m.revision} · 尝试 ${m.attempts} 次");m.error?.let{Text("错误类别：$it")};if(m.downloadable){Text("文件 ${sizeLabel(m.size!!)} · 到期 ${m.expires}",Modifier.testTag("exports_file_info"));Text("保存和分享都会重新经过服务器来源核对，并校验完整文件。后台、断网、存储失败或校验失败时不标记为保存成功。")}}
                if(m.downloadable)item{FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(onClick={save(m)},enabled=writable,modifier=Modifier.testTag("exports_save")){Text("保存到系统文件")}
                    OutlinedButton(onClick={share(m)},enabled=writable,modifier=Modifier.testTag("exports_share")){Text("下载后分享")}
                }}
                if(m.state !in setOf("CANCELLED","INVALIDATED","EXPIRED"))item{OutlinedButton(onClick={confirming=ExportPending.cancel(m)},enabled=writable,modifier=Modifier.testTag("exports_cancel")){Text(if(m.downloadable)"清除服务器文件" else "取消任务")}}
            }
            item{Spacer(Modifier.height(LocalNavigationInset.current+32.dp))}
        }
    }
    confirming?.let{p->AlertDialog(onDismissRequest={confirming=null},title={Text(if(p.kind=="CREATE")"确认生成这份知识包？" else "确认取消或清除？")},text={Text(if(p.kind=="CREATE")"${formatLabel(p.format)}，绑定刚才预览的范围与当前内容。包含所选个人笔记和复习卡，不含原视频。生成不代表已保存到设备；失败后不会自动改换来源重试。" else "只处理当前服务器任务或文件，已另存或已被其他应用接收的副本不会被远程删除。")},confirmButton={TextButton(onClick={send(p)},modifier=Modifier.testTag("exports_confirm")){Text("确认")}},dismissButton={TextButton(onClick={confirming=null}){Text("返回核对")}})}
    if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("清除本机原请求？")},text={Text("服务器可能已收到请求。只移除本机重试记录，不取消任务；之后新建操作会使用新的提交标识。")},confirmButton={TextButton(onClick={discard=false;operate{withContext(Dispatchers.IO){journal.discard()};pending=null;ready=true;corrupt=false}},modifier=Modifier.testTag("exports_discard_confirm")){Text("确认清除")}},dismissButton={TextButton(onClick={discard=false}){Text("保留")}})
}
