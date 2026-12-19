package com.fragpicker.android.feature.graph

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder

@Composable
internal fun ConceptMergeDialog(source: JSONObject, request: suspend (String)->JSONObject,
    write: suspend (String,String,JSONObject)->JSONObject, close:()->Unit, merged:(Long)->Unit) {
    val id=source.getLong("id")
    var query by rememberSaveable(id) { mutableStateOf("") }
    var candidates by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var target by remember { mutableStateOf<JSONObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    AlertDialog(onDismissRequest={ if(!busy) close() }, title={ Text("合并知识概念") },
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("当前概念：${source.getString("name")}")
                val chosen=target
                if(chosen==null) {
                    OutlinedTextField(query,{query=it},enabled=!busy,singleLine=true,
                        label={Text("搜索保留的概念")},modifier=Modifier.testTag("merge_query"))
                    TextButton(enabled=!busy && query.isNotBlank() && query.codePointCount(0,query.length)<=128,
                        modifier=Modifier.testTag("merge_search"),onClick={
                            busy=true;error=null
                            scope.launch {
                                try {
                                    candidates=request("/api/v1/concepts?query="+URLEncoder.encode(query,"UTF-8"))
                                        .getJSONArray("items").objects().filter { it.getLong("id")!=id }
                                    searched=true
                                } catch(cancelled:CancellationException){throw cancelled}
                                catch(failure:Exception){error=failureMessage(failure)}
                                finally{busy=false}
                            }
                        }) {Text("查找")}
                    if(searched && candidates.isEmpty()) Text("未找到其他概念，请换个名称。")
                    LazyColumn(Modifier.heightIn(max=220.dp)) {
                        items(candidates,key={it.getLong("id")}) { node ->
                            TextButton(enabled=!busy,onClick={target=node;error=null},
                                modifier=Modifier.testTag("merge_target_${node.getLong("id")}")) { Text(node.getString("name")) }
                        }
                    }
                    Text("每次最多显示20个匹配，请输入更具体的名称。",style=MaterialTheme.typography.bodySmall)
                } else {
                    Text("确认：${source.getString("name")} → ${chosen.getString("name")}")
                    Text("将保留目标名称，迁移别名与原文关联，删除当前节点及合并产生的自连接。此操作不会删除原视频。")
                    TextButton(enabled=!busy,onClick={target=null;error=null}) {Text("重新选择")}
                }
                error?.let {Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("merge_error"))}
                if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton={
            TextButton(enabled=target!=null && !busy,modifier=Modifier.testTag("merge_confirm"),onClick={
                val chosen=target ?: return@TextButton
                busy=true;error=null
                scope.launch {
                    try {
                        val response=write("POST","/api/v1/concepts/$id/merge",JSONObject()
                            .put("targetId",chosen.getLong("id"))
                            .put("expectedSourceName",source.getString("name"))
                            .put("expectedTargetName",chosen.getString("name")))
                        require(response.getLong("id")==chosen.getLong("id"))
                        merged(response.getLong("id"))
                    } catch(cancelled:CancellationException){throw cancelled}
                    catch(failure:Exception){error=failureMessage(failure)}
                    finally{busy=false}
                }
            }) {Text("确认合并")}
        },
        dismissButton={TextButton(enabled=!busy,onClick=close){Text("取消")}})
}
