package com.fragpicker.android.feature.review

import com.fragpicker.android.core.network.JsonApi
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

private fun JSONObject.integer(key: String, minimum: Long = 1): Long = when (val value = get(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> error("Invalid review integer")
}.also { require(it >= minimum) }
private fun JSONObject.text(key: String, max: Int): String = (get(key) as String).also {
    require(it.isNotBlank() && it.codePointCount(0,it.length) <= max && '\u0000' !in it)
}

internal data class StudyCard(val id: Long, val videoId: Long, val segmentId: Long, val revision: Long,
    val startMs: Long, val endMs: Long, val question: String, val answer: String,
    val kind:String="QUESTION_ANSWER",val origin:String="USER",val options:List<String> = emptyList(),val correctIndex:Int?=null,
    val code:String?=null,val sourceKind:String?=null,val sourceOrdinal:Long?=null) {
    override fun toString() = "StudyCard[id=$id]"
    companion object {
        fun read(j: JSONObject): StudyCard {
            val kind=j.getString("kind");val origin=j.getString("origin")
            require(kind in setOf("QUESTION_ANSWER","MULTIPLE_CHOICE","TRUE_FALSE","CLOZE","IMAGE_QUESTION","CODE_UNDERSTANDING"))
            require(origin in setOf("USER","AI_REVIEWED"))
            val question=j.text("question",500);val answer=j.text("answer",2000)
            var options=emptyList<String>();var correct:Int?=null;var code:String?=null;var sourceKind:String?=null;var ordinal:Long?=null
            if(origin=="USER")require(kind=="QUESTION_ANSWER" && j.isNull("content"))
            else {
                val content=j.getJSONObject("content");require(content.getString("protocolVersion")=="EVIDENCE_REVIEW_DRAFT_V1")
                val job=!content.isNull("generationJobId");val chat=!content.isNull("chatTurnId")
                require(job.xor(chat))
                if(job)content.integer("generationJobId") else content.integer("chatTurnId")
                require(content.integer("generationDraftIndex",0)<=4)
                val source=content.getJSONObject("source");sourceKind=source.getString("sourceKind");require(sourceKind in setOf("TRANSCRIPT","OCR"))
                ordinal=source.integer("sourceOrdinal",0);val start=source.integer("startMs",0);val end=source.integer("endMs",0);require(end>=start && (sourceKind!="OCR" || start==end))
                if(sourceKind=="OCR")require(ordinal==start && start>=j.integer("startMs",0) && start<j.integer("endMs",0))
                val quote=content.text("quote",500);require(source.text("text",500).contains(quote))
                val a=content.getJSONArray("options");require(a.length()<=6);options=(0 until a.length()).map{(a.get(it) as String).also{v->require(v.isNotBlank() && v.codePointCount(0,v.length)<=300 && '\u0000' !in v)}}
                if(kind=="MULTIPLE_CHOICE") { val index=content.integer("correctIndex",0);require(index<=5);correct=index.toInt();require(options.size>=2 && options.distinct().size==options.size && correct in options.indices && answer==options[correct]) }
                else require(options.isEmpty() && content.isNull("correctIndex"))
                if(kind=="CODE_UNDERSTANDING") {code=content.text("code",500);require(quote.contains(code))} else require(content.isNull("code"))
                if(kind=="IMAGE_QUESTION")require(sourceKind=="OCR")
                if(kind=="TRUE_FALSE")require(answer in setOf("TRUE","FALSE"))
                if(kind=="CLOZE")require(question.indexOf("{{blank}}")>=0 && question.indexOf("{{blank}}")==question.lastIndexOf("{{blank}}") && quote.contains(answer))
            }
            return StudyCard(j.integer("id"),j.integer("fragmentId"),j.integer("segmentId"),j.integer("revision"),
                j.integer("startMs",0),j.integer("endMs",0),question,answer,kind,origin,options,correct,code,sourceKind,ordinal).also { require(it.endMs > it.startMs) }
        }
    }
}
internal enum class StudyRating(val label: String) { AGAIN("忘记了"), HARD("有点难"), GOOD("记住了"), EASY("非常熟练") }

/** Retain this exact request across a failed response; retry never generates a different event ID. */
internal data class StudySubmission(val cardId: Long, val cardRevision: Long, val eventId: String,
    val rating: StudyRating, val reviewedAt: Instant?) {
    init {
        require(cardId > 0 && cardRevision > 0)
        require(UUID.fromString(eventId).toString() == eventId)
    }
    fun body() = JSONObject().put("eventId",eventId).put("cardRevision",cardRevision).put("rating",rating.name)
        .also { reviewedAt?.let { at -> it.put("reviewedAt",at.toString()) } }
    override fun toString() = "StudySubmission[card=$cardId]"
}
internal data class StudyMemory(val state: String, val dueAt: Instant, val reviews: Long, val revision: Long) {
    companion object {
        fun read(j: JSONObject): StudyMemory {
            require(j.getString("interpretation") == "MODEL_ESTIMATE_NOT_MASTERY")
            require(j.text("algorithmVersion",64) == "JAVA_FSRS_1.0.0_DEFAULT_V1")
            val state = j.getString("state");require(state in setOf("NEW","LEARNING","REVIEW","RELEARNING"))
            val count=j.integer("reviewCount",0);val revision=j.integer("revision",0)
            if(state == "NEW") {
                require(count == 0L && revision == 0L && j.isNull("stability") && j.isNull("difficulty") && j.isNull("lastReviewAt"))
            } else {
                val stability=j.get("stability") as Number;val difficulty=j.get("difficulty") as Number
                require(stability.toDouble().isFinite() && stability.toDouble()>0 && difficulty.toDouble().isFinite() && difficulty.toDouble() in 1.0..10.0)
                require(count>0 && revision>0 && Instant.parse(j.getString("dueAt")).isAfter(Instant.parse(j.getString("lastReviewAt"))))
            }
            return StudyMemory(state,Instant.parse(j.getString("dueAt")),count,revision)
        }
    }
}
internal data class StudyDue(val card: StudyCard, val memory: StudyMemory)
internal data class StudyQueue(val items: List<StudyDue>, val asOf: Instant, val afterDue: Instant?, val afterId: Long?) {
    companion object {
        fun read(j: JSONObject): StudyQueue {
            val a=j.getJSONArray("items");require(a.length()<=50)
            val items=(0 until a.length()).map { i -> a.getJSONObject(i).let { StudyDue(StudyCard.read(it.getJSONObject("card")),StudyMemory.read(it.getJSONObject("memory"))) } }
            require(items.map { it.card.id }.distinct().size == items.size)
            val asOf=Instant.parse(j.getString("asOf"))
            require(items.all { !it.memory.dueAt.isAfter(asOf) })
            val due=if(j.isNull("nextAfterDue")) null else Instant.parse(j.getString("nextAfterDue"))
            val id=if(j.isNull("nextAfterId")) null else j.integer("nextAfterId")
            require((due==null)==(id==null))
            if(id!=null) require(items.isNotEmpty() && items.last().card.id==id && items.last().memory.dueAt==due)
            return StudyQueue(items,asOf,due,id)
        }
    }
}
internal class ReviewClient(private val call: suspend (String,String,JSONObject?) -> JSONObject) {
    constructor(api: JsonApi): this({method,path,body -> api.request(method,path,body)})
    suspend fun due(): StudyQueue = StudyQueue.read(call("GET","/api/v1/reviews/due",null))
    suspend fun next(queue: StudyQueue): StudyQueue {
        require(queue.afterId!=null && queue.afterDue!=null)
        return StudyQueue.read(call("GET","/api/v1/reviews/due?asOf=${queue.asOf}&afterDue=${queue.afterDue}&afterId=${queue.afterId}",null))
            .also { require(it.asOf==queue.asOf) }
    }
    suspend fun state(id: Long): StudyMemory { require(id>0);return StudyMemory.read(call("GET","/api/v1/reviews/cards/$id/state",null)) }
    suspend fun submit(request: StudySubmission): StudyMemory {
        val j=call("POST","/api/v1/reviews/cards/${request.cardId}/events",request.body())
        require(j.get("reused") is Boolean)
        val event=j.getJSONObject("event")
        require(event.integer("cardId")==request.cardId && event.integer("cardRevision")==request.cardRevision
            && event.getString("eventId")==request.eventId && event.getString("rating")==request.rating.name)
        return StudyMemory.read(j.getJSONObject("current"))
    }
}
