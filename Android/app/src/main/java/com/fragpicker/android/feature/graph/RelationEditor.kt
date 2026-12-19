package com.fragpicker.android.feature.graph

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal fun preferencePath(edge: JSONObject): String {
    val source=edge.optionalLong("originalSourceId") ?: edge.getLong("sourceId")
    val target=edge.optionalLong("originalTargetId") ?: edge.getLong("targetId")
    val kind=edge.optionalString("originalKind") ?: edge.getString("kind")
    require(source>0 && target>0 && source!=target)
    require(kind in setOf("RELATED_TO","PREREQUISITE","SUPPORTS","CONTRASTS","EXAMPLE_OF","PART_OF"))
    return "/api/v1/graph/preferences?source=$source&target=$target&kind=$kind"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RelationEditor(edge: JSONObject, request: suspend (String)->JSONObject,
    write: suspend (String,String,JSONObject)->JSONObject, close:()->Unit, saved:()->Unit) {
    val path=remember(edge){preferencePath(edge)}
    var revision by remember(path){mutableStateOf<Long?>(null)}
    var hidden by remember(path){mutableStateOf(false)}
    var correction by remember(path){mutableStateOf<String?>(null)}
    var reversed by remember(path){mutableStateOf(false)}
    var error by remember(path){mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var conflict by remember{mutableStateOf(false)}
    var reload by remember{mutableIntStateOf(0)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(path,reload) {
        busy=true;error=null;revision=null
        try {
            val result=request(path)
            hidden=result.getBoolean("hidden")
            correction=result.optionalString("correctedKind")
            reversed=result.getBoolean("reversed")
            revision=result.getLong("revision").also{require(it>=0)}
            conflict=false
        } catch(cancelled:CancellationException){throw cancelled}
        catch(failure:Exception){error=failureMessage(failure)}
        finally{busy=false}
    }
    AlertDialog(onDismissRequest={if(!busy)close()},title={Text("管理知识关系")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("修改仅表示你的整理选择，不改写原文证据。",style=MaterialTheme.typography.bodySmall)
                if(revision!=null) {
                    Row {Text("隐藏这条关系",Modifier.weight(1f));Switch(hidden,{hidden=it},enabled=!busy,modifier=Modifier.testTag("relation_hidden"))}
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        listOf(null to "原始类型","RELATED_TO" to "相关","PREREQUISITE" to "前置",
                            "SUPPORTS" to "支持","CONTRASTS" to "对比","EXAMPLE_OF" to "实例","PART_OF" to "从属").forEach { (code,label)->
                            FilterChip(correction==code,{correction=code;reversed=false},enabled=!busy,label={Text(label)},
                                modifier=Modifier.testTag("relation_kind_${code ?: "ORIGINAL"}"))
                        }
                    }
                    if(correction!=null && correction !in setOf("RELATED_TO","CONTRASTS")) {
                        Row {Text("相对原关系反向",Modifier.weight(1f));Switch(reversed,{reversed=it},enabled=!busy,modifier=Modifier.testTag("relation_reverse"))}
                    }
                }
                if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let {Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("relation_error"))}
                if(!busy && (revision==null || conflict)) TextButton(onClick={reload++},modifier=Modifier.testTag("relation_reload")){Text("重新读取")}
            }
        },
        confirmButton={
            TextButton(enabled=revision!=null && !busy && !conflict,modifier=Modifier.testTag("relation_save"),onClick={
                busy=true;error=null
                scope.launch {
                    try {
                        val result=write("PUT",path,JSONObject().put("expectedRevision",revision)
                            .put("hidden",hidden).put("correctedKind",correction ?: JSONObject.NULL).put("reversed",reversed))
                        require(result.getLong("revision")>checkNotNull(revision))
                        saved()
                    } catch(cancelled:CancellationException){throw cancelled}
                    catch(failure:Exception){
                        conflict=failure is AuthApiFailure && failure.status==409
                        error=if(conflict)"关系已更新，请重新读取后再修改。" else failureMessage(failure)
                    } finally{busy=false}
                }
            }){Text("确认保存")}
        },
        dismissButton={TextButton(enabled=!busy,onClick=close){Text("取消")}})
}
