package com.fragpicker.android.feature.detail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

private data class CaptionWindow(val requestedMs: Long, val lines: List<VideoChapter>, val nextMs: Long?) {
    fun covers(ms: Long): Boolean = ms >= requestedMs && (nextMs == null || ms < nextMs)
}

@Composable
internal fun CaptionPanel(position: Long, fullscreen: Boolean, load: suspend (Long) -> JSONObject, seek: (Long) -> Unit) {
    var window by remember { mutableStateOf<CaptionWindow?>(null) }
    var failed by remember { mutableStateOf(false) }
    var enabled by rememberSaveable { mutableStateOf(true) }
    val latestPosition by rememberUpdatedState(position)
    val current = window
    // Do not cancel an in-flight request on every playback tick. A far seek can invalidate
    // the returned window; switching its identity re-evaluates the position immediately.
    val needsWindow = enabled && !failed && current?.covers(position) != true
    LaunchedEffect(needsWindow, current) {
        if (!needsWindow) return@LaunchedEffect
        val at = latestPosition
        try {
            val body = load(at)
            val lines = body.getJSONArray("items").objects().map {
                VideoChapter(it.getInt("ordinal"), it.getLong("startMs"), it.getLong("endMs"),
                    it.getString("text") + if (it.optBoolean("truncated")) "…" else "")
            }
            window = CaptionWindow(at, lines, body.optionalLong("nextMs")?.takeIf { it > at })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    if (!enabled || failed) {
        TextButton(onClick = { enabled = true; failed = false }) { Text(if (failed) "重新加载字幕" else "显示字幕") }
        return
    }
    if (current == null || needsWindow) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val lines = current.lines
    if (lines.isEmpty()) return
    val active = lines.indexOfLast { position in it.startMs until it.endMs }
    val previous = lines.lastOrNull { it.startMs < (lines.getOrNull(active)?.startMs ?: position) }
    val next = lines.firstOrNull { it.startMs > position }?.startMs ?: current.nextMs
    if (fullscreen) {
        Text(lines.getOrNull(active)?.text.orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("fullscreen_caption"))
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = previous != null, onClick = { previous?.let { seek(it.startMs) } },
            modifier = Modifier.testTag("caption_previous")) { Text("上一句") }
        TextButton(onClick = { enabled = false }) { Text("隐藏字幕") }
        TextButton(enabled = next != null, onClick = { next?.let(seek) },
            modifier = Modifier.testTag("caption_next")) { Text("下一句") }
    }
    val scroll = rememberLazyListState()
    LaunchedEffect(current, active) {
        if (active >= 0) scroll.scrollToItem(active)
    }
    LazyColumn(Modifier.fillMaxWidth().height(112.dp).testTag("caption_list"), state = scroll) {
        itemsIndexed(lines, key = { _, cue -> cue.ordinal }) { index, cue ->
            val highlighted = index == active
            Surface(color = if (highlighted) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()
                    .semantics { selected = highlighted }.testTag("cue_${cue.ordinal}").clickable { seek(cue.startMs) }) {
                Text("${timestamp(cue.startMs)}  ${cue.text}", modifier = Modifier.padding(8.dp),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
