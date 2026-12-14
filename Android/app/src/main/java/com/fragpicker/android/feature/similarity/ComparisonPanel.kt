package com.fragpicker.android.feature.similarity

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.*
import org.json.JSONObject

private class Evidence(val target: VideoDestination, val source: String) {
    val label: String get() {
        val start = timestamp(checkNotNull(target.startMs))
        return target.endMs?.let { "$start – ${timestamp(it)}" } ?: start
    }
}

private data class Difference(val label: String, val quote: String)

private class Pairing(val current: Evidence, val reference: Evidence, val status: String,
                      val differences: List<Difference> = emptyList())

private fun differences(row: JSONObject, current: Evidence): List<Difference> {
    val text = current.target.highlightText ?: return emptyList()
    val hints = row.optJSONArray("differences") ?: return emptyList()
    return (0 until minOf(hints.length(), 3)).mapNotNull { index ->
        val hint = hints.optJSONObject(index) ?: return@mapNotNull null
        val quote = hint.opt("quote") as? String ?: return@mapNotNull null
        if (quote.isBlank() || !text.contains(quote)) return@mapNotNull null
        val label = when (hint.optString("kind")) {
            "EXAMPLE" -> "示例"
            "CONDITION" -> "适用条件"
            "VALUE" -> "数值"
            "POLARITY" -> "否定措辞"
            "DETAIL" -> "其他表述"
            else -> return@mapNotNull null
        }
        Difference(label, quote)
    }.distinct()
}

@Composable
private fun PassageText(text: String, hints: List<Difference>) {
    val colors = MaterialTheme.colorScheme
    val highlighted = buildAnnotatedString {
        append(text)
        for (hint in hints) {
            val start = text.indexOf(hint.quote)
            if (start >= 0) addStyle(SpanStyle(background = colors.tertiaryContainer,
                color = colors.onTertiaryContainer), start, start + hint.quote.length)
        }
    }
    SelectionContainer { Text(highlighted) }
}

private class Comparison(val title: String, val metrics: String, val partial: Boolean,
                         val invalid: Boolean, val pairs: List<Pairing>, val frames: List<Pairing>)

private fun evidence(id: Long, row: JSONObject): Evidence {
    val start = row.getLong("startMs")
    val end = row.getLong("endMs")
    val text = requireNotNull(row.optionalString("text"))
    val kind = row.getString("kind")
    require(start >= 0 && end >= start && kind in setOf("OCR", "TRANSCRIPT"))
    return Evidence(VideoDestination(id, start, end.takeIf { it > start }, text),
        if (kind == "OCR") "画面文字" else "转写")
}

private fun parseComparison(id: Long, ref: Long, row: JSONObject): Comparison {
    require(id > 0 && ref > 0 && id != ref && row.getLong("fragmentId") == id && row.getLong("referenceId") == ref)
    val pairs = row.getJSONArray("passages").objects().map {
        val current = evidence(id, it.getJSONObject("current"))
        Pairing(current, evidence(ref, it.getJSONObject("reference")),
            when (it.getString("status")) {
                "IDENTICAL" -> "原文相同"
                "CHECK_DIFFERENCES" -> "核对差异"
                "POSSIBLE_ADDITION" -> "可能新增"
                else -> error("Unrecognized match")
            }, if (it.getString("status") == "IDENTICAL") emptyList() else differences(it, current))
    }
    fun frame(video: Long, ms: Long): Evidence {
        require(ms >= 0)
        return Evidence(VideoDestination(video, startMs = ms), "关键帧")
    }
    val frames = row.getJSONArray("framePairs").objects().map {
        Pairing(frame(id, it.getLong("currentMs")), frame(ref, it.getLong("referenceMs")), "相似画面")
    }
    return Comparison(relationLabel(row.getString("relation")), scores(row), row.getBoolean("sampled"),
        row.getBoolean("invalidVectors"), pairs, frames)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ComparisonPanel(
    id: Long, ref: Long, referenceTitle: String?, request: suspend (String, String) -> JSONObject,
    close: () -> Unit, play: (VideoDestination) -> Unit
) {
    var retry by remember { mutableIntStateOf(0) }
    var result by remember(id, ref, retry) { mutableStateOf<Comparison?>(null) }
    var error by remember(id, ref, retry) { mutableStateOf<String?>(null) }
    var filter by rememberSaveable(id, ref) { mutableIntStateOf(0) }
    LaunchedEffect(id, ref, retry) {
        try {
            val response = request("POST", "/api/v1/similarities/$id/compare/$ref")
            ensureActive()
            result = parseComparison(id, ref, response)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) { error = failureMessage(failure) }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(title = { Text("知识对比") }, navigationIcon = {
                TextButton(onClick = close, modifier = Modifier.testTag("compare_close")) { Text("返回") }
            })
        }) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("compare_list"),
                contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (result == null && error == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                error?.let { message -> item {
                    Text(message, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { retry++ }, modifier = Modifier.testTag("compare_retry")) { Text("重新比对") }
                } }
                result?.let { info ->
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(info.title, style = MaterialTheme.typography.titleLarge)
                            Text("对照视频 · " + (referenceTitle ?: "视频 $ref"))
                            if (info.metrics.isNotBlank()) Text(info.metrics, color = MaterialTheme.colorScheme.primary)
                            if (info.partial) Text("长视频已抽样，仅对比部分原文或画面。")
                            if (info.invalid) Text("部分索引不可用，已跳过相应内容。")
                            Text("“可能新增”指当前视频中未找到高度相似对照的片段，不代表知识库中从未出现。请核对原文、数字和适用条件。",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    val additions = info.pairs.filter { it.status == "可能新增" }
                    val changed = info.pairs.filter { it.differences.isNotEmpty() }
                    val selected = if (filter == 3 && changed.isEmpty()) 0 else filter
                    item {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOfNotNull("全部片段 ${info.pairs.size}", "可能新增 ${additions.size}", "画面 ${info.frames.size}",
                                if (changed.isNotEmpty()) "原文差异 ${changed.size}" else null)
                                .forEachIndexed { index, label ->
                                    FilterChip(selected = selected == index, onClick = { filter = index },
                                        label = { Text(label) }, modifier = Modifier.testTag("compare_filter_$index"))
                                }
                        }
                    }
                    val rows = when (selected) { 1 -> additions; 2 -> info.frames; 3 -> changed; else -> info.pairs }
                    if (rows.isEmpty()) item {
                        Text(when {
                            filter == 2 -> "没有可对齐的关键帧。"
                            info.pairs.isEmpty() -> "缺少可比对的带时间原文，暂不能判断新增知识。"
                            else -> "已比对片段中没有明显新增内容。"
                        })
                    }
                    itemsIndexed(rows) { index, pair ->
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(pair.status, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                if (pair.differences.isNotEmpty()) {
                                    val labels = pair.differences.map { it.label }.distinct().joinToString("、")
                                    Text("请核对：$labels", style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.tertiary)
                                    Text("高亮只表示措辞差异，不代表观点冲突。", style = MaterialTheme.typography.bodySmall)
                                }
                                for ((side, item) in listOf(pair.current, pair.reference).withIndex()) {
                                    if (side == 1) HorizontalDivider()
                                    val name = if (side == 0) "当前" else "对照"
                                    Text("$name · ${item.source}", style = MaterialTheme.typography.labelLarge)
                                    item.target.highlightText?.let {
                                        PassageText(it, if (side == 0) pair.differences else emptyList())
                                    }
                                    TextButton(onClick = { play(item.target) },
                                        modifier = Modifier.testTag("compare_play_${index}_$side")) {
                                        Text("回看$name · ${item.label}")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
