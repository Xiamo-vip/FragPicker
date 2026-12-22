package com.fragpicker.android.feature.claims

import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.objects
import com.fragpicker.android.feature.usage.UsageBudget
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.util.UUID

internal const val COMPARE_JOBS = "/api/v1/claims/compare/jobs"
internal fun JSONObject.compareLong(key: String, min: Long = 1): Long = when(val n = get(key)) {
    is Int -> n.toLong(); is Long -> n; else -> error("Non-integral comparison ID")
}.also { require(it >= min) }
private fun JSONObject.string(key: String, max: Int): String = (get(key) as String).also {
    require(it.isNotBlank() && it.length <= max && '\u0000' !in it)
}
private fun JSONObject.nullableText(key: String, max: Int): String? = if(isNull(key)) null else string(key,max)
private fun JSONObject.flag(key: String) = (get(key) as Boolean)
private fun fingerprint(value: String) = value.also { require(it.matches(Regex("[a-f0-9]{64}"))) }
internal fun selectedVideos(ids: List<Long>): List<Long> = ids.also {
    require(it.size in 2..4 && it.all { id -> id > 0 } && it == it.distinct().sorted())
}
private fun JSONObject.videos(key: String): List<Long> {
    val a=getJSONArray(key)
    return selectedVideos((0 until a.length()).map { i -> when(val n=a.get(i)) {
        is Int -> n.toLong(); is Long -> n; else -> error("Non-integral video ID")
    } })
}
internal data class ComparisonSource(val id: Long, val video: Long, val revision: Long, val words: ClaimWords,
    val start: Long, val end: Long, val title: String, val author: String?) {
    override fun toString() = "ComparisonSource[id=$id]"
    companion object { fun read(j: JSONObject): ComparisonSource {
        fingerprint(j.string("sourceHash",64))
        return ComparisonSource(j.compareLong("claimId"),j.compareLong("videoId"),j.compareLong("revision"),ClaimWords.read(j.getJSONObject("content")),
            j.compareLong("startMs",0),j.compareLong("endMs",0),j.string("title",512),if(j.isNull("author")) null else (j.get("author") as String).also { require(it.length <= 200 && '\u0000' !in it) }.takeIf { it.isNotBlank() }).also {
            require(it.end >= it.start && (it.words.sourceKind != "OCR" || it.start == it.end))
        }
    } }
}
internal data class ComparisonInput(val videos: List<Long>, val sources: List<ComparisonSource>) {
    val ready get() = videos.all { v -> sources.any { it.video == v } }
    override fun toString() = "ComparisonInput[videos=${videos.size},sources=${sources.size}]"
    companion object { fun read(j: JSONObject): ComparisonInput {
        val ids=j.videos("videoIds");val sources=j.getJSONArray("claims").objects().map(ComparisonSource::read)
        require(sources.size <= 12 && sources.map { it.id }.distinct().size == sources.size)
        require(sources.all { it.video in ids } && ids.all { v -> sources.count { it.video == v } <= 3 })
        return ComparisonInput(ids,sources)
    } }
}
internal data class ComparisonPreview(val input: ComparisonInput, val unavailable: List<Long>, val fingerprint: String,
    val budget: UsageBudget, val enabled: Boolean, val canSubmit: Boolean) {
    override fun toString() = "ComparisonPreview[enabled=$enabled,ready=$canSubmit]"
    companion object { fun read(j: JSONObject, expected: List<Long>): ComparisonPreview {
        require(j.flag("notExhaustive") && j.compareLong("maxModelCalls") == 1L)
        val input=ComparisonInput.read(j.getJSONObject("input")); require(input.videos == selectedVideos(expected))
        val missing=j.getJSONArray("unavailableVideoIds");val expectedMissing=input.videos.filter { v -> input.sources.none { it.video == v } }
        require(missing.length() == expectedMissing.size)
        expectedMissing.forEachIndexed { i,v -> require(missing.get(i) is Int || missing.get(i) is Long); require(missing.getLong(i) == v) }
        val budget=UsageBudget.read(j.getJSONObject("budget"));require("CLAIM_COMPARE" in budget.coverage)
        val enabled=j.flag("enabled");val can=j.flag("canSubmit")
        require(can == (enabled && budget.quote.providerEnabled && input.ready))
        return ComparisonPreview(input,expectedMissing,fingerprint(j.string("inputFingerprint",64)),budget,enabled,can)
    } }
}
internal val comparisonStates = setOf("PENDING","RUNNING","BUDGET_WAIT","SUCCEEDED","FAILED","CANCELLED","UNKNOWN")
internal data class ComparisonTask(val id: Long, val videos: List<Long>, val state: String, val call: String, val revision: Long,
    val error: String?, val usage: Long?, val model: String?, val algorithm: String, val charged: Boolean, val enabled: Boolean,
    val due: LocalDateTime, val leaseExpires: LocalDateTime?, val created: LocalDateTime, val updated: LocalDateTime) {
    val active get() = state in setOf("PENDING","RUNNING","BUDGET_WAIT")
    val resumable get() = enabled && (call == "NOT_STARTED" && state in setOf("FAILED","BUDGET_WAIT") || call == "RESPONSE_SAVED" && state == "FAILED" && error == "COMPARISON_PERSISTENCE_FAILED")
    override fun toString() = "ComparisonTask[id=$id,state=$state]"
    companion object { fun read(j: JSONObject): ComparisonTask {
        val state=j.string("state",24);val call=j.string("callState",24)
        require(state in comparisonStates && call in setOf("NOT_STARTED","STARTED","RESPONSE_SAVED"))
        require(when(state) { "SUCCEEDED" -> call == "RESPONSE_SAVED"; "UNKNOWN" -> call == "STARTED"; "BUDGET_WAIT" -> call == "NOT_STARTED"; "PENDING" -> call != "STARTED"; else -> true })
        val usage=if(j.isNull("usageId")) null else j.compareLong("usageId");val model=j.nullableText("model",128)
        val charged=j.flag("chargesMayHaveOccurred"); require(charged == (call != "NOT_STARTED"))
        require(if(call == "NOT_STARTED") usage == null && model == null else model != null)
        fun date(key: String)=LocalDateTime.parse(j.string(key,40))
        return ComparisonTask(j.compareLong("id"),j.videos("fragmentIds"),state,call,j.compareLong("revision"),j.nullableText("errorCode",64),usage,model,
            j.string("algorithmVersion",32),charged,j.flag("enabled"),date("dueAt"),if(j.isNull("leaseExpiresAt")) null else date("leaseExpiresAt"),date("createdAt"),date("updatedAt"))
    } }
}
internal data class ComparisonAssessment(val a: Long, val b: Long, val kind: String, val explanation: String, val quoteA: String, val quoteB: String,
    val relationId: Long, val disposition: String) {
    override fun toString() = "ComparisonAssessment[a=$a,b=$b]"
}
internal data class ComparisonDetail(val task: ComparisonTask, val input: ComparisonInput, val current: Boolean, val report: List<ComparisonAssessment>?) {
    companion object { fun read(j: JSONObject, expected: Long): ComparisonDetail {
        val task=ComparisonTask.read(j.getJSONObject("task")); require(task.id == expected)
        val input=ComparisonInput.read(j.getJSONObject("input"));require(input.ready && task.videos == input.videos)
        val status=j.string("inputStatus",16);require(status in setOf("CURRENT","STALE"))
        val report=if(j.isNull("report")) null else {
            val r=j.getJSONObject("report");require(r.flag("notExhaustive"))
            val pairs=r.getJSONArray("assessments").objects();val refs=r.getJSONArray("relations").objects();require(pairs.size <= 12 && pairs.size == refs.size)
            pairs.mapIndexed { i,p ->
                val a=p.compareLong("claimA");val b=p.compareLong("claimB");require(a < b)
                val left=input.sources.single { it.id == a };val right=input.sources.single { it.id == b };require(left.video != right.video)
                val qa=p.string("quoteA",1000);val qb=p.string("quoteB",1000);require(left.words.quote.contains(qa) && right.words.quote.contains(qb))
                val kind=p.string("kind",32);require(kind in claimKinds)
                val disposition=refs[i].string("disposition",32);require(disposition in setOf("CREATED","REFRESHED","RETAINED","RETAINED_USER_CHOICE"))
                ComparisonAssessment(a,b,kind,p.string("explanation",1200),qa,qb,refs[i].compareLong("id"),disposition)
            }.also { rows -> require(rows.map { it.a to it.b }.distinct().size == rows.size && rows.map { it.relationId }.distinct().size == rows.size) }
        }
        require((task.state == "SUCCEEDED") == (report != null))
        return ComparisonDetail(task,input,status == "CURRENT",report)
    } }
}
internal data class ComparisonPage(val items: List<ComparisonTask>, val next: Long?) {
    companion object { fun read(j: JSONObject, after: Long): ComparisonPage {
        val rows=j.getJSONArray("items").objects().map(ComparisonTask::read);require(rows.size <= 20)
        var last=after;rows.forEach { require(it.id > last);last=it.id }
        val next=if(j.isNull("nextAfter")) null else j.compareLong("nextAfter");require(next == null || rows.isNotEmpty() && next == last)
        return ComparisonPage(rows,next)
    } }
}
/** Persist only confirmed IDs/fingerprints and UUID, never evidence text or bearer credentials. */
internal data class ComparisonCommand(val owner: Long, val videos: List<Long>, val inputHash: String, val priceHash: String, val key: String) {
    init { require(owner > 0);selectedVideos(videos);fingerprint(inputHash);fingerprint(priceHash);require(UUID.fromString(key).toString() == key) }
    fun body()=JSONObject().put("fragmentIds",JSONArray(videos)).put("inputFingerprint",inputHash).put("pricingFingerprint",priceHash).put("confirmed",true)
    fun saved()=body().put("owner",owner).put("key",key).toString()
    override fun toString() = "ComparisonCommand[REDACTED]"
    companion object {
        fun confirmed(owner: Long, preview: ComparisonPreview): ComparisonCommand {
            require(preview.canSubmit)
            return ComparisonCommand(owner,preview.input.videos,preview.fingerprint,preview.budget.quote.fingerprint,UUID.randomUUID().toString())
        }
        fun read(raw: String): ComparisonCommand {
            require(raw.length <= 4096);val j=JSONObject(raw);require(j.flag("confirmed"))
            return ComparisonCommand(j.compareLong("owner"),j.videos("fragmentIds"),j.string("inputFingerprint",64),j.string("pricingFingerprint",64),j.string("key",36))
        }
    }
}
/** Exact decimals and the original idempotency key share the authenticated transport. */
internal class ComparisonJobsApi(private val api: JsonApi) {
    suspend fun request(method: String, path: String, body: JSONObject?, key: String?): JSONObject {
        require(path == "/api/v1/claims/compare/preview" || path == COMPARE_JOBS || path.startsWith("$COMPARE_JOBS/") || path.startsWith("$COMPARE_JOBS?"))
        return api.requestExact(method,path,body,key)
    }
}
