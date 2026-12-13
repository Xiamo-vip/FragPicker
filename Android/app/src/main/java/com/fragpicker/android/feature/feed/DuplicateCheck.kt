package com.fragpicker.android.feature.feed

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.optionalString
import org.json.JSONObject

internal class DuplicateCheck(val items: List<Candidate>, val hasMore: Boolean, val unavailable: Boolean = false) {
    class Candidate(val id: Long, val title: String, val sameLink: Boolean)
    val exact = items.firstOrNull { it.sameLink }

    companion object {
        fun parse(response: JSONObject): DuplicateCheck? {
            val rows = response.getJSONArray("items")
            val more = response.getBoolean("hasMore")
            require(rows.length() <= 20 && (!more || rows.length() == 20))
            val items = List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val id = row.getLong("fragmentId")
                val sameLink = row.getBoolean("sameLink")
                require(id > 0 && (sameLink || row.getBoolean("samePlatformResource")))
                Candidate(id, row.optionalString("title") ?: "未命名视频", sameLink)
            }
            return if (items.isEmpty()) null else DuplicateCheck(items, more)
        }
    }
}

@Composable
internal fun DuplicateDialog(
    check: DuplicateCheck, cancel: () -> Unit, keep: () -> Unit, open: ((Long) -> Unit)?
) {
    val exact = check.exact
    AlertDialog(
        modifier = Modifier.testTag("duplicate_dialog"),
        onDismissRequest = cancel,
        title = { Text(when {
            check.unavailable -> "暂时无法查重"
            exact != null -> "已收藏这个链接"
            else -> "可能已收藏这个视频"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(when {
                    check.unavailable -> "尚未提交。可以返回重试，或跳过检查直接投喂。"
                    exact != null -> "相同链接只保存一次，已有备注和收藏意图不会被覆盖。"
                    else -> "平台视频编号相同，但分享链接不同。保留两条会新建处理任务。"
                })
                check.items.forEach { item ->
                    OutlinedButton(enabled = open != null, onClick = { open?.invoke(item.id) },
                        modifier = Modifier.fillMaxWidth().testTag("duplicate_open_${item.id}")) {
                        Text((if (item.sameLink) "相同链接" else "相同平台编号") + " · " + item.title)
                    }
                }
                if (check.hasMore) Text("仅显示前 20 条匹配记录。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            when {
                exact == null -> Button(onClick = keep, modifier = Modifier.testTag("duplicate_keep")) {
                    Text(if (check.unavailable) "直接投喂" else "保留全部")
                }
                open != null -> Button(onClick = { open(exact.id) }, modifier = Modifier.testTag("duplicate_view")) {
                    Text("查看原收藏")
                }
                else -> TextButton(onClick = cancel) { Text("知道了") }
            }
        },
        dismissButton = {
            TextButton(onClick = cancel, modifier = Modifier.testTag("duplicate_cancel")) { Text("取消投喂") }
        }
    )
}
