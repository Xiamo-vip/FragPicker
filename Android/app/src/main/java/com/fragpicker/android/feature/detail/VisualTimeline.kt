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
                val page = request("GET", "?limit=6&afterMs=${after ?: -1}")
                val batch = page.getJSONArray("frames").objects()
                frames = if (after == null) batch else (frames + batch).distinctBy { it.getLong("atMs") }
                cursor = if (page.isNull("nextAfterMs")) null else page.getLong("nextAfterMs")
                status = page.getString("status")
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

private fun label(status: String) = when (status) {
    "NOT_STARTED" -> "尚未分析画面"
    "QUEUED" -> "正在排队"
    "RUNNING" -> "正在提取关键帧和识别文字"
    "READY" -> "已识别画面文字"
    "PARTIAL" -> "部分文字未能识别，已保留画面"
    "IMAGE_ONLY" -> "仅有画面，暂无识别原文"
    "FAILED" -> "画面分析失败"
    "CANCELLED" -> "画面分析已取消"
    else -> "画面与文字"
}

internal fun LazyListScope.visualTimeline(state: VisualTimeline, playable: Boolean, onJump: (Long) -> Unit) {
    item(key = "visual_header") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label(state.status), style = MaterialTheme.typography.titleMedium)
            if (state.frames.isNotEmpty()) Text("画面文字由本地 OCR 识别，请对照原片核实。", style = MaterialTheme.typography.bodySmall)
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
                if (text != null) SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
                else Text(when (frame.optString("ocrStatus")) {
                    "EMPTY" -> "未识别到清晰文字"
                    "DISABLED" -> "未启用文字识别"
                    else -> "文字识别未完成"
                }, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
