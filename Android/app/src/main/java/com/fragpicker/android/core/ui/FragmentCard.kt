package com.fragpicker.android.core.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.*
import org.json.JSONObject

internal fun JSONObject.videoMatch(): VideoDestination {
    val id = getLong("fragmentId")
    val match = optJSONObject("match") ?: return VideoDestination(id)
    val start = match.optLong("startMs", -1).takeIf {
        it >= 0 && optionalString("videoMediaPath") != null
    }
    val end = match.optLong("endMs", -1).takeIf { start != null && it > start }
    val excerpt = match.optionalString("text")?.let {
        if (match.optString("sourceKind") == "USER_NOTE") "我的笔记：$it" else it.take(1000)
    }
    return VideoDestination(id, start, end, excerpt)
}

@Composable
internal fun SourceExcerpt(target: VideoDestination, onPlay: (VideoDestination) -> Unit) {
    target.highlightText?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 4,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("excerpt_${target.fragmentId}"))
    }
    target.startMs?.let { start ->
        val interval = timestamp(start) + (target.endMs?.let { " – " + timestamp(it) } ?: "")
        FilledTonalButton(onClick = { onPlay(target) },
            modifier = Modifier.testTag("play_match_${target.fragmentId}")) {
            Text("播放片段 · $interval")
        }
    }
}

@Composable
fun FragmentCard(api: JsonApi, item: JSONObject, onOpen: (Long) -> Unit, tagPrefix: String = "fragment",
                 onPlayMatch: ((VideoDestination) -> Unit)? = null) {
    val id = item.getLong("fragmentId")
    ElevatedCard(onClick = { onOpen(id) }, modifier = Modifier.fillMaxWidth().testTag("${tagPrefix}_$id"), shape = MaterialTheme.shapes.extraLarge) {
        val match = item.optJSONObject("match")
        when (match?.optString("sourceKind")) {
            "OCR", "IMAGE_SIMILARITY" -> EvidenceFramePreview(api, id, match?.frameSourcePoint(),
                Modifier.fillMaxWidth().height(180.dp))
            "TRANSCRIPT", "KEY_POINT", "USER_NOTE" -> ContextFramePreview(api, id, match?.frameSourceInterval(), Modifier.fillMaxWidth())
            else -> SignedCover(api, id, item.optionalString("coverMediaPath") != null, Modifier.fillMaxWidth().height(132.dp))
        }
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(item.optionalString("displayTitle") ?: item.optionalString("title") ?: "投喂记录", style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("${tagPrefix}_title_$id"))
            Text("${item.optionalString("author") ?: item.optionalString("sourceHost") ?: "视频资料"} · ${item.optString("businessDate")}",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val target = if (onPlayMatch != null) item.videoMatch() else null
            if (target?.highlightText == null) (item.optionalString("introduction") ?: item.optionalString("summary"))?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("${tagPrefix}_intro_$id"))
            }
                ?: Text("${statusLabel(item.optionalString("status"))} · 整理完成后显示摘要", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (target != null && onPlayMatch != null) {
                when (item.optJSONObject("match")?.optString("sourceKind")) {
                    "IMAGE_SIMILARITY" -> Text("相似画面候选 · 请回看核对", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("${tagPrefix}_visual_$id"))
                    "OCR" -> Text("画面文字 · OCR 识别，需核对", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("${tagPrefix}_visual_$id"))
                }
                SourceExcerpt(target, onPlayMatch)
                if (target.startMs != null && target.endMs != null &&
                    item.optJSONObject("match")?.optString("sourceKind") != "USER_NOTE") {
                    com.fragpicker.android.feature.detail.SaveSegmentButton(api, id, target.startMs, target.endMs)
                }
            }
            item.optJSONArray("categories")?.strings()?.takeIf { it.isNotEmpty() }?.let {
                Text(it.take(3).joinToString(" · ") { category -> categoryLabel(category) }, style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (item.optionalString("status") == "FAILED") Text("处理未完成：${item.optionalString("errorCode") ?: "UNKNOWN"}",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("查看内容与视频 →", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

fun statusLabel(status: String?) = when (status) {
    "READY" -> "已整理"; "FAILED" -> "处理失败"; "PENDING", "QUEUED" -> "等待解析"
    "VISUAL_PENDING" -> "整理画面文字"
    "PARSED", "MEDIA_SAVING" -> "保存媒体"; "TRANSCRIBING", "MEDIA_STORED" -> "转写中"
    "TRANSCRIBED", "ENRICHING", "ENRICHED", "INDEXING" -> "整理知识"; else -> "处理中"
}
