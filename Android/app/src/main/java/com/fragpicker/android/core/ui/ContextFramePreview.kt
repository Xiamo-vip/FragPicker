package com.fragpicker.android.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.timestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.net.URI

internal data class FrameSourceInterval(val start: Long, val end: Long?)
internal data class ContextFrameImage(val atMs: Long, val relation: String, val distanceMs: Long, val image: ImageBitmap)

private fun JSONObject.contextLong(name: String): Long = when (val value = opt(name)) {
    is Int -> value.toLong()
    is Long -> value
    else -> error("Expected integer milliseconds")
}
private fun JSONObject.contextEnd(): Long? = if (isNull("endMs")) null else contextLong("endMs")

// Legacy visual snapshots may have endMs == startMs. They still identify one exact frame.
internal fun JSONObject.frameSourcePoint(): Long? = try { contextLong("startMs").takeIf { it >= 0 } }
    catch (_: Exception) { null }

internal fun JSONObject.frameSourceInterval(): FrameSourceInterval? = try {
    val start = contextLong("startMs"); val end = contextEnd()
    if (start < 0 || (end != null && end <= start)) null else FrameSourceInterval(start, end)
} catch (_: Exception) { null }

/** Only a contextual illustration. Exact OCR/image evidence must keep using readEvidenceFrame. */
internal suspend fun readContextFrame(id: Long, source: FrameSourceInterval,
    request: suspend (String) -> JSONObject, decode: suspend (String) -> ImageBitmap): ContextFrameImage? {
    require(id > 0 && source.start >= 0 && (source.end == null || source.end > source.start))
    val page = request("/api/v1/visual/$id/reference?startMs=${source.start}" +
        (source.end?.let { "&endMs=$it" } ?: ""))
    require(page.contextLong("fragmentId") == id && page.contextLong("startMs") == source.start && page.contextEnd() == source.end)
    require(page.optString("purpose") == "CONTEXT_ONLY")
    val maximum = page.contextLong("maxDistanceMs"); require(maximum in 0..10_000L)
    val relation = page.getString("relation")
    if (relation == "UNAVAILABLE") {
        require(page.isNull("frame") && page.isNull("distanceMs"))
        return null
    }
    val frame = page.getJSONObject("frame"); val at = frame.contextLong("atMs")
    val distance = page.contextLong("distanceMs"); require(at >= 0)
    when (relation) {
        "EXACT" -> require(at == source.start && distance == 0L)
        "IN_INTERVAL" -> require(source.end != null && at > source.start && at < source.end && distance == 0L)
        "NEARBY" -> {
            require(at < source.start || (source.end?.let { at >= it } ?: (at > source.start)))
            val expected = if (at < source.start) source.start - at else at - (source.end?.minus(1) ?: source.start)
            require(distance == expected && distance in 1..maximum)
        }
        else -> error("Unknown frame relation")
    }
    val url = frame.getJSONObject("image").opt("url") as? String ?: error("Frame image unavailable")
    val uri = URI(url); require(uri.scheme == "https" && uri.host != null && uri.userInfo == null)
    return ContextFrameImage(at, relation, distance, decode(url))
}

internal fun contextFrameCaption(frame: ContextFrameImage): String {
    val at = timestamp(frame.atMs) + "." + (frame.atMs % 1000).toString().padStart(3, '0')
    val label = when (frame.relation) { "EXACT" -> "来源时间画面"; "IN_INTERVAL" -> "区间内画面"; else -> "附近画面" }
    val gap = if (frame.relation == "NEARBY") "（相距 ${frame.distanceMs / 1000}.${(frame.distanceMs % 1000).toString().padStart(3, '0')} 秒）" else ""
    return "$label · $at$gap\n仅作上下文插图，不代表视觉证据"
}

@Composable
internal fun ContextFramePreview(api: JsonApi, id: Long, source: FrameSourceInterval?, modifier: Modifier = Modifier) {
    ContextFrameContent(listOf(api.auth, api.baseUrl, api.userId, id, source), source != null, modifier,
        publish = { operation -> api.auth.whileOwned(api.userId, operation) }) {
        framePreviewSlots.withPermit { readContextFrame(id, requireNotNull(source), { api.request("GET", it) }, ::loadCover) }
    }
}

@Composable
internal fun ContextFrameContent(identity: Any, validSource: Boolean, modifier: Modifier = Modifier,
    publish: suspend (() -> Unit) -> Unit = { it() }, load: suspend () -> ContextFrameImage?) {
    var result by remember(identity) { mutableStateOf<ContextFrameImage?>(null) }
    var loading by remember(identity) { mutableStateOf(validSource) }
    var failed by remember(identity) { mutableStateOf(false) }
    var retry by remember(identity) { mutableIntStateOf(0) }
    LaunchedEffect(identity, retry) {
        if (!validSource) return@LaunchedEffect
        result = null; loading = true; failed = false
        try {
            val loaded = load(); currentCoroutineContext().ensureActive()
            publish { result = loaded; loading = false }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true; loading = false }
    }
    val loaded = result
    Column(modifier) {
        Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
            when {
                loaded != null -> Image(loaded.image, "来源上下文画面 ${timestamp(loaded.atMs)}",
                    Modifier.fillMaxSize().testTag("context_frame_${loaded.atMs}"), contentScale = ContentScale.Fit)
                loading -> CircularProgressIndicator(Modifier.testTag("context_frame_loading"))
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(when { !validSource -> "来源缺少有效时间，暂无关联画面"; failed -> "关联画面暂不可用"; else -> "此片段暂无关联画面" },
                        modifier = Modifier.testTag(if (failed) "context_frame_error" else "context_frame_missing"))
                    if (validSource) TextButton(onClick = { retry++ }) { Text(if (failed) "重试画面" else "刷新画面") }
                }
            }
        }
        if (loaded != null) Text(contextFrameCaption(loaded), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp).testTag("context_frame_caption_${loaded.atMs}"))
    }
}
