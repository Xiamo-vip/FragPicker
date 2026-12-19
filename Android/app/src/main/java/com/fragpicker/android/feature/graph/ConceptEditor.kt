package com.fragpicker.android.feature.graph

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.failureMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConceptEditor(node: JSONObject, write: suspend (String,String,JSONObject) -> JSONObject,
                           close: () -> Unit, saved: () -> Unit) {
    val id = node.getLong("id")
    var name by rememberSaveable(id) { mutableStateOf(node.getString("name")) }
    var kind by rememberSaveable(id) { mutableStateOf(node.optString("kind","CONCEPT")) }
    var alias by rememberSaveable(id) { mutableStateOf(false) }
    var aliasText by rememberSaveable(id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val text = if (alias) aliasText else name
    val valid = text.isNotBlank() && text.codePointCount(0,text.length) <= 128 && text.none { it.isISOControl() }
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("纠正知识概念") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row {
                    FilterChip(!alias, { if (!busy) alias = false }, label = { Text("名称与类型") })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(alias, { if (!busy) alias = true }, label = { Text("添加别名") }, modifier = Modifier.testTag("concept_alias_mode"))
                }
                OutlinedTextField(text, { if(alias) aliasText=it else name=it }, enabled = !busy,
                    label = { Text(if(alias) "别名" else "概念名称") }, modifier = Modifier.testTag("concept_name"), singleLine = true)
                if (!alias) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("CONCEPT" to "概念","TERM" to "术语","PERSON" to "人物","WORK" to "作品",
                        "EXAMPLE" to "案例","METHOD" to "方法","STEP" to "步骤").forEach { (code,label) ->
                        FilterChip(kind==code, { kind=code }, enabled = !busy, label = { Text(label) },
                            modifier = Modifier.testTag("concept_kind_$code"))
                    }
                }
                Text("原文与关系依据不会改写。旧名称仍可用于搜索。", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("concept_error")) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = valid && !busy, modifier = Modifier.testTag("concept_save"), onClick = {
                busy=true; error=null
                scope.launch {
                    try {
                        val response = if(alias) write("POST","/api/v1/concepts/$id/aliases",JSONObject().put("name",aliasText))
                        else write("PUT","/api/v1/concepts/$id",JSONObject().put("expectedName",node.getString("name")).put("name",name).put("kind",kind))
                        require(response.getLong("id")==id)
                        saved()
                    } catch(cancelled: CancellationException) { throw cancelled }
                    catch(failure: Exception) { error=failureMessage(failure) }
                    finally { busy=false }
                }
            }) { Text("确认保存") }
        },
        dismissButton = { TextButton(onClick=close,enabled = !busy) { Text("取消") } })
}
