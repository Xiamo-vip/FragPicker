package com.fragpicker.android.feature.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.optionalString
import com.fragpicker.android.core.network.timestamp
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.core.ui.videoMatch
import org.json.JSONObject

private fun JSONObject.boundCard(check: JSONObject): JSONObject? {
    val card = optJSONArray("cards")?.optJSONObject(check.optInt("cardIndex", -1)) ?: return null
    val video = card.optLong("fragmentId", -1)
    val chunk = card.optJSONObject("match")?.optInt("chunkOrdinal", -1) ?: -1
    val marker = check.optString("marker")
    return card.takeIf { video > 0 && chunk >= 0 && (marker == "[资料$video]" || marker == "[资料$video#$chunk]") }
}

@Composable
internal fun CitationChecks(turn: JSONObject, onPlay: (VideoDestination) -> Unit) {
    val report = turn.optJSONObject("evidenceReview") ?: return
    if (report.optString("method") != "EXTRACTIVE_V1") return
    val checks = report.optJSONArray("checks") ?: return
    val count = checks.length().coerceAtMost(32)
    if (count == 0) return
    val id = turn.getLong("turnId")
    var open by rememberSaveable(id) { mutableStateOf(false) }
    val attention = (0 until count).count {
        val check = checks.optJSONObject(it)
        check == null || check.optString("status") != "SUPPORTED" || turn.boundCard(check) == null ||
            turn.boundCard(check)?.optJSONObject("match")?.optString("sourceKind") == "IMAGE_SIMILARITY"
    }
    val summary = if (attention > 0) "$attention 条待核对" else "$count 条原文匹配"
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { open = !open }, modifier = Modifier.testTag("checks_$id")) {
                Text("原文核对 · $summary · " + if (open) "收起" else "展开")
            }
            if (report.optBoolean("truncated")) Text("仅核对前 $count 处引用。", style = MaterialTheme.typography.bodySmall)
            if (open) {
                Text("只比对引用附近的表述与转写、画面文字。转述可能匹配不到，原文匹配也不代表事实正确。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (i in 0 until count) {
                    val check = checks.optJSONObject(i) ?: continue
                    val card = turn.boundCard(check)
                    HorizontalDivider()
                    CitationCheck(check, card, "check_${id}_$i", onPlay)
                }
            }
        }
    }
}

@Composable
private fun CitationCheck(check: JSONObject, card: JSONObject?, tag: String, onPlay: (VideoDestination) -> Unit) {
    val marker = check.optString("marker")
    val match = card?.optJSONObject("match")
    val imageCandidate = match?.optString("sourceKind") == "IMAGE_SIMILARITY"
    val status = if (card != null && !imageCandidate) check.optString("status") else "INSUFFICIENT"
    val label = when (status) {
        "SUPPORTED" -> "有直接依据"
        "PARTIALLY_SUPPORTED" -> "仅部分表述有依据"
        "CONFLICTING" -> "措辞相反，请核对"
        else -> when {
            imageCandidate -> "相似画面候选，非事实依据"
            check.optString("reason") == "AMBIGUOUS_SOURCE" -> "同一视频有多个片段，引用不明确"
            card == null -> "来源不可用"
            check.optString("reason") == "INDIRECT_SOURCE" -> "缺少转写或画面原文"
            else -> "原文依据不足"
        }
    }
    Text("$marker · $label", Modifier.testTag(tag), style = MaterialTheme.typography.titleSmall,
        color = when (status) {
            "SUPPORTED" -> MaterialTheme.colorScheme.primary
            "CONFLICTING" -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurface
        })
    check.optionalString("claim")?.let { Text("回答：$it", style = MaterialTheme.typography.bodyMedium) }
    if (card == null || match == null) return
    val kind = when (match.optString("sourceKind")) {
        "IMAGE_SIMILARITY" -> "相似画面候选"
        "OCR" -> "画面文字"
        "TRANSCRIPT" -> "语音转写"
        else -> "资料摘录"
    }
    match.optionalString("text")?.let {
        SelectionContainer { Text("$kind：$it", style = MaterialTheme.typography.bodyMedium) }
    }
    val target = card.videoMatch()
    target.startMs?.let { start ->
        TextButton(onClick = { onPlay(target) }, modifier = Modifier.testTag("${tag}_play")) {
            Text("回看依据 · " + timestamp(start) + (target.endMs?.let { " – " + timestamp(it) } ?: ""))
        }
    }
}
