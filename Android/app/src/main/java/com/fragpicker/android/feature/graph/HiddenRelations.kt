package com.fragpicker.android.feature.graph

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fragpicker.android.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HiddenRelations(focus:Long,request:suspend(String)->JSONObject,
    write:suspend(String,String,JSONObject)->JSONObject,close:()->Unit) {
    var retry by remember{mutableIntStateOf(0)}
    var rows by remember(focus,retry){mutableStateOf<List<JSONObject>>(emptyList())}
    var next by remember(focus,retry){mutableStateOf<JSONObject?>(null)}
    var loaded by remember(focus,retry){mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember(focus,retry){mutableStateOf<String?>(null)}
    var editing by remember{mutableStateOf<JSONObject?>(null)}
    val scope=rememberCoroutineScope()
    suspend fun fetch(more:Boolean) {
        if(busy)return
        busy=true;error=null
        try {
            val cursor=if(more)checkNotNull(next) else null
            var path="/api/v1/graph/preferences/hidden?focus=$focus"
            if(cursor!=null) {
                val kind=cursor.getString("kind")
                require(kind in setOf("RELATED_TO","PREREQUISITE","SUPPORTS","CONTRASTS","EXAMPLE_OF","PART_OF"))
                path+="&afterSource=${cursor.getLong("source")}&afterTarget=${cursor.getLong("target")}&afterKind=$kind"
            }
            val page=request(path)
            val incoming=page.getJSONArray("items").objects()
            incoming.forEach{preferencePath(it)}
            rows=(if(more)rows+incoming else incoming).distinctBy{preferencePath(it)}
            next=page.optionalObject("next")
            loaded=true
        } catch(cancelled:CancellationException){throw cancelled}
        catch(failure:Exception){error=failureMessage(failure)}
        finally{busy=false}
    }
    LaunchedEffect(focus,retry){fetch(false)}
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Scaffold(topBar={TopAppBar(title={Text("已隐藏关系")},navigationIcon={
            TextButton(onClick=close,modifier=Modifier.testTag("hidden_close")){Text("返回")}
        })}) {padding->
            LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("hidden_list"),
                contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                error?.let{message->item{
                    Text(message,color=MaterialTheme.colorScheme.error)
                    TextButton(enabled=!busy,onClick={scope.launch{fetch(false)}},modifier=Modifier.testTag("hidden_retry")){Text("重新读取")}
                }}
                if(loaded && rows.isEmpty() && error==null && !busy)item{Text("这个概念没有已隐藏的关系。")}
                items(rows,key={preferencePath(it)}){row->
                    ElevatedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text("${row.getString("sourceName")} → ${row.getString("targetName")}")
                            Text("原始关系 · ${row.getString("originalKind")}")
                            TextButton(enabled=!busy,onClick={editing=row},modifier=Modifier.testTag("hidden_manage")){
                                Text("恢复或纠正")
                            }
                        }
                    }
                }
                if(next!=null)item{
                    TextButton(enabled=!busy,onClick={scope.launch{fetch(true)}},modifier=Modifier.testTag("hidden_more")){Text("加载更多")}
                }
            }
        }
        editing?.let{row->
            RelationEditor(row,request,write,{editing=null},{editing=null;retry++})
        }
    }
}
