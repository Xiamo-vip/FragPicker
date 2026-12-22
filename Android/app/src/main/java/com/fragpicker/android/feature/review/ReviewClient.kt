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
    val startMs: Long, val endMs: Long, val question: String, val answer: String) {
    override fun toString() = "StudyCard[id=$id]"
    companion object {
        fun read(j: JSONObject): StudyCard {
            require(j.getString("kind") == "QUESTION_ANSWER" && j.getString("origin") == "USER")
            return StudyCard(j.integer("id"),j.integer("fragmentId"),j.integer("segmentId"),j.integer("revision"),
                j.integer("startMs",0),j.integer("endMs",0),j.text("question",500),j.text("answer",2000)).also { require(it.endMs > it.startMs) }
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
