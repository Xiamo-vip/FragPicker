package com.fragpicker.android.feature.usage

import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.failureMessage
import org.json.JSONObject
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

internal const val USAGE_PATH = "/api/v1/usage"
internal fun JSONObject.textOrNull(key: String): String? = if (isNull(key)) null else getString(key)
internal fun amount(value: String): BigDecimal {
    require(value.length <= 40)
    val number = value.toBigDecimal()
    require(number.scale() in -8..8 && number.signum() >= 0 && number < BigDecimal("10000000000000000"))
    return number
}
internal fun JSONObject.money(key: String): BigDecimal? = textOrNull(key)?.let(::amount)
internal fun BigDecimal.display(): String = stripTrailingZeros().toPlainString()
internal fun purpose(value: String): String = when(value) {
    "ENRICHMENT" -> "知识增强"; "DIGEST" -> "日总结"; "CHAT" -> "流式聊天"; "CLAIM_COMPARE" -> "主动观点比较"; "REVIEW_GENERATE" -> "AI复习出题"; "FEYNMAN_FEEDBACK" -> "费曼复述反馈"; "ACTION_GENERATE" -> "行动草案生成"; else -> "$value（服务器类型）"
}
internal fun JSONObject.coverage(): List<String> {
    val a = getJSONArray("coveredPurposes")
    return (0 until a.length()).map { a.getString(it).also { s -> require(s.matches(Regex("[A-Z_]{1,32}"))) } }
        .also { require(it.isNotEmpty() && it.distinct().size == it.size) }
}
internal data class UsagePolicy(val enabled: Boolean, val calls: Int, val cost: BigDecimal?, val currency: String,
    val fingerprint: String, val blocked: Boolean, val revision: Long) {
    companion object { fun read(j: JSONObject) = UsagePolicy(j.getBoolean("enabled"), j.getInt("dailyCallLimit"), j.money("dailyCostLimit"),
        j.getString("currency"), j.getString("pricingFingerprint"), j.getBoolean("blocked"), j.getLong("revision")).also {
        require(it.calls in 0..1_000_000 && it.revision >= 0 && it.currency.matches(Regex("[A-Z]{3}")) && it.fingerprint.matches(Regex("[a-f0-9]{64}")))
    } }
}
internal data class UsageQuote(val model: String, val providerEnabled: Boolean, val currency: String, val inputRate: BigDecimal?,
    val outputRate: BigDecimal?, val reserve: BigDecimal?, val fingerprint: String, val priced: Boolean,
    val inputCap: Int, val outputCap: Int) {
    companion object { fun read(j: JSONObject) = UsageQuote(j.getString("model"), j.getBoolean("providerEnabled"), j.getString("currency"),
        j.money("inputPerMillion"), j.money("outputPerMillion"), j.money("perRequestReserve"), j.getString("fingerprint"), j.getBoolean("priced"),
        j.getInt("inputTokenCeiling"), j.getInt("outputTokenCeiling")).also {
        require(it.model.isNotBlank() && it.model.length <= 128 && it.currency.matches(Regex("[A-Z]{3}")) && it.fingerprint.matches(Regex("[a-f0-9]{64}")))
        require(it.inputCap > 0 && it.outputCap > 0)
        require(if(it.priced) it.inputRate != null && it.outputRate != null && it.reserve != null else it.inputRate == null && it.outputRate == null && it.reserve == null)
    } }
}
internal data class UsageBudget(val policy: UsagePolicy, val quote: UsageQuote, val day: LocalDate,
    val admitted: Long, val unpriced: Long, val committed: BigDecimal, val currencies: Long, val totalsCurrency: String?, val coverage: List<String>) {
    companion object { fun read(j: JSONObject): UsageBudget {
        val today = j.getJSONObject("today")
        return UsageBudget(UsagePolicy.read(j.getJSONObject("policy")), UsageQuote.read(j.getJSONObject("currentQuote")), LocalDate.parse(j.getString("businessDate")),
            today.getLong("admitted"), today.getLong("unpriced"), today.money("committed") ?: error("Missing committed amount"), today.getLong("currencies"), today.textOrNull("currency"), j.coverage()).also {
            require(it.admitted >= 0 && it.unpriced in 0..it.admitted && it.currencies in 0..it.admitted)
            require(if(it.currencies == 0L) it.totalsCurrency == null else it.totalsCurrency?.matches(Regex("[A-Z]{3}")) == true)
        }
    } }
}
internal data class UsageDay(val date: LocalDate, val currency: String, val admitted: Long, val reported: Long, val unresolved: Long,
    val unpriced: Long, val input: Long, val output: Long, val knownCost: BigDecimal, val held: BigDecimal, val elapsed: Long) {
    companion object { fun read(j: JSONObject) = UsageDay(LocalDate.parse(j.getString("businessDate")), j.getString("currency"), j.getLong("admittedCalls"),
        j.getLong("reportedCalls"), j.getLong("unresolvedCalls"), j.getLong("unpricedCalls"), j.getLong("reportedInputTokens"), j.getLong("reportedOutputTokens"),
        j.money("knownEstimatedCost") ?: error("Missing known cost"), j.money("heldReserve") ?: error("Missing reserve"), j.getLong("elapsedMs")).also {
        require(it.currency.matches(Regex("[A-Z]{3}")) && it.admitted >= 0 && it.reported >= 0 && it.unresolved >= 0)
        require(it.reported <= it.admitted && it.unresolved == it.admitted - it.reported && it.unpriced in 0..it.admitted && it.input >= 0 && it.output >= 0 && it.elapsed >= 0)
    } }
}
internal data class UsageRecord(val id: Long, val owner: Long, val purpose: String, val model: String, val state: String,
    val day: LocalDate, val currency: String, val input: Long?, val output: Long?, val reserve: BigDecimal?, val cost: BigDecimal?,
    val elapsed: Long?, val reason: String?, val created: LocalDateTime) {
    companion object { fun read(j: JSONObject, owner: Long) = UsageRecord(j.getLong("id"), j.getLong("userId"), j.getString("purpose"), j.getString("model"),
        j.getString("state"), LocalDate.parse(j.getString("businessDate")), j.getString("currency"),
        if(j.isNull("inputTokens")) null else j.getLong("inputTokens"), if(j.isNull("outputTokens")) null else j.getLong("outputTokens"),
        j.money("reservedCost"), j.money("estimatedCost"), if(j.isNull("elapsedMs")) null else j.getLong("elapsedMs"), j.textOrNull("reason"),
        LocalDateTime.parse(j.getString("createdAt"))).also {
        require(it.id > 0 && it.owner == owner && it.purpose.matches(Regex("[A-Z_]{1,32}")) && it.model.length in 1..128)
        require(it.state in setOf("STARTED","REPORTED","UNKNOWN","OVERRUN") && it.currency.matches(Regex("[A-Z]{3}")))
        require(it.input == null || it.input >= 0); require(it.output == null || it.output >= 0); require(it.elapsed == null || it.elapsed >= 0)
        require((it.input == null) == (it.output == null)); if(it.state in setOf("REPORTED","OVERRUN")) require(it.input != null)
        if(it.state in setOf("STARTED","UNKNOWN")) require(it.input == null && it.cost == null)
        require(it.cost == null || it.reserve != null); require(it.reason == null || it.reason.length <= 64)
    } }
}
internal data class UsagePage(val records: List<UsageRecord>, val next: Long?) {
    companion object { fun read(j: JSONObject, owner: Long, after: Long): UsagePage {
        val a = j.getJSONArray("items"); val records = (0 until a.length()).map { UsageRecord.read(a.getJSONObject(it), owner) }
        val next = if(j.isNull("nextAfter")) null else j.getLong("nextAfter")
        require(records.size <= 20 && records.all { it.id > after } && records.zipWithNext().all { (a,b) -> a.id < b.id })
        require(next == null || records.isNotEmpty() && next == records.last().id)
        return UsagePage(records,next)
    } }
}
internal data class BudgetIntent(val revision: Long, val enabled: Boolean, val calls: Int, val cost: BigDecimal?,
    val fingerprint: String, val acknowledge: Boolean) {
    fun body() = JSONObject().put("expectedRevision", revision).put("enabled", enabled).put("dailyCallLimit", calls)
        // A decimal string avoids Android JSONObject converting large exact money through Double.
        .put("dailyCostLimit", cost?.display() ?: JSONObject.NULL).put("pricingFingerprint", fingerprint).put("acknowledgeOverrun", acknowledge)
    fun matches(policy: UsagePolicy) = policy.enabled == enabled && policy.calls == calls &&
        (policy.cost == null && cost == null || policy.cost != null && cost != null && policy.cost.compareTo(cost) == 0) && (!enabled || policy.fingerprint == fingerprint)
    fun retryable(budget: UsageBudget) = budget.policy.revision == revision && budget.quote.fingerprint == fingerprint
    companion object {
        fun create(budget: UsageBudget, enabled: Boolean, calls: String, cost: String, acknowledge: Boolean): BudgetIntent {
            require(calls.matches(Regex("0|[1-9][0-9]{0,6}")) && calls.toInt() <= 1_000_000) { "每日次数须为0至1000000的整数。" }
            require(cost.isBlank() || cost.matches(Regex("(0|[1-9][0-9]{0,9})(\\.[0-9]{1,8})?"))) { "金额最多8位小数，不使用负数、逗号或科学计数法。" }
            val value = cost.takeIf { it.isNotBlank() }?.let(::amount)
            require(value == null || value <= BigDecimal("1000000000")) { "金额须在0至1000000000之间。" }
            require(!enabled || value == null || budget.quote.priced) { "当前模型未定价，仅可设置次数上限；金额留空。" }
            require(!enabled || !budget.policy.blocked || acknowledge) { "请先勾选已核对超限记录。" }
            return BudgetIntent(budget.policy.revision, enabled, calls.toInt(), value, budget.quote.fingerprint, acknowledge)
        }
        fun read(raw: String): BudgetIntent {
            val j = JSONObject(raw); val intent = BudgetIntent(j.getLong("expectedRevision"), j.getBoolean("enabled"), j.getInt("dailyCallLimit"), j.money("dailyCostLimit"),
                j.getString("pricingFingerprint"), j.getBoolean("acknowledgeOverrun"))
            require(intent.revision >= 0 && intent.calls in 0..1_000_000 && intent.fingerprint.matches(Regex("[a-f0-9]{64}")))
            require(intent.cost == null || intent.cost <= BigDecimal("1000000000"))
            return intent
        }
    }
}
internal fun usageFailure(e: Exception): String = if(e is AuthApiFailure) when(e.code) {
    "MODEL_BUDGET_CHANGED", "MODEL_PRICING_CHANGED", "MODEL_BUDGET_ACK_REQUIRED" -> "服务器预算或计价已变化，请刷新核对后重新确认。"
    "MODEL_USAGE_PRICE_REQUIRED" -> "当前模型没有完整费率，金额留空后可设置次数上限。"
    "MODEL_USAGE_UNPRICED_HISTORY" -> "今日存在未定价记录，暂不能启用金额上限；可先使用次数上限。"
    "MODEL_USAGE_CURRENCY_CHANGED" -> "今日存在不同币种记录，请核对后使用次数上限，不自动换汇。"
    else -> failureMessage(e)
} else failureMessage(e)
