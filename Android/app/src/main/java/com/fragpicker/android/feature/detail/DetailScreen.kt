package com.fragpicker.android.feature.detail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.*
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.SignedCover
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.intent.IntentEditor
import com.fragpicker.android.feature.intent.IntentPanel
import org.json.JSONObject
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailRoute(api: JsonApi, target: VideoDestination, onBack: () -> Unit, onDeleted: () -> Unit = onBack) {
    val id = target.fragmentId
    var discovery by rememberSaveable(api.userId, id) { mutableStateOf(false) }
    var upgrading by rememberSaveable(api.userId, id) { mutableStateOf(false) }
    var comparingClaims by rememberSaveable(api.userId, id) { mutableStateOf(false) }
    var comparisonJobs by rememberSaveable(api.userId, id) { mutableStateOf(false) }
    var topics by rememberSaveable(api.userId,id) { mutableStateOf(false) }
    val openVideo = com.fragpicker.android.core.ui.LocalOpenVideo.current
    var match by rememberSaveable(id) { mutableStateOf(target) }
    val store = remember(id, api.userId) { ViewModelStore() }
    val owner = remember(store) { object : ViewModelStoreOwner { override val viewModelStore = store } }
    DisposableEffect(store) { onDispose { store.clear() } }
    val model: DetailViewModel = viewModel(viewModelStoreOwner = owner, factory = viewModelFactory { initializer { DetailViewModel(api, id) } })
    val state by model.state.collectAsStateWithLifecycle()
    val intent = remember(api, id) {
        IntentEditor(id) { method, body -> api.request(method, "/api/v1/collection-intents/$id", body) }
    }
    LaunchedEffect(intent) { intent.load() }
    var seekMs by rememberSaveable(id) { mutableLongStateOf(target.startMs ?: 0L) }
    var seekVersion by rememberSaveable(id) { mutableIntStateOf(0) }
    var marking by rememberSaveable(id) { mutableStateOf(false) }
    var replay by rememberSaveable(id) { mutableIntStateOf(-1) }
    var clipStart by rememberSaveable(id) { mutableStateOf(target.startMs) }
    var clipEnd by rememberSaveable(id) { mutableStateOf(target.endMs) }
    val list = key(id) { androidx.compose.foundation.lazy.rememberLazyListState() }
    val scope = rememberCoroutineScope()
    var section by rememberSaveable(id) { mutableIntStateOf(0) }
    val timeline = if (section == 4) {
        val visualScope = rememberCoroutineScope()
        val panel = remember(api, id) {
            VisualTimeline(visualScope) { method, suffix -> api.request(method, "/api/v1/visual/$id$suffix") }
        }
        LaunchedEffect(panel) { panel.load() }
        panel
    } else null
    if (marking) SegmentEditor(api, id, clipStart ?: 0, clipEnd ?: 0, null,
        { marking = false }, { marking = false; section = 3; scope.launch { list.scrollToItem(0) } })
    val hasMedia = state.content?.optionalString("videoMediaPath") != null
    LaunchedEffect(target, hasMedia) {
        if (target.startMs != null && hasMedia && state.videoUrl == null) model.play()
    }
    val uriHandler = LocalUriHandler.current
    fun jump(time: Long) { seekMs = time; seekVersion++; if (state.videoUrl == null) model.play() }
    if(topics) {
        com.fragpicker.android.feature.topic.TopicRoute(api,id,{topics=false},{next->
            topics=false
            if(next.fragmentId!=id)openVideo(next) else {
                match=next;clipStart=next.startMs;clipEnd=next.endMs
                if(next.startMs!=null){jump(next.startMs);replay=seekVersion}
                scope.launch{list.scrollToItem(0)}
            }
        })
        return
    }
    if(comparisonJobs) {
        com.fragpicker.android.feature.claims.ComparisonJobsRoute(api,id,{ comparisonJobs=false },{ next ->
            comparisonJobs=false;comparingClaims=false
            if(next.fragmentId!=id) openVideo(next) else { match=next;clipStart=next.startMs;clipEnd=next.endMs;if(next.startMs!=null) { jump(next.startMs);replay=seekVersion };scope.launch { list.scrollToItem(0) } }
        })
        return
    }
    if (comparingClaims) {
        com.fragpicker.android.feature.claims.ClaimComparisonScreen(api.userId,id,
            { method,path,body -> api.request(method,path,body) },{ comparingClaims=false },{ next ->
                comparingClaims=false
                if(next.fragmentId!=id) openVideo(next) else {
                    match=next; clipStart=next.startMs; clipEnd=next.endMs
                    if(next.startMs!=null) { jump(next.startMs); replay=seekVersion }
                    scope.launch { list.scrollToItem(0) }
                }
            },create={ comparisonJobs=true })
        return
    }
    if (upgrading) {
        com.fragpicker.android.feature.backfill.BackfillCenter(api.userId,
            { method, path, body, key -> api.request(method, path, body, key) },
            { upgrading = false; model.refresh() },
            { next -> upgrading = false; if (next != id) openVideo(VideoDestination(next)) else model.refresh() },
            id, state.content?.optionalString("displayTitle") ?: state.content?.optionalString("title"))
        return
    }
    if (discovery) com.fragpicker.android.feature.similarity.DiscoveryPanel(
        id, { method, path -> api.request(method, path) }, { discovery = false },
        { reference -> discovery = false; openVideo(VideoDestination(reference)) },
        play = { next ->
            discovery = false
            if (next.fragmentId != id) openVideo(next) else {
                match = next
                clipStart = next.startMs
                clipEnd = next.endMs
                jump(next.startMs ?: 0L)
                replay = seekVersion
                scope.launch { list.scrollToItem(0) }
            }
        }
    )
    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent, topBar = { TopAppBar(title = { Text("内容详情") }, navigationIcon = {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
    }, actions = {
        com.fragpicker.android.feature.deletion.DeletionAction(api, id, onDeleted)
        IconButton(onClick = model::refresh, enabled = !state.loading) { Icon(Icons.Rounded.Refresh, "刷新内容") }
    }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("detail_page"), state = list, contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            state.content?.let { content ->
                val silent = silentNotice(content)
                val duration = content.optionalObject("knowledge")?.optLong("durationMs")
                    ?: silent?.manualDuration ?: 0L
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(content.optionalString("displayTitle") ?: content.optionalString("title") ?: "等待解析的视频",
                            style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${content.optionalString("author") ?: content.optString("sourceHost")} · ${content.optString("businessDate")}",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IntentPanel(intent)
                            com.fragpicker.android.feature.export.ExportButton(api,com.fragpicker.android.feature.export.ExportSelection("VIDEO",listOf(id)),"导出视频知识","detail_export")
                            TextButton(onClick={topics=true},modifier=Modifier.testTag("detail_topics")){Text("加入专题")}
                            if (content.optString("status") == "READY") TextButton(onClick = { upgrading = true },
                                modifier = Modifier.testTag("detail_upgrade")) { Text("升级知识索引") }
                            TextButton(onClick = { discovery = true }, modifier = Modifier.testTag("discovery_entry")) {
                                Text("相似视频")
                            }
                            TextButton(onClick = { comparingClaims=true },modifier = Modifier.testTag("claims_entry")) { Text("关联观点") }
                        }
                        FilledTonalButton(onClick = { runCatching { uriHandler.openUri(content.getString("sourceUrl")) } },
                            modifier = Modifier.fillMaxWidth().testTag("detail_source")) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null); Spacer(Modifier.width(8.dp)); Text("打开原始视频")
                        }
                    }
                }
                if (silent != null) item {
                    SilentVideoNotice(silent) { end ->
                        clipStart = 0L
                        clipEnd = end
                        marking = true
                    }
                }
                if (content.optString("status") == "FAILED") item {
                    com.fragpicker.android.feature.retry.RetryPanel(api, id, model::refresh, content.optString("status"))
                }
                item {
                    state.videoUrl?.let { VideoPlayer(it, seekMs, seekVersion, model::play, state.videoRevision, state.chapters, duration,
                        clipStartMs = clipStart, clipEndMs = clipEnd, playOnSeek = replay == seekVersion,
                        captions = { at -> api.request("GET", "/api/v1/fragments/$id/transcript/window?atMs=$at") },
                        onMark = { position, length ->
                            seekMs = position
                            clipStart = position
                            clipEnd = minOf(position + 15000, length)
                            section = 0
                            marking = true
                        }) }
                        ?: Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SignedCover(api, id, content.optionalString("coverMediaPath") != null, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                            Button(onClick = model::play, enabled = !state.mediaLoading && content.optionalString("videoMediaPath") != null,
                                modifier = Modifier.fillMaxWidth().testTag("detail_play")) { Text(if (state.mediaLoading) "获取播放地址…" else "播放视频") }
                            if (duration > 0 && state.chapters.isNotEmpty()) {
                                ChapterProgress(seekMs, duration, state.chapters, content.optionalString("videoMediaPath") != null, ::jump)
                                Text("点击分段进度条跳转，章节内可查看时间概括。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                }
                match.highlightText?.let { text ->
                    item {
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                Text("命中片段 · " + timestamp(match.startMs ?: 0), style = MaterialTheme.typography.labelLarge)
                                SelectionContainer { Text(text) }
                            }
                        }
                    }
                }
                item {
                    PrimaryTabRow(selectedTabIndex = section) {
                        listOf("概览", "章节", "原文", "笔记", "图文").forEachIndexed { index, label -> Tab(selected = section == index,
                            onClick = { section = index }, text = { Text(label) }, modifier = Modifier.testTag("detail_tab_$index")) }
                    }
                }
                when (section) {
                    0 -> {
                        content.optionalObject("knowledge")?.let { knowledge -> item { KnowledgeOverview(content, knowledge) } }
                            ?: item { Text(if (silent == null) "整理完成后显示内容概览。" else "暂无自动摘要。", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        item { SourceDetails(content) }
                    }
                    1 -> {
                        item {
                            Text("时间概括", style = MaterialTheme.typography.titleLarge)
                            Text("选择一段，从对应时间开始观看。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        items(state.chapters, key = { "chapter_${it.ordinal}" }) { chapter ->
                            OutlinedCard(onClick = { jump(chapter.startMs) }, modifier = Modifier.fillMaxWidth().testTag("chapter_${chapter.ordinal}")) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("${timestamp(chapter.startMs)} — ${timestamp(chapter.endMs)}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                                    Text(chapter.text, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        item {
                            if (state.chaptersLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else if (state.chapterCursor != null) TextButton(onClick = { model.loadChapters() }) { Text("加载其余章节") }
                            else if (state.chapters.isEmpty()) Text("暂无时间要点，可切换原文阅读。")
                            state.chapterError?.let { Text(it, color = MaterialTheme.colorScheme.error); TextButton(onClick = { model.loadChapters(first = true) }) { Text("重试章节") } }
                        }
                    }
                    4 -> if (timeline != null) visualTimeline(timeline, hasMedia) { at ->
                        clipStart = at
                        clipEnd = null
                        jump(at)
                        replay = seekVersion
                        scope.launch { list.scrollToItem(0) }
                    }
                    3 -> item {
                        val start = clipStart ?: seekMs
                        val end = clipEnd ?: minOf(start + 15000, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
                        SegmentNotes(api, id, start, end) { a, b ->
                            clipStart = a
                            clipEnd = b
                            jump(a)
                            replay = seekVersion
                            scope.launch { list.scrollToItem(0) }
                        }
                    }
                    2 -> {
                        item {
                            Text("视频原文", style = MaterialTheme.typography.titleLarge)
                            if (silent != null) Text("没有语音原文。请查看图文或个人笔记。")
                            else if (!state.available && !state.paging) Text("转写完成后将在这里显示原文。")
                        }
                        items(state.segments, key = { "sentence:${it.getInt("ordinal")}:${it.getInt("offset")}" }) { segment ->
                            OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { jump(segment.getLong("startMs")) }, modifier = Modifier.testTag("transcript_seek"), contentPadding = PaddingValues(0.dp)) {
                                    Text("${timestamp(segment.getLong("startMs"))} — ${timestamp(segment.getLong("endMs"))}${if (segment.optBoolean("continuation")) " · 续" else ""}")
                                }
                                SelectionContainer { Text(segment.getString("text"), style = MaterialTheme.typography.bodyMedium) }
                            } }
                        }
                        item {
                            if (state.paging) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else if (state.cursor != null) OutlinedButton(onClick = { model.page() }) { Text("继续阅读原文") }
                            else if (state.available && state.segments.isEmpty()) Text("暂无原文。")
                        }
                    }
                }
            }
            state.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("detail_error")); TextButton(onClick = model::refresh) { Text("重新加载") } } }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KnowledgeOverview(content: JSONObject, knowledge: JSONObject) {
    var expanded by rememberSaveable(content.optLong("id")) { mutableStateOf(false) }
    var pointsExpanded by rememberSaveable(content.optLong("id")) { mutableStateOf(false) }
    var summaryOverflow by remember { mutableStateOf(false) }
    var pointsOverflow by remember { mutableStateOf(false) }
    val summary = knowledge.optionalString("summary") ?: knowledge.optionalString("originalSummaryPreview") ?: "暂无摘要"
    val points = knowledge.optJSONArray("points")?.strings().orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        content.optionalString("introduction")?.let {
            Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        ElevatedCard(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("核心摘要", style = MaterialTheme.typography.titleMedium)
                SelectionContainer { Text(summary, style = MaterialTheme.typography.bodyLarge, maxLines = if (expanded) Int.MAX_VALUE else 5,
                    overflow = TextOverflow.Ellipsis, onTextLayout = { if (!expanded) summaryOverflow = it.hasVisualOverflow }) }
                if (summaryOverflow || expanded) TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("detail_summary_expand")) { Text(if (expanded) "收起摘要" else "阅读完整摘要") }
            }
        }
        if (points.isNotEmpty()) {
            Text("记住这几件事", style = MaterialTheme.typography.titleMedium)
            (if (pointsExpanded) points else points.take(2)).forEachIndexed { index, point ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("%02d".format(index + 1), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(point, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = if (pointsExpanded) Int.MAX_VALUE else 3,
                        overflow = TextOverflow.Ellipsis, onTextLayout = { if (!pointsExpanded && it.hasVisualOverflow) pointsOverflow = true })
                }
            }
            if (points.size > 2 || pointsOverflow || pointsExpanded) TextButton(onClick = { pointsExpanded = !pointsExpanded }) { Text(if (pointsExpanded) "收起要点" else "查看完整${points.size}条要点") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            knowledge.optJSONArray("categories")?.strings()?.forEach { Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
                Text(categoryLabel(it), Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
            } }
        }
    }
}

@Composable
private fun SourceDetails(content: JSONObject) {
    var expanded by rememberSaveable(content.optLong("id")) { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("detail_metadata_toggle")) { Text(if (expanded) "收起保存信息" else "原始标题、备注与关键词") }
            if (expanded) {
                Text("原始标题", style = MaterialTheme.typography.labelLarge)
                SelectionContainer { Text(content.optionalString("title") ?: "无标题", style = MaterialTheme.typography.bodyMedium) }
                content.optionalString("note")?.let { Text("保存时的想法", style = MaterialTheme.typography.labelLarge); SelectionContainer { Text(it) } }
                content.optionalObject("knowledge")?.optJSONArray("keywords")?.strings()?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

internal data class SilentNotice(val message: String, val manualDuration: Long? = null)

internal fun silentNotice(content: JSONObject): SilentNotice? = when (content.optString("status")) {
    "VISUAL_PENDING" -> SilentNotice("未检测到语音，正在整理画面文字。稍后请刷新查看。")
    "FAILED" -> if (content.optString("errorCode") == "TINGWU_NO_SPEECH") {
        val duration = content.optionalLong("manualDurationMs")?.takeIf { it > 0 }
        SilentNotice("未检测到语音，暂未生成知识摘要。可在图文页检查画面识别结果。", duration)
    } else null
    "READY" -> {
        if (content.optLong("sentenceCount", -1L) == 0L && content.optionalObject("knowledge") != null)
            SilentNotice("本视频没有语音原文，请在图文页对照关键帧核对画面文字。")
        else null
    }
    else -> null
}

@Composable
internal fun SilentVideoNotice(notice: SilentNotice, mark: (Long) -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(notice.message, style = MaterialTheme.typography.bodyMedium)
            notice.manualDuration?.let { duration ->
                FilledTonalButton(onClick = { mark(minOf(15000L, duration)) },
                    modifier = Modifier.testTag("silent_note")) { Text("补充时间笔记") }
            }
        }
    }
}
