package com.fragpicker.android.feature.offline

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.feature.topic.*
import kotlinx.coroutines.*

@Composable internal fun OfflineClipChoice(topic:TopicRow,client:TopicClient,preview:suspend(List<Long>)->OfflinePreview,chosen:(OfflinePreview)->Unit,close:()->Unit){
    val scope=rememberCoroutineScope();var rows by remember(topic.id){mutableStateOf<List<TopicSegment>>(emptyList())};var next by remember(topic.id){mutableStateOf<Long?>(null)}
    var selected by remember(topic.id){mutableStateOf<Set<Long>>(emptySet())};var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    suspend fun load(before:Long?=null){busy=true;error=null;try{val page=withContext(Dispatchers.IO){client.segments(topic.id,before)};rows=if(before==null)page.items else rows+page.items;next=page.before}catch(e:CancellationException){throw e}catch(e:Exception){error=offlineMessage(e)}finally{busy=false}}
    LaunchedEffect(topic.id){load()}
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text("选择 ${topic.name} 的视频片段")},text={Column{
        Text("主动选择，最多8段；每段0.25–120秒。仅复制已保存的原视频，不生成新内容。大小以编码后的清单为准。")
        Text("已选 ${selected.size} / 8",modifier=Modifier.testTag("offline_clip_selected_count"))
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        LazyColumn(Modifier.heightIn(max=340.dp).testTag("offline_clip_choices")){
            items(rows,key={it.id}){r->val eligible=r.start>=0 && r.end<=14400000 && r.end-r.start in 250..120000
                Row(Modifier.fillMaxWidth()){Checkbox(r.id in selected,{checked->selected=if(checked)selected+r.id else selected-r.id},enabled=!busy && eligible && (r.id in selected || selected.size<8),modifier=Modifier.testTag("offline_clip_choose_${r.id}"));Column{Text(r.title);Text("${r.start/1000.0}–${r.end/1000.0} 秒 · ${if(eligible)r.note else "范围超出当前缓存上限"}")}}
            }
            if(next!=null)item{TextButton(onClick={scope.launch{load(next)}},enabled=!busy,modifier=Modifier.testTag("offline_clip_more")){Text("更多片段")}}
            if(rows.isEmpty() && !busy)item{Text("专题中还没有可选知识片段。请先保存重点片段，或返回下载图文。")}
            if(busy)item{CircularProgressIndicator()}
        }
    }},confirmButton={TextButton(onClick={scope.launch{busy=true;error=null;try{val result=withContext(Dispatchers.IO){preview(selected.sorted())};chosen(result)}catch(e:CancellationException){throw e}catch(e:Exception){error=offlineMessage(e)}finally{busy=false}}},enabled=!busy && selected.isNotEmpty(),modifier=Modifier.testTag("offline_clip_preview")){Text("预览所选片段")}},dismissButton={TextButton(onClick=close,enabled=!busy){Text("返回")}})
}
