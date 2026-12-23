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
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.timestamp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject

internal val framePreviewSlots = Semaphore(2)

/** Read only: an exact stored frame, never a cover or a newly submitted visual job. */
internal suspend fun readEvidenceFrame(id: Long, at: Long,
    request: suspend (String) -> JSONObject, decode: suspend (String) -> ImageBitmap): ImageBitmap {
    require(id > 0 && at >= 0)
    val page = request("/api/v1/visual/$id?afterMs=${at - 1}&limit=1")
    require(page.getLong("fragmentId") == id)
    val frames = page.getJSONArray("frames")
    require(frames.length() == 1)
    val frame = frames.getJSONObject(0)
    require(frame.getLong("atMs") == at) { "Exact frame unavailable" }
    return decode(frame.getJSONObject("image").getString("url"))
}

@Composable
internal fun EvidenceFramePreview(api: JsonApi, id: Long, at: Long?, modifier: Modifier = Modifier) {
    EvidenceFrameContent(listOf(api.auth, api.baseUrl, api.userId, id, at), at, modifier,
        publish = { operation -> api.auth.whileOwned(api.userId, operation) }) {
        framePreviewSlots.withPermit {
            readEvidenceFrame(id, requireNotNull(at),
                { api.request("GET", it) }, ::loadCover)
        }
    }
}

@Composable
internal fun EvidenceFrameContent(identity: Any, at: Long?, modifier: Modifier = Modifier,
    publish: suspend (() -> Unit) -> Unit = { it() },
    load: suspend () -> ImageBitmap) {
    var image by remember(identity) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(identity) { mutableStateOf(at == null) }
    var retry by remember(identity) { mutableIntStateOf(0) }
    LaunchedEffect(identity, retry) {
        if (at == null) return@LaunchedEffect
        image = null; failed = false
        try {
            val loaded = load()
            currentCoroutineContext().ensureActive()
            publish { image = loaded }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val loaded = image
        when {
            loaded != null -> Image(loaded, "命中关键帧 ${timestamp(requireNotNull(at))}",
                Modifier.fillMaxSize().testTag("evidence_frame_$at"), contentScale = ContentScale.Fit)
            failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("命中画面暂不可用", modifier = Modifier.testTag("evidence_frame_unavailable"))
                if (at != null) TextButton(onClick = { retry++ }) { Text("重试画面") }
            }
            else -> CircularProgressIndicator(Modifier.testTag("evidence_frame_loading"))
        }
    }
}
