package com.fragpicker.android.feature.graph

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private data class Mention(val video:Long,val ordinal:Int,val title:String,val kind:String,
    val start:Long,val end:Long,val text:String)
private data class MentionCursor(val video:Long,val ordinal:Int)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConceptMentions(id:Long,request:suspend(String)->JSONObject,close:()->Unit,play:(VideoDestination)->Unit) {
    var rows by remember(id){mutableStateOf<List<Mention>>(emptyList())}
    var next by remember(id){mutableStateOf<MentionCursor?>(null)}
    var busy by remember{mutableStateOf(false)}
    var loaded by remember(id){mutableStateOf(false)}
    var error by remember(id){mutableStateOf<String?>(null)}
    var retryMore by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    suspend fun fetch(more:Boolean) {
        if(busy)return
        busy=true;error=null;retryMore=more
        try {
            val cursor=if(more)checkNotNull(next) else null
            var path="/api/v1/concepts/$id/segments"
            if(cursor!=null)path+="?afterFragment=${cursor.video}&afterOrdinal=${cursor.ordinal}"
            val page=request(path)
            require(page.getLong("conceptId")==id)
            val incoming=page.getJSONArray("items").objects().map{row->
                Mention(row.getLong("fragmentId"),row.getInt("ordinal"),row.optionalString("title")?:"未命名视频",
                    row.getString("sourceKind"),row.getLong("startMs"),row.getLong("endMs"),row.getString("text")).also{
                    require(it.video>0 && it.ordinal>=0 && it.start>=0 && it.end>=it.start)
                    require(it.kind in setOf("TRANSCRIPT","OCR"))
                }
            }
            val continuation=page.optionalObject("next")?.let{
                MentionCursor(it.getLong("fragmentId"),it.getInt("ordinal")).also{key->
                    require(key.video>0 && key.ordinal>=0)
                    require(cursor==null || key.video>cursor.video || key.video==cursor.video && key.ordinal>cursor.ordinal)
                }
            }
            rows=(if(more)rows+incoming else incoming).distinctBy{it.video to it.ordinal}
            next=continuation;loaded=true
        } catch(cancelled:CancellationException){throw cancelled}
        catch(failure:Exception){error=failureMessage(failure)}
        finally{busy=false}
    }
    LaunchedEffect(id){fetch(false)}
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Scaffold(topBar={TopAppBar(title={Text("概念关联片段")},navigationIcon={
            TextButton(onClick=close,modifier=Modifier.testTag("mentions_close")){Text("返回")}
        })}){padding->
            LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("mentions_list"),
                contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                error?.let{message->item{
                    Text(message,color=MaterialTheme.colorScheme.error)
                    TextButton(enabled=!busy,onClick={scope.launch{fetch(retryMore)}},modifier=Modifier.testTag("mentions_retry")){Text("重试")}
                }}
                if(loaded && rows.isEmpty() && error==null && !busy)item{Text("暂时没有可用的原文片段，请返回刷新概念。")}
                items(rows,key={"${it.video}:${it.ordinal}"}){row->
                    ElevatedCard(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                            Text(row.title,style=MaterialTheme.typography.titleMedium)
                            Text(if(row.kind=="OCR")"画面文字" else "视频转写")
                            SelectionContainer{Text(row.text)}
                            TextButton(onClick={play(VideoDestination(row.video,row.start,row.end.takeIf{it>row.start},row.text))},
                                modifier=Modifier.testTag("mention_play_${row.video}_${row.ordinal}")){
                                Text("回看 · "+timestamp(row.start)+(if(row.end>row.start)" — "+timestamp(row.end) else ""))
                            }
                        }
                    }
                }
                if(next!=null)item{TextButton(enabled=!busy,onClick={scope.launch{fetch(true)}},
                    modifier=Modifier.testTag("mentions_more")){Text("加载更多")}}
            }
        }
    }
}
