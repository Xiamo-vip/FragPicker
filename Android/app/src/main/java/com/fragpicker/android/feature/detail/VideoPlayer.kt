package com.fragpicker.android.feature.detail

import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fragpicker.android.core.network.timestamp
import kotlinx.coroutines.delay

@Composable
fun VideoPlayer(url: String, seekMs: Long, seekVersion: Int, onRefresh: () -> Unit, revision: Int = 0,
                chapters: List<VideoChapter> = emptyList(), knownDurationMs: Long = 0,
                clipStartMs: Long? = null, clipEndMs: Long? = null,
                playOnSeek: Boolean = false, captions: (suspend (Long) -> org.json.JSONObject)? = null,
                onMark: ((Long, Long) -> Unit)? = null, onClipFinished: (() -> Unit)? = null) {
    var view by remember { mutableStateOf<VideoView?>(null) }
    var media by remember { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(url, revision) { mutableStateOf(false) }
    var failed by remember(url, revision) { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var autoStart by rememberSaveable { mutableStateOf(clipStartMs != null) }
    var repeatClip by rememberSaveable { mutableStateOf(false) }
    var position by rememberSaveable { mutableLongStateOf(clipStartMs ?: 0L) }
    var duration by remember(url, revision) { mutableLongStateOf(knownDurationMs) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var speedMenu by remember { mutableStateOf(false) }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(true) }
    var playerMessage by remember { mutableStateOf<String?>(null) }
    var ended by remember(url, revision, seekVersion, clipStartMs, clipEndMs) { mutableStateOf(false) }
    var validBounds by remember(url, revision) { mutableStateOf(true) }
    val latestFinish by rememberUpdatedState(onClipFinished)
    val latestClipStart by rememberUpdatedState(clipStartMs)
    // Keep frame-accurate seeks unless a network source preview actually stops making progress.
    var initialSeekSettled by remember(url, revision, clipStartMs) { mutableStateOf(false) }
    var recoveryVersion by remember(url, revision, clipStartMs) { mutableIntStateOf(0) }
    var preroll by remember(url, revision, clipStartMs) { mutableStateOf(false) }
    var recoverySeekCompleted by remember(url, revision, clipStartMs) { mutableStateOf(false) }
    val recoverNetworkStart = clipStartMs != null && clipStartMs >= 0 && clipStartMs < duration &&
        onClipFinished == null && Uri.parse(url).scheme in setOf("http", "https")
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val clipEnd = clipEndMs?.coerceAtMost(duration)?.takeIf { clipStartMs != null && it > clipStartMs }
    fun seek(value: Long) {
        position = value.coerceIn(0, duration.coerceAtLeast(0)).coerceAtMost(Int.MAX_VALUE.toLong())
        if (repeatClip && clipStartMs != null && clipEnd != null && position !in clipStartMs until clipEnd) repeatClip = false
        if (prepared) {
            if (clipStartMs == null) view?.seekTo(position.toInt())
            else media?.seekTo(position, MediaPlayer.SEEK_CLOSEST)
        }
    }
    fun pause() {
        autoStart = false
        if (prepared) { position = view?.currentPosition?.toLong() ?: position; view?.pause() }
        playing = false
    }
    fun finishClip() {
        if (!ended && foreground && validBounds) { ended = true; pause(); latestFinish?.invoke() }
    }
    fun leaveFullscreen() { pause(); fullscreen = false; prepared = false }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) { pause(); foreground = false }
            else if (event == Lifecycle.Event.ON_RESUME) foreground = true
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); view?.stopPlayback() }
    }
    LaunchedEffect(url, revision) { playing = false; playerMessage = null }
    LaunchedEffect(seekVersion) {
        if (seekVersion > 0) {
            autoStart = playOnSeek && !prepared
            repeatClip = false
            // Preserve requested position while media metadata is still loading.
            position = seekMs.coerceIn(0, Int.MAX_VALUE.toLong())
            if (prepared) {
                seek(position)
                if (playOnSeek && foreground) { view?.start(); playing = true }
            }
        }
    }
    LaunchedEffect(playing, prepared, fullscreen, clipEnd, repeatClip) {
        val seekStartedAt = android.os.SystemClock.elapsedRealtime()
        while (playing && prepared && foreground) {
            position = view?.currentPosition?.toLong() ?: position
            if (recoverNetworkStart && !initialSeekSettled) {
                if (position > (clipStartMs ?: 0L) + 250L) initialSeekSettled = true
                else if (android.os.SystemClock.elapsedRealtime() - seekStartedAt >= 15_000L) {
                    // One bounded retry of the same URI, never refresh/re-submit media or change source evidence.
                    initialSeekSettled = true
                    // Recreate the decoder to cancel an in-flight exact seek. Decode from BEFORE the
                    // source, muted and covered, so a later keyframe never skips the actual evidence.
                    preroll = true; recoverySeekCompleted = false
                    autoStart = true; prepared = false; playing = false
                    position = clipStartMs ?: 0L; recoveryVersion++
                    playerMessage = "正在恢复片段定位…"
                }
            }
            if (preroll && recoverySeekCompleted && position >= (clipStartMs ?: 0L)) {
                preroll = false; media?.setVolume(1f, 1f)
                playerMessage = "已恢复片段定位，原始片段未被跳过。"
            }
            if (latestFinish != null && clipEnd != null && position >= clipEnd) { finishClip(); break }
            if (repeatClip && clipEnd != null && clipStartMs != null && position >= clipEnd) seek(clipStartMs)
            delay(if (repeatClip || latestFinish != null) 60 else 250)
        }
    }
    val content: @Composable () -> Unit = {
        Column(Modifier.then(if (fullscreen) Modifier.fillMaxSize().padding(16.dp) else Modifier.fillMaxWidth()),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.fillMaxWidth().then(if (fullscreen) Modifier.weight(1f) else Modifier.aspectRatio(16f / 9f))
                .background(Color.Black)) {
            key(url, revision, fullscreen, recoveryVersion) {
                AndroidView(factory = { context -> VideoView(context).apply {
                    view = this
                    setOnPreparedListener { player ->
                        if (view !== this) return@setOnPreparedListener
                        media = player; prepared = true; failed = false
                        duration = player.duration.toLong().coerceAtLeast(0)
                        validBounds = latestFinish == null || latestClipStart?.let { it >= 0 && it < duration } == true
                        if (!validBounds) playerMessage = "实际视频时长与片段坐标不符，请返回并核对原视频。"
                        val shouldPlay = autoStart && foreground && duration > 0 && validBounds
                        autoStart = false
                        position = position.coerceIn(0, if (shouldPlay) duration - 1 else duration)
                        player.setOnSeekCompleteListener {
                            if (view === this && recoveryVersion > 0) recoverySeekCompleted = true
                        }
                        if (preroll) player.setVolume(0f, 0f)
                        if (clipStartMs == null) seekTo(position.toInt())
                        else player.seekTo(position, if (recoveryVersion > 0) MediaPlayer.SEEK_PREVIOUS_SYNC else MediaPlayer.SEEK_CLOSEST)
                        if (shouldPlay) { start(); playing = true }
                    }
                    setOnCompletionListener { player ->
                        if (view !== this || !playing) return@setOnCompletionListener
                        val loopStart = latestClipStart
                        if (repeatClip && foreground && loopStart != null && loopStart < duration) {
                            player.seekTo(loopStart, MediaPlayer.SEEK_CLOSEST)
                            start()
                            playing = true
                        } else if (latestFinish != null) finishClip()
                        else { playing = false; position = duration }
                    }
                    setOnErrorListener { _, _, _ -> if (view === this) { failed = true; preroll = false; playerMessage = null; prepared = false; playing = false }; true }
                    // Signed OSS media receives no backend Authorization header.
                    setVideoURI(Uri.parse(url))
                } }, modifier = Modifier.fillMaxSize().testTag("video_surface"),
                    onRelease = {
                        if (prepared && view === it) position = it.currentPosition.toLong()
                        it.stopPlayback()
                        if (view === it) { view = null; media = null }
                    })
            }
            if (preroll) Column(Modifier.matchParentSize().background(Color.Black).testTag("video_seek_preroll"),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(); Text("正在定位原始片段…", color = Color.White)
            }
            }
            if (failed) Text("视频暂时无法播放，请刷新地址重试。", color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("video_error"))
            else if (!prepared) LinearProgressIndicator(Modifier.fillMaxWidth())
            ChapterProgress(position, duration, chapters, prepared && !preroll, ::seek)
            if (prepared && clipStartMs != null && clipEnd != null && onClipFinished == null) {
                FilterChip(selected = repeatClip, enabled = !preroll, onClick = {
                    repeatClip = !repeatClip
                    if (repeatClip) seek(clipStartMs)
                }, label = { Text("循环片段 · ${timestamp(clipStartMs)} – ${timestamp(clipEnd)}") },
                    modifier = Modifier.testTag("repeat_clip"))
            }
            val current = timelineChapters(chapters, duration).lastOrNull { it.startMs <= position }
            current?.let {
                Text("${timestamp(it.startMs)}  ${it.text}", style = MaterialTheme.typography.labelLarge, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("video_current_chapter"))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(enabled = prepared && !preroll, onClick = { seek(position - 10_000) }, modifier = Modifier.testTag("video_rewind")) { Icon(Icons.Rounded.Replay10, "后退10秒") }
                FilledTonalIconButton(enabled = prepared && foreground && validBounds && !ended, onClick = {
                    if (playing) pause() else {
                        if (position >= duration) seek(0)
                        runCatching { media?.playbackParams = PlaybackParams().setSpeed(speed) }.onFailure { speed = 1f }
                        view?.start(); playing = true
                    }
                }, modifier = Modifier.testTag("video_toggle")) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "暂停" else "播放") }
                IconButton(enabled = prepared && !preroll, onClick = { seek(position + 10_000) }, modifier = Modifier.testTag("video_forward")) { Icon(Icons.Rounded.Forward10, "前进10秒") }
                Box {
                    TextButton(enabled = prepared, onClick = { speedMenu = true }, modifier = Modifier.testTag("video_speed")) { Text("${speed}×") }
                    DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                        listOf(.75f, 1f, 1.25f, 1.5f, 2f).forEach { option -> DropdownMenuItem(text = { Text("${option}×") }, onClick = {
                            speedMenu = false
                            runCatching {
                                media?.playbackParams = PlaybackParams().setSpeed(option)
                                if (!playing) view?.pause()
                            }.onSuccess { speed = option; playerMessage = null }.onFailure { playerMessage = "此视频暂不支持该倍速。" }
                        }, modifier = Modifier.testTag("video_speed_$option")) }
                    }
                }
                IconButton(onClick = { if (fullscreen) leaveFullscreen() else { pause(); fullscreen = true; prepared = false } }, modifier = Modifier.testTag("video_fullscreen")) {
                    Icon(if (fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, if (fullscreen) "退出全屏" else "全屏")
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${timestamp(position)} / ${timestamp(duration)}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("video_time"))
                if (onMark != null && !fullscreen && prepared && !preroll && position < duration) {
                    TextButton(onClick = {
                        pause()
                        repeatClip = false
                        onMark(position, duration)
                    }, modifier = Modifier.testTag("mark_position")) { Text("标记") }
                }
                TextButton(onClick = onRefresh) { Text("刷新播放地址") }
            }
            if (captions != null && prepared && !failed && !preroll) {
                CaptionPanel(position, fullscreen, captions) { time ->
                    repeatClip = false
                    position = time.coerceIn(0, duration)
                    media?.seekTo(position, MediaPlayer.SEEK_CLOSEST)
                }
            }
            playerMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        }
    }
    if (fullscreen) Dialog(onDismissRequest = ::leaveFullscreen, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize().testTag("video_fullscreen_panel"), color = MaterialTheme.colorScheme.surface) { content() }
    } else content()
}
