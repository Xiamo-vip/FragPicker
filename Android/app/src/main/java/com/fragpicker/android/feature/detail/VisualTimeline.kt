package com.fragpicker.android.feature.detail

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.loadCover
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class VisualTimeline(
    private val scope: CoroutineScope,
    private val request: suspend (String, String) -> JSONObject
) {
    var status by mutableStateOf("")
        private set
    var errorCode by mutableStateOf<String?>(null)
        private set
    var canProcess by mutableStateOf(false)
        private set
    var frames by mutableStateOf(emptyList<JSONObject>())
        private set
    var cursor by mutableStateOf<Long?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun load(after: Long? = null, action: String? = null) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                if (action != null) request("POST", "/$action")
                val page = request("GET", "?limit=6&includeNotes=true&afterMs=${after ?: -1}")
                val batch = page.getJSONArray("frames").objects()
                frames = if (after == null) batch else (frames + batch).distinctBy { it.getLong("atMs") }
                cursor = if (page.isNull("nextAfterMs")) null else page.getLong("nextAfterMs")
                status = page.getString("status")
                errorCode = page.optionalString("errorCode")
                canProcess = page.optBoolean("canProcess")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = failureMessage(e)
            } finally {
                busy = false
            }
        }
    }
}

private fun label(status: String, errorCode: String?) = when (status) {
    "NOT_STARTED" -> "尚未分析画面"
    "QUEUED" -> "正在排队"
    "RUNNING" -> "正在提取关键帧和识别文字"
    "READY" -> "已识别画面文字"
    "PARTIAL" -> when (errorCode) {
        "VISUAL_CAPTION_INCOMPLETE" -> "部分画面缺少模型描述，已保留关键帧"
        "VISUAL_EMBEDDING_INCOMPLETE" -> "部分画面暂未加入语义搜索"
        "VISUAL_OCR_INCOMPLETE" -> "部分文字未能识别，已保留画面"
        else -> "部分画面分析未完成"
    }
    "IMAGE_ONLY" -> "已提取关键帧，暂无画面原文"
    "FAILED" -> "画面分析失败"
    "CANCELLED" -> "画面分析已取消"
    else -> "画面与文字"
}

internal fun LazyListScope.visualTimeline(state: VisualTimeline, playable: Boolean, onJump: (Long) -> Unit) {
    item(key = "visual_header") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label(state.status, state.errorCode), style = MaterialTheme.typography.titleMedium)
            if (state.frames.any { it.optionalString("ocrText") != null }) {
                Text("画面文字由本地 OCR 识别，请对照原片核实。", style = MaterialTheme.typography.bodySmall)
            }
            Row {
                TextButton(onClick = { state.load() }, enabled = !state.busy) { Text("刷新画面") }
                val action = when (state.status) {
                    "NOT_STARTED" -> "start" to "分析此视频"
                    "FAILED", "CANCELLED" -> "retry" to "重新分析"
                    "QUEUED", "RUNNING" -> "cancel" to "取消分析"
                    else -> null
                }
                if (action != null && (state.canProcess || action.first == "cancel")) {
                    FilledTonalButton(onClick = { state.load(action = action.first) }, enabled = !state.busy) {
                        Text(action.second)
                    }
                }
            }
            if (!state.canProcess && state.status == "NOT_STARTED") Text("视频保存完成且服务启用后可分析。")
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    items(state.frames, key = { "frame_" + it.getLong("atMs") }) { frame ->
        val at = frame.getLong("atMs")
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FramePicture(frame.optionalObject("image")?.optionalString("url"), at)
                val text = frame.optionalString("ocrText")
                frame.optionalObject("studyNote")?.let { FrameNotes(it, at, text, playable, onJump) }
                if (text != null) {
                    Text("画面文字 · OCR", style = MaterialTheme.typography.labelMedium)
                    SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
                }
                else Text(when (frame.optString("ocrStatus")) {
                    "EMPTY" -> "未识别到清晰文字"
                    "DISABLED" -> "未启用文字识别"
                    else -> "文字识别未完成"
                }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                frame.optionalObject("caption")?.let { FrameCaption(it, at) }
                FilledTonalButton(onClick = { onJump(at) }, enabled = playable,
                    modifier = Modifier.testTag("frame_jump_$at")) { Text("回看 · " + timestamp(at)) }
            }
        }
    }
    state.cursor?.let { after ->
        item(key = "visual_more") {
            TextButton(onClick = { state.load(after) }, enabled = !state.busy) { Text("加载更多画面") }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun FrameNotes(note: JSONObject, at: Long, ocr: String?, playable: Boolean, onJump: (Long) -> Unit) {
    note.optJSONArray("cues")?.objects()?.forEach { cue ->
        val kind = cue.optString("sourceKind")
        val label = when (kind) {
            "KEY_POINT" -> "知识要点"
            "TRANSCRIPT" -> "同期转写"
            else -> return@forEach
        }
        val start = cue.optLong("startMs", -1)
        val end = cue.optLong("endMs", -1)
        val text = cue.optionalString("text") ?: return@forEach
        if (start < 0 || start > at || at >= end || cue.optLong("atMs", -1) != at) return@forEach
        TextButton(onClick = { onJump(start) }, enabled = playable,
            modifier = Modifier.testTag("cue_jump_${kind}_$at")) {
            Text("$label · ${timestamp(start)} – ${timestamp(end)}" +
                if (cue.optBoolean("truncated")) "（节选）" else "")
        }
        SelectionContainer {
            Text(text, Modifier.testTag("cue_${kind}_$at"), style = MaterialTheme.typography.bodyMedium)
        }
    }
    val lines = ocr?.lines() ?: return
    note.optJSONArray("snippets")?.objects()?.take(6)?.forEach { excerpt ->
        val label = when (excerpt.optString("kind")) {
            "FORMULA" -> "疑似公式"
            "CODE" -> "疑似代码"
            "ACTION" -> "操作提示"
            else -> return@forEach
        }
        val line = excerpt.optInt("line")
        val raw = lines.getOrNull(line - 1) ?: return@forEach
        if (raw != excerpt.optionalString("text")) return@forEach
        Text("$label · OCR 第 ${line} 行", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary)
        SelectionContainer {
            Text(raw, Modifier.testTag("snippet_${at}_$line"),
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        }
    }
}

@Composable
private fun FrameCaption(caption: JSONObject, at: Long) {
    if (caption.optionalString("sourceKind") != "MODEL_INFERENCE") return
    val text = caption.optionalString("text")
    val model = caption.optionalString("model")
    if (caption.optString("status") != "OK" || text == null || model == null) {
        Text(if (caption.optString("status") == "UNAVAILABLE") "画面描述模型暂不可用" else "本帧未生成描述",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    var expanded by remember(model, text) { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("画面描述 · 模型推断", style = MaterialTheme.typography.labelLarge)
            SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("caption_text_$at")) }
            Text("这不是视频原文，请对照关键帧核实。", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("caption_model_$at")) {
                Text(if (expanded) "收起模型版本" else "查看模型版本")
            }
            if (expanded) SelectionContainer { Text(model, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun FramePicture(url: String?, at: Long) {
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(url) { mutableStateOf(url == null) }
    LaunchedEffect(url) {
        if (url != null) try {
            bitmap = loadCover(url)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val image = bitmap
    when {
        failed -> Text("画面暂不可用，请刷新画面", style = MaterialTheme.typography.bodySmall)
        image == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> Image(image, "关键帧 " + timestamp(at),
            Modifier.fillMaxWidth().heightIn(max = 400.dp), contentScale = ContentScale.Fit)
    }
}
