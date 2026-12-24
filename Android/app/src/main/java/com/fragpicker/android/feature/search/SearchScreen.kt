package com.fragpicker.android.feature.search

import android.net.Uri
import androidx.activity.compose.BackHandler
import com.fragpicker.android.feature.intent.IntentKind
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import org.json.JSONObject
import java.time.LocalDate

private enum class SearchMode(val label: String, val key: String) {
    UNIFIED("综合", "unified"), VIDEOS("按视频", "videos"), SEGMENTS("按片段", "segments"),
    VISUAL("画面文字", "visual"), NOTES("我的笔记", "notes"), IMAGES("画面描述", "images")
}

private val categories = listOf("LEARNING", "TECHNOLOGY", "LIFESTYLE", "HEALTH", "FINANCE", "ART", "ENTERTAINMENT", "OTHER")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(onBack: () -> Unit, search: suspend (String, JSONObject) -> JSONObject,
                 result: @Composable (JSONObject) -> Unit) = SearchScreen(onBack, search, "", null, result)

@Composable
fun SearchScreen(
    onBack: () -> Unit,
    search: suspend (String, JSONObject) -> JSONObject,
    accountKey: String,
    readFilters: (suspend (String) -> JSONObject)?,
    result: @Composable (JSONObject) -> Unit
) {
    // Remove all account-owned selections, pending requests, results and dialogs together.
    key(accountKey) { SearchContent(onBack, search, readFilters, result) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SearchContent(
    onBack: () -> Unit,
    search: suspend (String, JSONObject) -> JSONObject,
    readFilters: (suspend (String) -> JSONObject)?,
    result: @Composable (JSONObject) -> Unit
) {
    BackHandler(onBack = onBack)
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var author by rememberSaveable { mutableStateOf("") }
    var keyword by rememberSaveable { mutableStateOf("") }
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var platform by rememberSaveable { mutableStateOf<String?>(null) }
    var platformLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var topicId by rememberSaveable { mutableStateOf<Long?>(null) }
    var topicName by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceDialog by rememberSaveable { mutableStateOf<String?>(null) }
    var intent by rememberSaveable { mutableStateOf<IntentKind?>(null) }
    var intentKeyword by rememberSaveable { mutableStateOf("") }
    var choosingIntent by rememberSaveable { mutableStateOf(false) }
    var nextBefore by remember { mutableStateOf<Long?>(null) }
    var cursor by remember { mutableStateOf<Long?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(SearchMode.VIDEOS) }
    var hybrid by rememberSaveable { mutableStateOf(true) }
    var rerank by rememberSaveable { mutableStateOf(false) }
    var unifiedRerank by rememberSaveable { mutableStateOf(false) }
    var rankingNotice by remember { mutableStateOf<String?>(null) }
    val unified = mode == SearchMode.UNIFIED
    val requestingRerank = (mode == SearchMode.SEGMENTS && hybrid && rerank) || (unified && unifiedRerank)
    var partial by remember { mutableStateOf<String?>(null) }
    val visual = mode == SearchMode.VISUAL
    val notes = mode == SearchMode.NOTES
    val images = mode == SearchMode.IMAGES
    var perVideo by rememberSaveable { mutableIntStateOf(0) }
    var submitted by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var hits by remember { mutableStateOf<List<JSONObject>?>(null) }
    val request = JSONObject().put("query", query.trim()).put("limit", 20)
        .put("author", author.trim().ifEmpty { null }).put("keyword", keyword.trim().ifEmpty { null })
        .put("fromDate", from.trim().ifEmpty { null }).put("toDate", to.trim().ifEmpty { null })
        .put("category", category).put("intentKind", intent?.name)
        .put("intentKeyword", intentKeyword.ifBlank { null }).put("platform", platform).put("topicId", topicId).toString()
    val otherFilters = listOf(author, keyword, from, to, category.orEmpty(), platform.orEmpty(), topicName.orEmpty()).count { it.isNotBlank() }
    val browsing = submitted?.let { JSONObject(it).getString("query").isBlank() } == true

    if (choosingIntent) IntentFilterDialog(intent, intentKeyword, { choosingIntent = false }) { kind, label ->
        intent = kind
        intentKeyword = label
        choosingIntent = false
    }
    sourceDialog?.let { kind ->
        SearchSourceDialog(kind, platform, topicId, readFilters, { sourceDialog = null }) { code, id, label ->
            if (kind == "platform") { platform = code; platformLabel = label }
            else { topicId = id; topicName = label }
            sourceDialog = null
        }
    }

    fun submit() {
        keyboard?.hide()
        val dates = listOf(from, to).map { it.trim() }
        val invalid = dates.any { it.isNotEmpty() && runCatching { LocalDate.parse(it).year in 1000..9999 }.getOrDefault(false).not() }
        error = when {
            query.isBlank() && intent != null && otherFilters > 0 -> "组合其他筛选条件时，请输入搜索内容。"
            query.isBlank() && intent != null -> null
            query.isBlank() -> "请输入想找的知识。"
            invalid -> "日期格式为 YYYY-MM-DD，请检查日期。"
            dates.all { it.isNotEmpty() } && dates.first() > dates.last() -> "开始日期应早于或等于结束日期。"
            else -> null
        }
        if (error != null) { submitted = null; hits = null; rankingNotice = null; return }
        cursor = null
        if (query.isBlank()) mode = SearchMode.VIDEOS
        perVideo = if (mode == SearchMode.VIDEOS) 0 else 3
        submitted = request
        expanded = false
        revision++
    }

    fun selectMode(choice: SearchMode, useHybrid: Boolean = hybrid, useRerank: Boolean = rerank,
                   useUnifiedRerank: Boolean = unifiedRerank) {
        focus.clearFocus()
        keyboard?.hide()
        if (submitted != request || (browsing && choice != SearchMode.VIDEOS)) submitted = null
        if (mode != choice || hybrid != useHybrid || rerank != useRerank || unifiedRerank != useUnifiedRerank || submitted == null || perVideo == 10) {
            hits = null
            error = null
            rankingNotice = null
        }
        hybrid = useHybrid
        rerank = useRerank && useHybrid
        unifiedRerank = useUnifiedRerank
        mode = choice
        perVideo = if (choice == SearchMode.VIDEOS) 0 else 3
    }

    // Reissue only the last submitted query on return, never persist account results in a Bundle.
    LaunchedEffect(submitted, revision, perVideo, mode, hybrid, rerank, unifiedRerank, cursor) {
        val body = submitted ?: run { loading = false; rankingNotice = null; return@LaunchedEffect }
        loading = true
        rankingNotice = null
        val before = if (browsing) cursor else null
        if (before == null) {
            hits = null
            nextBefore = null
        }
        error = null
        try {
            val params = JSONObject(body)
            val endpoint = when {
                browsing -> buildString {
                    append("/api/v1/collection-intents?limit=20&kind=")
                    append(IntentKind.valueOf(params.getString("intentKind")).name)
                    params.optionalString("intentKeyword")?.let {
                        append("&keyword=")
                        append(Uri.encode(it).replace(".", "%2E"))
                    }
                    if (before != null) append("&before=$before")
                }
                unified -> "/api/v1/search/unified?perVideo=$perVideo" + if (unifiedRerank) "&mode=LOCAL_RERANK" else ""
                images -> "/api/v1/search/images?perVideo=$perVideo"
                notes -> "/api/v1/search/notes?perVideo=$perVideo"
                visual -> "/api/v1/search/visual?perVideo=$perVideo"
                perVideo == 0 -> "/api/v1/fragments/search"
                requestingRerank -> "/api/v1/search/segments?perVideo=$perVideo&mode=HYBRID_RERANK"
                hybrid -> "/api/v1/search/segments?perVideo=$perVideo&mode=HYBRID"
                else -> "/api/v1/search/segments?perVideo=$perVideo"
            }
            val response = search(endpoint, params)
            ensureActive()
            val page = response.getJSONArray("items").objects()
            val next = response.optLong("nextBefore").takeIf { browsing && it > 0 }
            require(next == null || before == null || next < before)
            hits = if (before == null) page else (hits.orEmpty() + page).distinctBy { it.getLong("fragmentId") }
            nextBefore = next
            partial = missingChannels(response.optJSONObject("unavailable"))
            rankingNotice = if (requestingRerank) searchRankingMessage(response, unified) else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            ensureActive()
            error = when ((failure as? AuthApiFailure)?.code) {
                "IMAGE_SEARCH_DISABLED" -> "尚未开启画面语义搜索。可切换到「画面文字」查找屏幕上的字。"
                "IMAGE_SEARCH_UNAVAILABLE" -> "画面语义服务暂不可用，请稍后重试或切换到「画面文字」。"
                "SEARCH_INDEX_CHANGED" -> "知识库刚刚更新，请重新搜索。"
                "SEARCH_INDEX_INVALID" -> "索引需要重新生成，暂时无法检索这些片段。"
                "SEARCH_SCOPE_TOO_LARGE", "SEARCH_TIMEOUT" -> "搜索范围过大，请缩小收藏日期范围后重试。"
                else -> when {
                    requestingRerank && (failure as? AuthApiFailure)?.status == 404 ->
                        "当前服务不支持本地重排序，请切换到「${if (unified) "融合检索" else "混合检索"}」。"
                    requestingRerank && (failure as? AuthApiFailure)?.status == 400 ->
                        "重排序请求未被服务接受，请检查条件或切换到「${if (unified) "融合检索" else "混合检索"}」。"
                    else -> failureMessage(failure)
                }
            }
        } finally { if (isActive) loading = false }
    }
    Scaffold(containerColor = Color.Transparent, topBar = {
        TopAppBar(title = { Text("搜索知识库") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回首页") }
        }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent))
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("search_list"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = LocalNavigationInset.current + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                OutlinedTextField(query, { query = it.take(256) }, singleLine = true,
                    label = { Text("还记得哪些细节？") }, placeholder = { Text(when {
                        images -> "比如：蓝色柱状图、红色圆形"
                        notes -> "输入时间笔记中的文字"
                        visual -> "比如：SUM 或 数据透视表"
                        else -> "比如：讲变化率的数学视频"
                    }) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    modifier = Modifier.fillMaxWidth().testTag("search_query"))
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val n = otherFilters
                    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("search_filters")) {
                        Text(if (expanded) "收起筛选" else if (n == 0) "筛选" else "筛选 · $n")
                    }
                    TextButton(onClick = { keyboard?.hide(); choosingIntent = true },
                        modifier = Modifier.testTag("search_intent")) {
                        Text(intent?.label ?: "收藏意图")
                    }
                    Button(onClick = ::submit, enabled = !loading || request != submitted,
                        modifier = Modifier.testTag("search_submit")) { Text("搜索") }
                }
            }
            // Validation must remain visible near the submit action even with a long open form.
            error?.let { message -> item { Text(message, Modifier.testTag("search_error"), color = MaterialTheme.colorScheme.error) } }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchMode.entries.forEach { choice ->
                        FilterChip(selected = mode == choice, onClick = { selectMode(choice) },
                            label = { Text(choice.label) }, modifier = Modifier.testTag("search_${choice.key}"))
                    }
                }
            }
            if (intent != null) item {
                Text(if (intentKeyword.isNotEmpty()) "意图包含：$intentKeyword" else "仅按收藏意图浏览时可留空；组合筛选需输入搜索内容。",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (platform != null || topicId != null) item {
                Text(listOfNotNull(platformLabel?.let { "平台：$it" }, topicName?.let { "专题：$it" }).joinToString(" · "),
                    modifier = Modifier.testTag("search_source_summary"), style = MaterialTheme.typography.bodySmall)
            }
            if (mode == SearchMode.SEGMENTS) item {
                Column {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = hybrid && !rerank, onClick = { selectMode(mode, true, false) },
                            label = { Text("混合检索") }, modifier = Modifier.testTag("rank_hybrid"))
                        FilterChip(selected = !hybrid, onClick = { selectMode(mode, false) },
                            label = { Text("原版检索") }, modifier = Modifier.testTag("rank_baseline"))
                        FilterChip(selected = requestingRerank, onClick = { selectMode(mode, true, true) },
                            label = { Text("本地重排序") }, modifier = Modifier.testTag("rank_rerank"))
                    }
                    Text(if (requestingRerank) "在混合候选中使用本地模型重新排序，需服务端开启。分数不代表知识结论真实度。"
                         else if (hybrid) "结合原文词语和语义找片段，首次建立索引可能稍慢。"
                         else "逐条比较语义相似度，优先显示含有原词的片段。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (unified) item {
                Column {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !unifiedRerank, onClick = { selectMode(mode, useUnifiedRerank = false) },
                            label = { Text("融合检索") }, modifier = Modifier.testTag("rank_unified_rrf"))
                        FilterChip(selected = unifiedRerank, onClick = { selectMode(mode, useUnifiedRerank = true) },
                            label = { Text("本地重排序") }, modifier = Modifier.testTag("rank_unified_rerank"))
                    }
                    Text(if (unifiedRerank) "融合后仅对有原文、笔记或有效画面文字的候选评分；纯图片与未评分槽位保留。需服务端开启。"
                         else "融合原文、画面文字、笔记和相似画面的检索结果，不调用重排序模型。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (expanded) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { keyboard?.hide(); sourceDialog = "platform" }, modifier = Modifier.testTag("search_platform")) {
                        Text("平台 · ${platformLabel ?: "不限"}", maxLines = 2)
                    }
                    OutlinedButton(onClick = { keyboard?.hide(); sourceDialog = "topic" }, modifier = Modifier.testTag("search_topic")) {
                        Text("专题 · ${topicName ?: "不限"}", maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
            }
            if (expanded) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(keyword, { keyword = it.take(64) }, singleLine = true, label = { Text(if (images) "画面中还须出现的文字（可选）" else "必须包含的关键词") },
                        modifier = Modifier.fillMaxWidth().testTag("search_keyword"))
                    OutlinedTextField(author, { author = it.take(100) }, singleLine = true, label = { Text("作者") },
                        modifier = Modifier.fillMaxWidth().testTag("search_author"))
                    OutlinedTextField(from, { from = it.take(10) }, singleLine = true, label = { Text("收藏开始日期 YYYY-MM-DD") },
                        modifier = Modifier.fillMaxWidth().testTag("search_from"))
                    OutlinedTextField(to, { to = it.take(10) }, singleLine = true, label = { Text("收藏结束日期 YYYY-MM-DD") },
                        modifier = Modifier.fillMaxWidth().testTag("search_to"))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        categories.forEach { code ->
                            FilterChip(selected = category == code, onClick = { category = if (category == code) null else code },
                                label = { Text(categoryLabel(code)) })
                        }
                    }
                    TextButton(onClick = { author = ""; keyword = ""; from = ""; to = ""; category = null; intent = null; intentKeyword = ""; platform = null; platformLabel = null; topicId = null; topicName = null },
                        modifier = Modifier.testTag("search_clear_filters")) { Text("清空筛选") }
                    Button(onClick = ::submit, modifier = Modifier.fillMaxWidth().testTag("search_apply_filters")) { Text("应用筛选并搜索") }
                }
            }
            if (unified && submitted == null) item {
                Text("同时查找视频原文、画面文字、笔记和相似画面。同一时间点可切换来源。")
            }
            if (visual) item { Text("直接查找画面中出现的文字或代码，无需视频解说。结果按收藏日期排列。") }
            if (notes) item { Text("查找自己写的时间笔记。日期筛选按视频收藏日计算。") }
            if (images && error == null) item {
                Text("用中文描述画面。只检索已编码的关键帧，相似结果请回看原片核对。")
            }
            if (mode == SearchMode.VIDEOS && submitted == null && error == null) item { Text("用自己的话描述视频，或添加原文关键词。不需要开启 AI 对话。") }
            if (submitted != null && request != submitted) item { Text("条件已变更，重新搜索后更新结果。") }
            hits?.let { rows ->
                rankingNotice?.takeIf { requestingRerank }?.let { notice ->
                    item {
                        Text(notice, Modifier.testTag("search_ranking_status"),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (unified && partial != null) item {
                    Text("仅显示部分来源 · $partial", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val counts = rows.groupingBy { it.getLong("fragmentId") }.eachCount()
                item {
                    Text(when {
                        browsing && rows.isEmpty() -> "没有符合该收藏意图的视频。"
                        browsing -> "按收藏意图找到 ${rows.size} 条视频" + if (nextBefore != null) "（还有更多）" else ""
                        unified && rows.isEmpty() && partial != null -> "可用来源中暂无匹配结果。"
                        unified && rows.isEmpty() -> "没有找到匹配的时间点，试试缩短描述或放宽筛选。"
                        unified -> "${counts.size} 条视频 · ${rows.size} 个时间点"
                        images && rows.isEmpty() -> "没有找到相似画面。可简化描述，或确认视频已完成画面编码。"
                        images -> "${counts.size} 条视频 · ${rows.size} 个相似画面"
                        notes && rows.isEmpty() -> "没有找到匹配的时间笔记，试试更短的词或放宽筛选。"
                        notes -> "${counts.size} 条视频 · ${rows.size} 条笔记"
                        visual && rows.isEmpty() -> "未找到画面文字，试试更短的词，或在视频详情的图文页检查识别状态。"
                        visual -> "${counts.size} 条视频 · ${rows.size} 个画面"
                        rows.isEmpty() && perVideo > 0 -> "未找到带时间的片段，切换到按视频搜索可查看摘要和笔记。"
                        rows.isEmpty() -> "未找到相关视频，试试缩短描述或放宽筛选。"
                        perVideo == 0 -> "最相关的 ${rows.size} 条视频 · 最多 20 条"
                        else -> "${counts.size} 条视频 · ${rows.size} 个片段"
                    })
                    if (perVideo == 3 && counts.values.any { it == 3 }) {
                        TextButton(onClick = { focus.clearFocus(); keyboard?.hide(); perVideo = 10 }, modifier = Modifier.testTag("search_more")) {
                            Text(when {
                                notes -> "展开更多笔记 · 每条视频最多 10 条"
                                visual || images -> "展开更多画面 · 每条视频最多 10 帧"
                                else -> "展开更多片段 · 每条视频最多 10 段"
                            })
                        }
                    }
                }
                items(rows, key = {
                    val ordinal = it.optJSONObject("match")?.optInt("chunkOrdinal", -1) ?: -1
                    if (unified) "unified:${it.getLong("fragmentId")}:${it.getJSONObject("match").getLong("startMs")}"
                    else if (it.has("segmentId")) "note:${it.getLong("segmentId")}" else "${it.getLong("fragmentId")}:$ordinal"
                }) { row ->
                    if (unified) EvidenceResult(row, result) else result(row)
                }
                if (browsing && nextBefore != null && submitted == request && !loading) item {
                    TextButton(modifier = Modifier.testTag("intent_more"), onClick = {
                        cursor = nextBefore
                        revision++
                    }) { Text(if (error == null) "加载更多视频" else "重试加载") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IntentFilterDialog(
    initial: IntentKind?, keyword: String, dismiss: () -> Unit, apply: (IntentKind?, String) -> Unit
) {
    var kind by rememberSaveable { mutableStateOf(initial) }
    var text by rememberSaveable { mutableStateOf(keyword) }
    val label = if (kind == IntentKind.CUSTOM) text.trim() else ""
    val length = label.codePointCount(0, label.length)
    val valid = length <= 80 && label.none { it.isISOControl() } &&
        (label.isEmpty() || label.any { !it.isWhitespace() && it.category != CharCategory.FORMAT })
    AlertDialog(onDismissRequest = dismiss, title = { Text("按收藏意图筛选") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = kind == null, onClick = { kind = null },
                            label = { Text("不限") }, modifier = Modifier.testTag("filter_all"))
                        IntentKind.entries.forEach { option ->
                            FilterChip(selected = kind == option, onClick = { kind = option },
                                label = { Text(option.label) }, modifier = Modifier.testTag("filter_${option.name}"))
                        }
                    }
                }
                if (kind == IntentKind.CUSTOM) item {
                    OutlinedTextField(text, { text = it }, singleLine = true, isError = !valid,
                        label = { Text("标签包含（可选）") }, supportingText = { Text("$length / 80") },
                        modifier = Modifier.fillMaxWidth().testTag("filter_label"))
                }
                item { Text("不输入搜索内容时，按意图浏览视频。", style = MaterialTheme.typography.bodySmall) }
            }
        }, dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
        confirmButton = {
            Button(onClick = { apply(kind, label) }, enabled = valid,
                modifier = Modifier.testTag("filter_apply")) { Text("确定") }
        })
}

private fun missingChannels(status: JSONObject?): String? {
    if (status == null || status.length() == 0) return null
    return status.keys().asSequence().sorted().joinToString("；") { key ->
        when (status.optString(key)) {
            "IMAGE_SEARCH_DISABLED" -> "相似画面检索未开启"
            "SEARCH_SCOPE_TOO_LARGE", "SEARCH_TIMEOUT" -> "部分检索范围过大，请缩小日期范围"
            "SEARCH_INDEX_CHANGED" -> "知识库刚刚更新，请重新搜索"
            else -> when (key) {
                "HYBRID" -> "混合检索暂不可用"
                "IMAGES" -> "相似画面检索暂不可用"
                else -> "部分来源暂不可用"
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EvidenceResult(row: JSONObject, result: @Composable (JSONObject) -> Unit) {
    val sources = remember(row) { row.optJSONArray("evidence")?.objects().orEmpty() }
    if (sources.isEmpty()) {
        result(row)
        return
    }
    val labels = sources.map {
        when (it.getJSONObject("match").optString("sourceKind")) {
            "USER_NOTE" -> "我的笔记"
            "IMAGE_SIMILARITY" -> "相似画面"
            "OCR" -> "画面文字"
            "TRANSCRIPT" -> "语音原文"
            "KEY_POINT" -> "知识要点"
            else -> "片段"
        }
    }
    var selected by remember(row) { mutableIntStateOf(0) }
    val tag = "unified_${row.getLong("fragmentId")}_${row.getJSONObject("match").getLong("startMs")}"
    Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (sources.size == 1) {
            Text(labels.first(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.forEachIndexed { index, label ->
                    val suffix = if (labels.count { it == label } > 1) " " + labels.take(index + 1).count { it == label } else ""
                    FilterChip(selected == index, onClick = { selected = index }, label = { Text(label + suffix) })
                }
            }
        }
        val source = sources[selected]
        val item = remember(row, selected) {
            // Only replace the displayed match, never mutate the cached primary playback interval.
            JSONObject(row, arrayOf("fragmentId", "title", "author", "businessDate", "videoMediaPath", "coverMediaPath"))
                .put("match", source.getJSONObject("match"))
                .put("segmentId", source.opt("segmentId"))
        }
        key(selected) { result(item) }
    }
}
