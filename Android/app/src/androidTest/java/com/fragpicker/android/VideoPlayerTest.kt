package com.fragpicker.android

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.theme.*
import com.fragpicker.android.feature.detail.SilentVideoNotice
import com.fragpicker.android.feature.detail.silentNotice
import com.fragpicker.android.feature.detail.VisualTimeline
import com.fragpicker.android.feature.detail.visualTimeline
import com.fragpicker.android.feature.detail.VideoPlayer
import com.fragpicker.android.feature.detail.VideoChapter
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Rule
import org.junit.Test
import java.io.File
import com.fragpicker.android.core.ui.SourceExcerpt
import com.fragpicker.android.core.ui.videoMatch
import com.fragpicker.android.core.ui.VideoDestination
import org.json.JSONObject
import org.junit.Assert.assertEquals

class VideoPlayerTest {
    @get:Rule val compose = createComposeRule()
    @Test fun manualNoteUsesVerifiedVideoEnd() {
        val content = JSONObject().put("status", "FAILED").put("errorCode", "TINGWU_NO_SPEECH")
        var end = -1L
        var duration by mutableLongStateOf(0L)
        compose.setContent {
            Column(Modifier.statusBarsPadding()) {
                SilentVideoNotice(requireNotNull(silentNotice(content.put("manualDurationMs", duration)))) { end = it }
            }
        }
        compose.onNodeWithTag("silent_note").assertDoesNotExist()
        compose.runOnIdle { duration = 2300L }
        compose.onNodeWithTag("silent_note").performClick()
        compose.runOnIdle { assertEquals(2300L, end); duration = 42000L }
        compose.onNodeWithTag("silent_note").performClick()
        compose.runOnIdle { assertEquals(15000L, end) }
    }

    @Test fun noSpeechDoesNotTreatOtherFailuresOrMissingCountsAsVisualEvidence() {
        val item = JSONObject().put("status", "FAILED").put("manualDurationMs", 5000)
        assertEquals(null, silentNotice(item))
        item.put("status", "VISUAL_PENDING")
        assertEquals(null, requireNotNull(silentNotice(item)).manualDuration)
        item.put("status", "READY").put("knowledge", JSONObject())
        assertEquals(null, silentNotice(item))
        item.put("sentenceCount", 0)
        assertEquals(null, requireNotNull(silentNotice(item)).manualDuration)
        assertEquals(null, silentNotice(item.put("sentenceCount", 1)))
    }

    @Test fun inferredCaptionIsSeparateFromOcrAndRejectsFailedPayloads() {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val timeline = remember {
                VisualTimeline(scope) { _, _ ->
                    val frames = org.json.JSONArray()
                    listOf("OK", "UNAVAILABLE").forEachIndexed { index, status ->
                        frames.put(JSONObject().put("atMs", index * 1000).put("ocrText", "原文$index")
                            .put("caption", JSONObject().put("sourceKind", "MODEL_INFERENCE")
                                .put("status", status).put("model", "fixture:v1").put("text", "推断$index")))
                    }
                    JSONObject().put("status", "PARTIAL").put("errorCode", "VISUAL_CAPTION_INCOMPLETE")
                        .put("frames", frames)
                }
            }
            LaunchedEffect(timeline) { timeline.load() }
            FragmentsPickerTheme(ThemeMode.DARK) {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.statusBarsPadding()) {
                    visualTimeline(timeline, true) {}
                }
            }
        }
        compose.onNodeWithText("部分画面缺少模型描述，已保留关键帧").assertExists()
        compose.onNodeWithText("原文0").assertExists()
        compose.onNodeWithText("画面描述 · 模型推断").assertExists()
        compose.onNodeWithTag("caption_text_0").assertTextEquals("推断0")
        compose.onNodeWithText("fixture:v1").assertDoesNotExist()
        compose.onNodeWithTag("caption_model_0").performScrollTo().performClick()
        compose.onNodeWithText("fixture:v1").assertExists()
        compose.onNodeWithText("画面描述模型暂不可用").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("推断1").assertDoesNotExist()
    }

    @Test fun studyNoteUsesOriginalLinesAndCanSeekBackToZero() {
        var played = -1L
        compose.setContent {
            val scope = rememberCoroutineScope()
            val timeline = remember {
                VisualTimeline(scope) { _, _ ->
                    JSONObject("""{"status":"READY","frames":[{"atMs":500,"ocrText":"求和\n  =SUM(A1:A3)",
                        "studyNote":{"cues":[
                            {"atMs":500,"startMs":0,"endMs":900,"sourceKind":"TRANSCRIPT","text":"选择范围","truncated":true},
                            {"atMs":500,"startMs":0,"endMs":500,"sourceKind":"KEY_POINT","text":"上一句"}],
                            "snippets":[{"line":2,"kind":"FORMULA","text":"  =SUM(A1:A3)"},
                                        {"line":1,"kind":"CODE","text":"错误原文"}]}}]}""")
                }
            }
            LaunchedEffect(timeline) { timeline.load() }
            FragmentsPickerTheme(ThemeMode.DARK) {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.statusBarsPadding()) {
                    visualTimeline(timeline, true) { played = it }
                }
            }
        }
        compose.onNodeWithTag("cue_TRANSCRIPT_500").assertTextEquals("选择范围")
        compose.onNodeWithText("上一句").assertDoesNotExist()
        compose.onNodeWithTag("snippet_500_2").assertTextEquals("  =SUM(A1:A3)")
        compose.onNodeWithTag("snippet_500_1").assertDoesNotExist()
        compose.onNodeWithTag("cue_jump_TRANSCRIPT_500").assertTextContains("节选", substring = true)
            .performScrollTo().performClick()
        compose.runOnIdle { assertEquals(0L, played) }
    }

    @Test fun visualEvidencePaginatesFromZeroAndSeeksWithoutAnImage() {
        var played = -1L
        val requests = mutableListOf<String>()
        compose.setContent {
            val scope = rememberCoroutineScope()
            val timeline = remember {
                VisualTimeline(scope) { _, path ->
                    requests.add(path)
                    val first = path.endsWith("=-1")
                    JSONObject().put("status", "READY")
                        .put("nextAfterMs", if (first) 0 else JSONObject.NULL)
                        .put("frames", org.json.JSONArray().put(JSONObject()
                            .put("atMs", if (first) 0 else 2000)
                            .put("ocrText", if (first) "知识检索" else "知识复习")))
                }
            }
            LaunchedEffect(timeline) { timeline.load() }
            FragmentsPickerTheme(ThemeMode.DARK) {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.statusBarsPadding()) {
                    visualTimeline(timeline, true) { played = it }
                }
            }
        }
        compose.onNodeWithText("知识检索").assertExists()
        compose.onNodeWithText("加载更多画面").performScrollTo().performClick()
        compose.onNodeWithText("知识复习").assertExists()
        compose.onNodeWithTag("frame_jump_2000").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(2000L, played)
            assertEquals(listOf("?limit=6&includeNotes=true&afterMs=-1", "?limit=6&includeNotes=true&afterMs=0"), requests)
        }
    }

    @Test fun visualTaskRecoversOfflineAndCancelsOnlyWhenRequested() {
        val calls = mutableListOf<String>()
        compose.setContent {
            val scope = rememberCoroutineScope()
            val timeline = remember {
                VisualTimeline(scope) { method, path ->
                    calls.add(method + path)
                    if (calls.size == 1) throw java.io.IOException()
                    JSONObject().put("status", if (calls.size < 4) "RUNNING" else "CANCELLED")
                        .put("canProcess", true).put("frames", org.json.JSONArray())
                }
            }
            LaunchedEffect(timeline) { timeline.load() }
            FragmentsPickerTheme(ThemeMode.LIGHT) {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.statusBarsPadding()) {
                    visualTimeline(timeline, false) {}
                }
            }
        }
        compose.onNodeWithText("无法连接服务器", substring = true).assertExists()
        compose.onNodeWithText("刷新画面").performClick()
        compose.onNodeWithText("取消分析").performClick()
        compose.onNodeWithText("重新分析").assertExists()
        compose.runOnIdle { assertEquals(listOf("POST/cancel"), calls.filter { it.startsWith("POST") }) }
    }

    @Test fun handlesLegacyAndIncompleteSources() {
        val item = JSONObject().put("fragmentId", 7L)
        assertEquals(VideoDestination(7), item.videoMatch())
        val match = JSONObject().put("text", "原文").put("startMs", 0).put("endMs", 2000)
        item.put("match", match)
        assertEquals(null, item.videoMatch().startMs)
        item.put("videoMediaPath", "/video")
        assertEquals(VideoDestination(7, 0, 2000, "原文"), item.videoMatch())
        match.put("endMs", 0)
        assertEquals(null, item.videoMatch().endMs)
        match.put("startMs", JSONObject.NULL)
        assertEquals(null, item.videoMatch().startMs)
    }

    @Test fun followsCaptionsAcrossSilenceAndReloadsAfterLongSeek() {
        val position = mutableLongStateOf(0L)
        val requests = mutableListOf<Long>()
        compose.setContent {
            FragmentsPickerTheme(ThemeMode.LIGHT) { Column(Modifier.statusBarsPadding()) {
                com.fragpicker.android.feature.detail.CaptionPanel(position.longValue, false, { at ->
                    requests.add(at)
                    val first = if (at >= 8000L) 8 else 0
                    val rows = org.json.JSONArray()
                    repeat(8) { i ->
                        val n = first + i
                        rows.put(JSONObject().put("ordinal", n).put("startMs", n * 1000)
                            .put("endMs", n * 1000 + 800).put("text", "字幕$n"))
                    }
                    JSONObject().put("items", rows).put("nextMs", if (first == 0) 8000 else JSONObject.NULL)
                }) { position.longValue = it }
            } }
        }
        compose.onNodeWithTag("cue_0").assertIsSelected()
        compose.onNodeWithTag("caption_next").performClick()
        compose.onNodeWithTag("cue_1").assertIsSelected()
        compose.onNodeWithTag("caption_previous").performClick()
        compose.onNodeWithTag("cue_0").assertIsSelected()
        compose.runOnIdle { position.longValue = 800L }
        compose.onNodeWithTag("cue_0").assertIsNotSelected()
        compose.runOnIdle { position.longValue = 6000L }
        compose.onNodeWithTag("cue_6").assertIsDisplayed().assertIsSelected()
        compose.runOnIdle { position.longValue = 12000L }
        compose.onNodeWithTag("cue_12").assertIsDisplayed().assertIsSelected()
        compose.runOnIdle { assertEquals(listOf(0L, 12000L), requests) }
    }

    @Test fun opensTimedSourceAndLoopsLocalVideo() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "match-test.mp4")
        instrumentation.context.assets.open("player-test.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        val source = JSONObject("""{"fragmentId":7,"videoMediaPath":"/video",
            "match":{"startMs":1000,"endMs":2500,"text":"切线与变化率"}}""").videoMatch()
        try {
            compose.setContent {
                var selected by remember { mutableStateOf<VideoDestination?>(null) }
                FragmentsPickerTheme(ThemeMode.LIGHT) {
                    selected?.let {
                        VideoPlayer(file.toURI().toString(), 0, 0, {}, clipStartMs = it.startMs, clipEndMs = it.endMs,
                            captions = { JSONObject("""{"items":[{"ordinal":0,"startMs":1000,"endMs":3000,"text":"切线"}]}""") })
                    } ?: SourceExcerpt(source) { selected = it }
                }
            }
            compose.onNodeWithText("切线与变化率").assertIsDisplayed()
            compose.onNodeWithTag("play_match_7").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("暂停").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("cue_0") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("repeat_clip").performClick().assertIsSelected()
            compose.waitUntil(6000) { compose.onAllNodesWithText("00:02 / 00:04").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(6000) { compose.onAllNodesWithText("00:01 / 00:04").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("video_toggle").performClick()
        } finally { file.delete() }
    }

    @Test fun decodesSelfGeneratedVideoPlaysPausesAndSeeks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File(instrumentation.targetContext.cacheDir, "player-test.mp4")
        instrumentation.context.assets.open("player-test.mp4").use { input -> file.outputStream().use { input.copyTo(it) } }
        try {
            compose.setContent {
                var seek by remember { mutableIntStateOf(0) }
                FragmentsPickerTheme(ThemeMode.DARK) { Column {
                    VideoPlayer(file.toURI().toString(), if (seek > 0) 2000 else 0, seek, {}, chapters = listOf(
                        VideoChapter(0, 0, 2000, "基础概念"), VideoChapter(1, 2000, 4000, "切线与变化率")))
                    Button(onClick = { seek++ }) { Text("跳到两秒") }
                } }
            }
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("video_toggle") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            // A transient one-second label can be missed entirely on a loaded emulator. Observe
            // the real decoder instead, then invoke the same production button action on the main
            // thread before this four-second fixture ends. No player state is fabricated or paused directly.
            val toggle=requireNotNull(compose.onNodeWithTag("video_toggle").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            fun video(view:android.view.View):android.widget.VideoView? {
                if(view is android.widget.VideoView)return view
                if(view is android.view.ViewGroup)for(i in 0 until view.childCount){video(view.getChildAt(i))?.let{return it}}
                return null
            }
            fun activeVideo()=androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).mapNotNull{video(it.window.decorView)}.firstOrNull()
            instrumentation.runOnMainSync{toggle()}
            var pausedAt=0
            compose.waitUntil(10_000){
                var observed=false
                instrumentation.runOnMainSync{activeVideo()?.let{native->
                    if(native.isPlaying && native.currentPosition>=700 && native.currentPosition<native.duration-200){
                        pausedAt=native.currentPosition;toggle();observed=true
                    }
                }}
                observed
            }
            android.os.SystemClock.sleep(200)
            instrumentation.runOnMainSync{org.junit.Assert.assertTrue(kotlin.math.abs(requireNotNull(activeVideo()).currentPosition-pausedAt)<350)}
            compose.onNodeWithContentDescription("播放").assertExists()
            compose.onNodeWithText("跳到两秒").performClick()
            compose.onNodeWithText("00:02 / 00:04").assertExists()
            compose.onNodeWithTag("video_current_chapter").assertTextContains("切线与变化率", substring = true)
            compose.onNodeWithTag("video_speed").performClick()
            compose.onNodeWithTag("video_speed_1.5").performClick()
            compose.onNodeWithTag("video_speed").assertTextContains("1.5×")
            compose.onNodeWithContentDescription("播放").assertExists()
            compose.onNodeWithTag("video_forward").performClick()
            compose.onNodeWithText("00:04 / 00:04").assertExists()
            compose.onNodeWithTag("video_rewind").performClick()
            compose.onNodeWithText("00:00 / 00:04").assertExists()
            compose.onNodeWithTag("video_seek").performSemanticsAction(SemanticsActions.SetProgress) { it(2000f) }
            compose.onNodeWithTag("video_fullscreen").performClick()
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("video_toggle") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("video_fullscreen_panel").assertIsDisplayed()
            compose.onNodeWithText("00:02 / 00:04").assertExists()
            compose.onNodeWithTag("video_fullscreen").performClick()
            compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag("video_toggle") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("video_fullscreen_panel").assertDoesNotExist()
            compose.onNodeWithTag("video_error").assertDoesNotExist()
            instrumentation.uiAutomation.takeScreenshot()?.let { screenshot ->
                File(instrumentation.targetContext.cacheDir, "player-verified.png").outputStream().use {
                    screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }; screenshot.recycle()
            }
        } finally { file.delete() }
    }
}


/** Real decoder/seek/end events, using self-generated video only; no cloud playback claim. */
class ClaimPlaybackTest {
    @get:Rule val ui=createComposeRule()
    @Test fun boundedPlaybackFinishesExactlyOnceAndDoesNotLoop(){
        val ins=InstrumentationRegistry.getInstrumentation();val file=File(ins.targetContext.cacheDir,"claim-bounded-test.mp4")
        ins.context.assets.open("player-test.mp4").use{input->file.outputStream().use{input.copyTo(it)}}
        var finished=0
        try{ui.setContent{VideoPlayer(file.toURI().toString(),1000,1,{},clipStartMs=1000,clipEndMs=1400,playOnSeek=true,onClipFinished={finished++})}
            ui.waitUntil(20_000){finished==1};android.os.SystemClock.sleep(600);ui.runOnIdle{org.junit.Assert.assertEquals(1,finished)};ui.onNodeWithTag("repeat_clip").assertDoesNotExist()
        }finally{file.delete()}
    }
    @Test fun outOfActualBoundsNeverAutoStartsOrAdvances(){
        val ins=InstrumentationRegistry.getInstrumentation();val file=File(ins.targetContext.cacheDir,"claim-bounds-test.mp4")
        ins.context.assets.open("player-test.mp4").use{input->file.outputStream().use{input.copyTo(it)}}
        var finished=0
        try{ui.setContent{VideoPlayer(file.toURI().toString(),9000,1,{},clipStartMs=9000,clipEndMs=9500,playOnSeek=true,onClipFinished={finished++})}
            ui.waitUntil(20_000){ui.onAllNodesWithText("实际视频时长与片段坐标不符，请返回并核对原视频。").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("video_toggle").assertIsNotEnabled();org.junit.Assert.assertEquals(0,finished)
        }finally{file.delete()}
    }
    @Test fun sequentialPairActuallyDecodesBothHttpClipsWithoutForwardingAuthorization(){
        val data=InstrumentationRegistry.getInstrumentation().context.assets.open("player-test.mp4").use{it.readBytes()}
        ClaimVideoServer(data).use{server->
            var metadata=0
            ui.setContent{com.fragpicker.android.feature.claims.ClaimPairPlayback(com.fragpicker.android.feature.claims.ClaimRelation.read(claimFixture()),{method,path,_->
                org.junit.Assert.assertEquals("GET",method)
                if(path.contains("/media?")){metadata++;JSONObject().put("url","http://127.0.0.1:${server.port}/${if(path.contains("/7/")) "a" else "b"}.mp4?fixture-signature=not-a-real-signature")}
                else claimFixture()
            },{})}
            ui.waitUntil(30_000){ui.onAllNodesWithTag("claims_sequence_done").fetchSemanticsNodes().isNotEmpty()}
            org.junit.Assert.assertEquals(2,metadata);org.junit.Assert.assertTrue(server.paths.any{it.startsWith("/a.mp4")});org.junit.Assert.assertTrue(server.paths.any{it.startsWith("/b.mp4")});org.junit.Assert.assertFalse(server.authorization.get())
        }
    }
}
private class ClaimVideoServer(private val bytes: ByteArray): java.io.Closeable {
    private val listener=java.net.ServerSocket(0,16,java.net.InetAddress.getByName("127.0.0.1"))
    private val pool=java.util.concurrent.Executors.newCachedThreadPool()
    val paths=java.util.concurrent.CopyOnWriteArrayList<String>()
    val authorization=java.util.concurrent.atomic.AtomicBoolean(false)
    val port get()=listener.localPort
    init{pool.execute{
        while(!listener.isClosed){
            val socket=try{listener.accept()}catch(_:java.io.IOException){break}
            pool.execute{socket.use{client->try{
                client.soTimeout=5000;val input=client.getInputStream().bufferedReader();val request=input.readLine()?:return@execute
                val method=request.substringBefore(' ');paths.add(request.substringAfter(' ').substringBefore(' '));var start=0;var end=bytes.lastIndex;var range=false
                while(true){val line=input.readLine()?:break;if(line.isEmpty())break
                    if(line.startsWith("Authorization:",true))authorization.set(true)
                    if(line.startsWith("Range: bytes=",true)){val pair=line.substringAfter('=').split('-');start=pair[0].toInt();end=pair.getOrNull(1)?.toIntOrNull()?.coerceAtMost(bytes.lastIndex)?:bytes.lastIndex;range=true}
                }
                val output=client.getOutputStream()
                if(start<0 || start>bytes.lastIndex || end<start){output.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray());return@execute}
                val length=end-start+1;val extra=if(range)"Content-Range: bytes $start-$end/${bytes.size}\r\n" else ""
                output.write(("HTTP/1.1 ${if(range) "206 Partial Content" else "200 OK"}\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\nContent-Length: $length\r\n"+extra+"Connection: close\r\n\r\n").toByteArray())
                if(method!="HEAD")output.write(bytes,start,length);output.flush()
            }catch(_:java.io.IOException){ /* Expected when the real player releases a clip mid-stream. */ }}}
        }
    }}
    override fun close(){listener.close();pool.shutdownNow()}
}
