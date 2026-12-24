package com.fragpicker.android.feature.search

import org.json.JSONObject

/** Presentation only: never infer that the model ran from scores or the selected chip. */
fun searchRankingMessage(response: JSONObject): String {
    val ranking = response.optJSONObject("ranking")
        ?: return "服务端未确认重排序状态，请切换到混合检索核对。"
    return when (ranking.opt("state")) {
        "APPLIED" -> {
            val count = ranking.opt("candidates")
            val model = ranking.opt("model") as? String
            val number = when (count) { is Int -> count; is Long -> count.takeIf { it in 1..16 }?.toInt(); else -> null }
            if (number == null || number !in 1..16 || model == null || !model.matches(Regex("[A-Za-z0-9._:/-]{1,160}")))
                "服务端重排序状态不完整，请切换到混合检索核对。"
            else "本地重排序已应用 · $number 个候选片段；未评分的候选仍沿用原顺序。"
        }
        "DISABLED" -> "服务端尚未开启本地重排序，当前结果沿用混合检索。"
        "EMPTY" -> "没有可重排序的候选片段。"
        "FALLBACK" -> "本地重排序${when (ranking.opt("reason")) {
            "TIMEOUT" -> "超时"
            "BUSY" -> "繁忙"
            "INVALID_RESPONSE" -> "响应无效"
            else -> "暂不可用"
        }}，已保留混合检索结果。"
        "NOT_REQUESTED" -> "服务端未执行本地重排序，当前结果沿用混合检索。"
        else -> "服务端未确认重排序状态，请切换到混合检索核对。"
    }
}
