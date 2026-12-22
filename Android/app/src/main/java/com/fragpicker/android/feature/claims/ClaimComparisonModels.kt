package com.fragpicker.android.feature.claims

import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.VideoDestination
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal const val CLAIM_PATH = "/api/v1/claims"
internal val claimKinds = linkedMapOf("AGREEMENT" to "一致", "COMPLEMENTARY" to "互补", "APPARENT_CONFLICT" to "表面冲突",
    "DIRECT_CONFLICT" to "明显冲突候选", "INSUFFICIENT" to "证据不足")
private fun JSONObject.number(key: String, minimum: Long = 0): Long = when(val value = get(key)) {
    is Long -> value
    is Int -> value.toLong()
    else -> error("Non-integral claim coordinate")
}.also { require(it >= minimum) }
private fun JSONObject.text(key: String, limit: Int): String = getString(key).also {
    require(it.isNotBlank() && it.codePointCount(0,it.length) <= limit && !it.contains('\u0000'))
}
internal data class ClaimWords(val topic: String, val conclusion: String, val conditions: List<String>, val examples: List<String>,
    val sourceKind: String, val ordinal: Long, val quote: String) {
    companion object {
        fun read(j: JSONObject): ClaimWords {
            val quote = j.text("quote",500)
            fun parts(key: String): List<String> {
                val a = j.getJSONArray(key); require(a.length() <= 4)
                return (0 until a.length()).map { a.getString(it).also { p -> require(p.isNotBlank() && p.codePointCount(0,p.length)<=200 && quote.contains(p)) } }
                    .also { require(it.distinct().size == it.size) }
            }
            return ClaimWords(j.text("topic",160),j.text("conclusion",500).also { require(quote.contains(it)) },parts("conditions"),parts("examples"),
                j.getString("sourceKind").also { require(it in setOf("TRANSCRIPT","OCR")) },j.number("sourceOrdinal"),quote)
        }
    }
}
internal data class ClaimSide(val claimId: Long, val videoId: Long, val title: String, val author: String?, val words: ClaimWords,
    val quote: String, val start: Long, val end: Long, val basisRevision: Long, val currentRevision: Long,
    val sourceCurrent: Boolean, val timeStatus: String, val basisMatches: Boolean) {
    fun target(): VideoDestination = VideoDestination(videoId,start,end.takeIf { it > start },quote)
    val playable get() = sourceCurrent && basisMatches && timeStatus == "WITHIN_DURATION" && start < Int.MAX_VALUE && end <= Int.MAX_VALUE
    companion object {
        fun read(view: JSONObject, basis: JSONObject): ClaimSide {
            val id = view.number("id",1); require(basis.number("claimId",1) == id)
            val rev = view.number("revision",1); val originalRev = basis.number("claimRevision",1); require(rev >= originalRev)
            val words = ClaimWords.read(basis.getJSONObject("content")); val current = ClaimWords.read(view.getJSONObject("content"))
            val start = basis.number("startMs"); val end = basis.number("endMs"); require(end >= start && (words.sourceKind != "OCR" || start == end))
            require(basis.text("sourceHash",64).matches(Regex("[a-f0-9]{64}")))
            val quote = basis.text("quote",500); require(words.quote.contains(quote))
            val evidence = view.getJSONObject("evidence"); val status = evidence.getString("status"); require(status in setOf("CURRENT","STALE"))
            val time = evidence.getString("timeStatus"); require(time in setOf("WITHIN_DURATION","OUT_OF_RANGE","DURATION_UNKNOWN"))
            require(view.getString("supportStatus") == "NOT_ASSESSED")
            val same = originalRev == rev && words == current && start == evidence.number("startMs") && end == evidence.number("endMs")
                && words.sourceKind == evidence.getString("sourceKind") && words.ordinal == evidence.number("sourceOrdinal") && evidence.text("quote",500).contains(quote)
            return ClaimSide(id,view.number("fragmentId",1),view.text("title",512),view.optionalString("author"),words,quote,start,end,originalRev,rev,
                status == "CURRENT" && !view.getBoolean("hidden"),time,same)
        }
    }
}
internal data class ClaimRelation(val id: Long, val a: ClaimSide, val b: ClaimSide, val kind: String, val explanation: String,
    val originalKind: String, val originalExplanation: String, val model: String, val algorithm: String,
    val current: Boolean, val modified: Boolean, val reviewed: Boolean, val hidden: Boolean, val revision: Long) {
    val playable get() = current && a.playable && b.playable
    companion object {
        fun read(j: JSONObject): ClaimRelation {
            val a = ClaimSide.read(j.getJSONObject("a"),j.getJSONObject("basisA")); val b = ClaimSide.read(j.getJSONObject("b"),j.getJSONObject("basisB"))
            require(a.claimId < b.claimId && a.videoId != b.videoId)
            val status = j.getString("basisStatus"); require(status in setOf("CURRENT","STALE"))
            val modified = j.getBoolean("userModified"); require(j.getString("assessmentStatus") == if(modified) "USER_CORRECTED" else "MODEL_CANDIDATE")
            if(status == "CURRENT") require(a.sourceCurrent && b.sourceCurrent && a.basisMatches && b.basisMatches)
            return ClaimRelation(j.number("id",1),a,b,j.getString("kind").also { require(it in claimKinds) },j.text("explanation",600),
                j.getString("originalKind").also { require(it in claimKinds) },j.text("originalExplanation",600),j.text("model",128),j.text("algorithmVersion",64),
                status == "CURRENT",modified,j.getBoolean("reviewedByUser"),j.getBoolean("hidden"),j.number("revision",1))
        }
    }
}
internal data class ClaimPage(val items: List<ClaimRelation>, val next: Long?, val automatic: Boolean) {
    companion object {
        fun read(j: JSONObject, video: Long, after: Long, kind: String?, hidden: Boolean): ClaimPage {
            require(j.getBoolean("notExhaustive")); val rows = j.getJSONArray("items").objects().map(ClaimRelation::read); require(rows.size <= 20)
            var last = after
            rows.forEach { require(it.id > last && video in setOf(it.a.videoId,it.b.videoId) && (kind == null || it.kind == kind) && (hidden || !it.hidden)); last = it.id }
            val next = if(j.isNull("nextAfter")) null else j.number("nextAfter",1); if(next != null) require(rows.isNotEmpty() && next == last)
            return ClaimPage(rows,next,j.getBoolean("automaticComparisonEnabled"))
        }
    }
}
internal data class ClaimEditIntent(val owner: Long, val video: Long, val id: Long, val revision: Long, val kind: String,
    val explanation: String, val reviewed: Boolean, val hidden: Boolean) {
    init { require(owner > 0 && video > 0 && id > 0 && revision > 0 && kind in claimKinds && explanation.isNotBlank() && explanation.codePointCount(0,explanation.length)<=600 && !explanation.contains('\u0000')) }
    fun body() = JSONObject().put("expectedRevision",revision).put("kind",kind).put("explanation",explanation).put("reviewedByUser",reviewed).put("hidden",hidden)
    fun saved() = body().put("owner",owner).put("video",video).put("id",id).toString()
    fun matches(row: ClaimRelation) = row.id == id && row.revision > revision && row.kind == kind && row.explanation == explanation && row.reviewed == reviewed && row.hidden == hidden && row.modified
    companion object {
        fun read(text: String): ClaimEditIntent { val j = JSONObject(text); return ClaimEditIntent(j.number("owner",1),j.number("video",1),j.number("id",1),j.number("expectedRevision",1),j.getString("kind"),j.text("explanation",600),j.getBoolean("reviewedByUser"),j.getBoolean("hidden")) }
    }
}

internal class ClaimBrowserState(val owner: Long, val video: Long, private val request: suspend (String,String,JSONObject?) -> JSONObject,
    private val saved: () -> String?, private val save: (String?) -> Unit) {
    var page by mutableStateOf<ClaimPage?>(null); private set
    var selected by mutableStateOf<ClaimRelation?>(null); private set
    var fresh by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    var retryAllowed by mutableStateOf(false); private set
    var writing by mutableStateOf(false); private set
    val unresolved get() = saved() != null
    val pending get() = saved()?.let { runCatching { ClaimEditIntent.read(it).also { p -> require(p.owner == owner && p.video == video) } }.getOrNull() }
    private var kind: String? = null; private var hidden = false
    private fun checked(row: ClaimRelation): ClaimRelation = row.also { require(video in setOf(it.a.videoId,it.b.videoId)) }
    private fun failure(e: Exception) {
        fresh = false
        if(e is AuthApiFailure && e.status in setOf(401,403,404)) { page = null; selected = null }
        error = if(e is AuthApiFailure && e.status == 409) "观点或版本已更新，请刷新后重新核对。" else failureMessage(e)
    }
    suspend fun load(filter: String?, includeHidden: Boolean, more: Boolean = false) {
        if(busy || writing) return
        val after = if(more) page?.next ?: return else 0L
        if(more && (filter != kind || includeHidden != hidden)) { fresh=false; error="筛选已变化，请刷新后再加载更多。"; return }
        busy = true; fresh = false; error = null; kind = filter; hidden = includeHidden
        try {
            val suffix = "fragmentId=$video&after=$after&limit=20" + (filter?.let { "&kind=$it" } ?: "") + "&includeHidden=$includeHidden"
            val next = ClaimPage.read(request("GET","$CLAIM_PATH/compare?$suffix",null),video,after,filter,includeHidden)
            val refreshed = selected?.let { old -> checked(ClaimRelation.read(request("GET","$CLAIM_PATH/relations/${old.id}",null))).also { require(it.id == old.id) } }
            currentCoroutineContext().ensureActive(); page = if(more) next.copy(items = page!!.items + next.items) else next; selected = refreshed; fresh = true
        } catch(e: CancellationException) { throw e } catch(e: Exception) { failure(e) } finally { busy = false }
    }
    suspend fun open(id: Long) {
        if(busy || writing || unresolved) return
        busy = true; fresh = false; error = null
        try { val row = checked(ClaimRelation.read(request("GET","$CLAIM_PATH/relations/$id",null))); require(row.id == id)
            currentCoroutineContext().ensureActive(); selected = row; fresh = true
        } catch(e: CancellationException) { throw e } catch(e: Exception) { failure(e) } finally { busy = false }
    }
    fun back() { selected = null; notice = null }
    fun paused() { fresh = false; retryAllowed = false }
    fun abandon() { save(null); retryAllowed = false; notice = "已结束本地核对；服务器上已发生的修改不会撤回。" }
    suspend fun submit(intent: ClaimEditIntent, retry: Boolean = false) {
        if(writing || busy) return
        if(intent.owner != owner || intent.video != video || (if(retry) pending != intent || !retryAllowed else unresolved || !fresh || selected?.id != intent.id || selected?.revision != intent.revision)
            || intent.reviewed && selected?.current != true) {
            retryAllowed=false; failure(AuthApiFailure(409,"CLAIM_COMPARISON_CHANGED")); return
        }
        save(intent.saved()); writing = true; fresh = false; retryAllowed = false; error = null
        try {
            val row = checked(ClaimRelation.read(request("PUT","$CLAIM_PATH/relations/${intent.id}",intent.body())))
            require(intent.matches(row)); currentCoroutineContext().ensureActive(); save(null); selected = row; fresh = true; notice = "修改已保存。"
        } catch(e: CancellationException) { throw e } catch(e: Exception) {
            if(e is AuthApiFailure && e.status in setOf(400,401,403,404,409)) save(null)
            failure(e)
        } finally { writing = false }
    }
    suspend fun reconcile() {
        val intent = pending ?: return; if(busy || writing) return
        busy = true; fresh = false; error = null; retryAllowed = false
        try {
            val row = checked(ClaimRelation.read(request("GET","$CLAIM_PATH/relations/${intent.id}",null))); require(row.id == intent.id)
            currentCoroutineContext().ensureActive(); selected = row; fresh = true
            when {
                intent.matches(row) -> { save(null); notice = "已读取服务器，修改已生效。" }
                row.revision == intent.revision -> { retryAllowed = true; notice = "服务器仍为原版本；可手动重试同一修改，或仅放弃本地核对。" }
                else -> { save(null); notice = "服务器已有其他修改，请基于当前状态重新核对。" }
            }
        } catch(e: CancellationException) { throw e } catch(e: Exception) { failure(e) } finally { busy = false }
    }
}
