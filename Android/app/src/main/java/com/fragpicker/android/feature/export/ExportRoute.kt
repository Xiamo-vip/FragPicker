package com.fragpicker.android.feature.export

import android.app.Activity
import android.content.*
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal data class ExportDocumentChoice(val uri:Uri,val flags:Int)
internal class ExportCreateDocument(private val mime:String):ActivityResultContract<String,ExportDocumentChoice?>(){
    override fun createIntent(context:Context,input:String)=Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE,input).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    override fun parseResult(resultCode:Int,intent:Intent?)=if(resultCode==Activity.RESULT_OK)intent?.data?.let{ExportDocumentChoice(it,intent.flags)}else null
}
@Composable
internal fun ExportButton(api:JsonApi,selection:ExportSelection,label:String="导出",tag:String="export_entry"){
    var open by rememberSaveable(api.userId,api.baseUrl,selection.scope,selection.ids.joinToString(",")){mutableStateOf(false)}
    TextButton(onClick={open=true},modifier=Modifier.testTag(tag)){Text(label)}
    if(open)Dialog(onDismissRequest={open=false},properties=DialogProperties(usePlatformDefaultWidth=false)){Surface(Modifier.fillMaxSize()){ExportRoute(api,selection){open=false}}}
}

@Composable
internal fun ExportRoute(api:JsonApi,initial:ExportSelection?=null,close:()->Unit){
    val appContext=LocalContext.current.applicationContext
    key(api.userId,api.baseUrl,initial?.json()?.toString()){
        val local=remember(api.userId,api.baseUrl){runCatching{ExportStore(appContext,api.userId,api.baseUrl)}.getOrNull()}
        if(local==null)Column(Modifier.fillMaxSize().padding(24.dp)){
            Text("本机导出记录格式异常，请清除记录后重新进入。")
            Button(onClick={ExportStore.clearAll(appContext);close()}){Text("清除此设备导出记录与分享缓存")}
            TextButton(onClick=close){Text("返回")}
        } else ExportRouteBody(api,initial,close,local)
    }
}
@Composable
private fun ExportRouteBody(api:JsonApi,initial:ExportSelection?,close:()->Unit,local:ExportStore){
    val context=LocalContext.current;val appContext=context.applicationContext
    val registry=LocalActivityResultRegistryOwner.current!!.activityResultRegistry;val lifecycle=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
        val client=remember(api){ExportClient{m,p,b->api.request(m,p,b)}};val transfers=remember(api,local){ExportTransfers(appContext,api,local)}
        var delivery by remember{mutableStateOf<ExportDelivery?>(null)};var saved by remember{mutableStateOf<ExportSaved?>(null)};var progress by remember{mutableStateOf<ExportProgress?>(null)}
        var busy by remember{mutableStateOf(false)};var job by remember{mutableStateOf<Job?>(null)};var error by remember{mutableStateOf<String?>(null)};var notice by remember{mutableStateOf<String?>(null)};var corrupt by remember{mutableStateOf(false)}
        var launcher by remember{mutableStateOf<ActivityResultLauncher<String>?>(null)};var launchId by remember{mutableStateOf<String?>(null)};var discard by remember{mutableStateOf(false)};var clear by remember{mutableStateOf(false)};var localVersion by remember{mutableLongStateOf(0)}
        suspend fun readLocal(){val version=localVersion;val values=withContext(Dispatchers.IO){local.prune();local.delivery() to local.saved()};if(version==localVersion){delivery=values.first;saved=values.second;corrupt=false}}
        fun transfer(d:ExportDelivery){if(busy)return;busy=true;error=null;notice=null;job=scope.launch{
            var lease:ExportLease?=null;var published:ExportShare?=null;var handedOff=false
            try{
                lease=withContext(Dispatchers.IO){local.claim(d)};val owned=lease!!
                val update:(ExportProgress)->Unit={p->progress=p}
                if(d.mode=="SAVE"){
                    val result=transfers.save(owned,update);localVersion++;saved=result;delivery=null;notice="已保存并回读校验完整文件。已保存副本不会自动随服务器变化撤回。"
                }else{
                    published=transfers.share(owned,update);currentCoroutineContext().ensureActive();local.check(owned)
                    context.startActivity(Intent.createChooser(exportShareIntent(appContext,published!!),"分享知识导出"));handedOff=true
                    withContext(NonCancellable+Dispatchers.IO){local.finish(owned)};localVersion++;delivery=null;notice="已打开系统分享；是否接收由目标应用决定。分享副本不自动同步服务器变化。"
                }
            }catch(e:CancellationException){notice="文件操作已暂停，原记录保留。若已选择文档，目标可能尚未写完；继续保存会覆盖本次新建文档。";throw e}
            catch(e:Exception){error=exportFailure(e)+if(d.mode=="SAVE" && d.uri!=null)" 所选文档可能为空或未写完，尚未确认保存成功。" else ""}
            finally{
                withContext(NonCancellable+Dispatchers.IO){lease?.let{local.release(it)};if(!handedOff)published?.let{runCatching{local.removeShare(it)}}}
                progress=null;busy=false
            }
        }}
        fun prepare(m:ExportMeta,mode:String){if(busy || delivery!=null || corrupt)return;error=null;scope.launch{try{val fresh=currentExport(m,{client.get(m.id)},{withContext(Dispatchers.IO){local.clearShares(m.id)}});val prepared=withContext(Dispatchers.IO){local.prepare(fresh,mode)};localVersion++;delivery=prepared;if(mode=="SAVE")launchId=delivery!!.id else transfer(delivery!!)}catch(e:CancellationException){throw e}catch(e:Exception){error=exportFailure(e)}}}
        val waiting=delivery?.takeIf{it.mode=="SAVE" && it.uri==null}
        DisposableEffect(waiting?.id){
            val d=waiting;val registered=if(d!=null)registry.register("fragpicker-export-save-${d.id}",ExportCreateDocument(d.meta.mime)){choice->
                scope.launch{
                    try{
                        if(choice==null){withContext(NonCancellable+Dispatchers.IO){if(local.delivery()==d)local.abandonDelivery()};if(delivery?.id==d.id){localVersion++;delivery=null};notice="已取消选择保存位置；未下载或写入文件。"}
                        else {
                            val attached=withContext(NonCancellable+Dispatchers.IO){local.attach(d,choice.uri,choice.flags)};localVersion++;delivery=attached
                            lifecycle.currentStateFlow.first{it.isAtLeast(Lifecycle.State.STARTED)};currentCoroutineContext().ensureActive();transfer(attached)
                        }
                    }catch(e:CancellationException){throw e}catch(e:Exception){error=exportFailure(e)}
                }
            }else null
            launcher=registered
            onDispose{registered?.unregister();if(launcher===registered)launcher=null}
        }
        LaunchedEffect(waiting?.id,launcher,launchId){val d=waiting;val l=launcher;if(d!=null && l!=null && launchId==d.id){launchId=null;try{l.launch(d.meta.filename)}catch(e:Exception){error=exportFailure(e)}}}
        LaunchedEffect(lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){try{readLocal()}catch(e:Exception){corrupt=true;error=exportFailure(e)};try{awaitCancellation()}finally{job?.cancel()}}}
        DisposableEffect(Unit){onDispose{job?.cancel()}}
        ExportScreen(client,local,initial,close,{prepare(it,"SAVE")},{prepare(it,"SHARE")},busy,delivery!=null || corrupt){
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                error?.let{Text(it,Modifier.testTag("exports_transfer_error"),color=MaterialTheme.colorScheme.error)}
                notice?.let{Text(it,Modifier.testTag("exports_transfer_notice"))}
                progress?.let{p->Text(p.phase+(if(p.total>0)" · ${sizeLabel(p.done)} / ${sizeLabel(p.total)}" else ""),Modifier.testTag("exports_transfer_progress"));if(p.total>0)LinearProgressIndicator(progress={p.done.toFloat()/p.total.toFloat()},modifier=Modifier.fillMaxWidth())}
                if(busy)OutlinedButton(onClick={job?.cancel()},modifier=Modifier.testTag("exports_transfer_pause")){Text("暂停文件操作，保留记录")}
                delivery?.let{d->OutlinedCard{Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text("待完成${if(d.mode=="SAVE")"保存" else "分享"}：任务 ${d.meta.id} · ${formatLabel(d.meta.format)}",Modifier.testTag("exports_delivery"))
                    Text(if(d.mode=="SAVE" && d.uri==null)"正在等待系统选择结果。若上次未打开选择器，可清除此记录后重新选择。" else "不会自动重试下载或写入。继续时会重新核对服务器文件；保存将覆盖这次新建的目标文档，完成后回读校验。")
                    if(d.mode=="SHARE" || d.uri!=null)Button(onClick={transfer(d)},enabled=!busy && !corrupt,modifier=Modifier.testTag("exports_delivery_resume")){Text(if(d.mode=="SAVE")"继续保存到已选位置" else "重新下载后分享")}
                    TextButton(onClick={discard=true},enabled=!busy,modifier=Modifier.testTag("exports_delivery_discard")){Text("放弃本机文件操作记录")}
                }}}
                saved?.let{s->Text("上次保存已回读校验：任务 ${s.meta.id}",Modifier.testTag("exports_saved"));OutlinedButton(onClick={try{context.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(s.uri),s.meta.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),"打开已保存副本"))}catch(e:Exception){error="文档可能已移动或访问授权已失效，可在系统文件中核对。"}},enabled=!busy,modifier=Modifier.testTag("exports_open_saved")){Text("打开已保存副本")}}
                TextButton(onClick={clear=true},enabled=!busy,modifier=Modifier.testTag("exports_clear_local")){Text("清除此设备导出记录与分享缓存")}
            }
        }
        if(discard)AlertDialog(onDismissRequest={discard=false},title={Text("放弃本机保存／分享记录？")},text={Text("不取消服务器任务，不删除用户已选或已保存的文档。未完成的目标可能需要在系统文件中自行核对。迟到的旧选择结果不会用于新的导出。")},confirmButton={TextButton(onClick={discard=false;scope.launch{try{withContext(Dispatchers.IO){local.abandonDelivery()};localVersion++;delivery=null}catch(e:Exception){error=exportFailure(e)}}},modifier=Modifier.testTag("exports_delivery_discard_confirm")){Text("确认放弃")}},dismissButton={TextButton(onClick={discard=false}){Text("保留")}})
        if(clear)AlertDialog(onDismissRequest={clear=false},title={Text("清除此设备导出记录？")},text={Text("移除本机原请求、保存记录与分享缓存并撤回缓存读取授权。服务器任务与用户已另存的文档保留；未写完文档可能需要自行核对。之后请重新进入此页。")},confirmButton={TextButton(onClick={clear=false;scope.launch{withContext(Dispatchers.IO){ExportStore.clearAll(appContext)};close()}},modifier=Modifier.testTag("exports_clear_local_confirm")){Text("确认清除")}},dismissButton={TextButton(onClick={clear=false}){Text("保留")}})
}
