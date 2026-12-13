package com.fragpicker.android.feature.intent

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.core.network.optionalString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class IntentKind(val label: String) {
    USE_LATER("以后要用"), LEARNING("正在学习"), PROJECT("项目参考"), INSPIRATION("灵感来源"),
    PRACTICE("值得实践"), EXAM("准备考试"), WATCH_LATER("暂时没时间看"), CUSTOM("自定义"), NONE("未设置")
}

internal class IntentEditor(
    val fragmentId: Long,
    private val request: suspend (String, JSONObject?) -> JSONObject
) {
    var kind by mutableStateOf(IntentKind.NONE)
        private set
    var custom by mutableStateOf("")
        private set
    var revision by mutableStateOf<Long?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var stale by mutableStateOf(false)
        private set

    suspend fun load() = update(null)

    suspend fun save(choice: IntentKind, text: String): Boolean {
        val version = revision ?: return false
        if (stale) return false
        val body = JSONObject().put("kind", choice.name).put("revision", version)
        if (choice == IntentKind.CUSTOM) body.put("customLabel", text.trim())
        return update(body)
    }

    private suspend fun update(body: JSONObject?): Boolean {
        if (busy) return false
        busy = true
        error = null
        try {
            val item = request(if (body == null) "GET" else "PUT", body)
            require(item.getLong("fragmentId") == fragmentId)
            val nextKind = IntentKind.valueOf(item.getString("kind"))
            val nextRevision = item.getLong("revision")
            val label = item.optionalString("customLabel").orEmpty()
            require(nextRevision >= 0 && (nextKind == IntentKind.CUSTOM) == label.isNotEmpty())
            kind = nextKind
            custom = label
            revision = nextRevision
            stale = false
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if ((failure as? AuthApiFailure)?.code == "INTENT_CHANGED") stale = true
            error = if (stale) "其他设备已修改意图，请重新读取后再选择。" else failureMessage(failure)
            return false
        } finally {
            busy = false
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IntentPanel(editor: IntentEditor) {
    val scope = rememberCoroutineScope()
    var editing by remember(editor) { mutableStateOf(false) }
    val ready = editor.revision != null && !editor.stale
    val current = editor.custom.ifEmpty { editor.kind.label }
    TextButton(enabled = !editor.busy, modifier = Modifier.testTag("intent_edit"), onClick = {
        if (ready) editing = true else scope.launch { editor.load() }
    }) {
        Text(when {
            editor.busy -> "正在同步收藏意图…"
            !ready -> "重新读取收藏意图"
            else -> "收藏意图 · $current"
        })
    }
    if (!editing) {
        editor.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        return
    }
    IntentDialog(editor.kind, editor.custom, editor.busy, editor.stale, editor.error,
        onReload = { scope.launch { if (editor.load()) editing = false } },
        onDismiss = { editing = false },
        onSave = { choice, draft -> scope.launch { if (editor.save(choice, draft)) editing = false } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IntentDialog(
    initial: IntentKind, custom: String, busy: Boolean = false, stale: Boolean = false,
    error: String? = null, onReload: (() -> Unit)? = null, onDismiss: () -> Unit,
    onSave: (IntentKind, String) -> Unit
) {
    val ready = !stale
    var choice by rememberSaveable { mutableStateOf(initial) }
    var draft by rememberSaveable { mutableStateOf(custom) }
    val label = draft.trim()
    val length = label.codePointCount(0, label.length)
    val valid = choice != IntentKind.CUSTOM || (length in 1..80 && label.none { it.isISOControl() }
        && label.any { !it.isWhitespace() && it.category != CharCategory.FORMAT })
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text("为什么收藏？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("随时可以修改，不影响原来的备注。", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IntentKind.entries.forEach { option ->
                        FilterChip(selected = choice == option, onClick = { choice = option },
                            enabled = !busy && ready, modifier = Modifier.testTag("intent_${option.name}"),
                            label = { Text(if (option == IntentKind.NONE) "清空意图" else option.label) })
                    }
                }
                if (choice == IntentKind.CUSTOM) {
                    OutlinedTextField(draft, { draft = it }, label = { Text("自定义意图") },
                        singleLine = true, isError = !valid, enabled = ready && !busy,
                        supportingText = { Text("$length / 80") },
                        modifier = Modifier.fillMaxWidth().testTag("intent_custom"))
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            if (stale && onReload != null) {
                TextButton(enabled = !busy, modifier = Modifier.testTag("intent_reload"),
                    onClick = onReload) { Text("读取最新意图") }
            } else {
                Button(enabled = valid && !busy, modifier = Modifier.testTag("intent_save"), onClick = {
                    onSave(choice, if (choice == IntentKind.CUSTOM) label else "")
                }) { Text("保存") }
            }
        })
}
