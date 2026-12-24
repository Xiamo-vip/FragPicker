package com.fragpicker.android.feature.review

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal const val CHAT_REVIEW_VERSION="CHAT_REVIEW_QUESTIONS_V1"
internal fun chatReviewPath(session:Long,turn:Long):String {
    require(session>0 && turn>0)
    return "/api/v1/chat/sessions/$session/messages/$turn/review-questions"
}
internal data class ChatReviewItem(val index:Int,val draft:GenerationCandidate,val approved:Long?)
internal data class ChatReviewDrafts(val status:String,val video:Long?,val segment:Long?,val start:Long?,val end:Long?,val fingerprint:String?,val items:List<ChatReviewItem>){
    override fun toString()="ChatReviewDrafts[status=$status]"
    companion object{fun read(j:JSONObject,turn:Long):ChatReviewDrafts{
        require(turn>0 && j.getString("version")==CHAT_REVIEW_VERSION && j.reviewBoolean("confirmationRequired") && j.reviewBoolean("reviewRequired") && j.getString("semanticSupport")=="NOT_ASSESSED")
        val status=j.getString("status");require(status in setOf("CURRENT","STALE","NOT_AVAILABLE","INVALID_RESPONSE","UNAVAILABLE"))
        val a=j.getJSONArray("items");require(a.length()<=5)
        if(status!="CURRENT"){
            require(a.length()==0 && listOf("fragmentId","segmentId","startMs","endMs","inputFingerprint").all{j.isNull(it)})
            return ChatReviewDrafts(status,null,null,null,null,null,emptyList())
        }
        val video=j.reviewLong("fragmentId");val segment=if(j.isNull("segmentId"))null else j.reviewLong("segmentId")
        val start=j.reviewLong("startMs",0);val end=j.reviewLong("endMs",0);require(end>start)
        val items=(0 until a.length()).map{i->val n=a.getJSONObject(i);require(n.reviewLong("index",0)==i.toLong())
            val candidate=GenerationCandidate.read(n.getJSONObject("draft"));candidate.chatCard(video,segment,turn,i)
            val src=candidate.source;require(if(src.kind=="OCR")src.start>=start && src.start<end else src.end>start && src.start<end)
            ChatReviewItem(i,candidate,if(n.isNull("approvedCardId"))null else n.reviewLong("approvedCardId"))}
        return ChatReviewDrafts(status,video,segment,start,end,j.reviewHash("inputFingerprint"),items)
    }}
}
/** Immutable intent; persists before POST, keeps the same UUID and edited payload on every retry. */
internal data class ChatReviewPending(val session:Long,val turn:Long,val video:Long,val segment:Long?,val start:Long,val end:Long,val payload:String){
    init{
        require(session>0 && turn>0 && video>0 && (segment==null || segment>0) && start>=0 && end>start && payload.length<=32768)
        val b=body();require(b.keys().asSequence().toSet()==setOf("requestId","draftIndex","inputFingerprint","confirmed","editedDraft"))
        require(UUID.fromString(b.getString("requestId")).toString()==b.getString("requestId") && b.reviewLong("draftIndex",0)<=4 && b.reviewBoolean("confirmed"));b.reviewHash("inputFingerprint")
        require(b.getJSONObject("editedDraft").keys().asSequence().toSet()==setOf("kind","question","answer","options","correctIndex","code","sourceIndex","quote"))
    }
    fun body()=JSONObject(payload)
    fun json()=JSONObject().put("session",session).put("turn",turn).put("video",video).put("segment",segment?:JSONObject.NULL).put("start",start).put("end",end).put("payload",payload).toString()
    override fun toString()="ChatReviewPending[REDACTED]"
    companion object{
        fun read(raw:String):ChatReviewPending{require(raw.length<=40000);val j=JSONObject(raw);return ChatReviewPending(j.reviewLong("session"),j.reviewLong("turn"),j.reviewLong("video"),if(j.isNull("segment"))null else j.reviewLong("segment"),j.reviewLong("start",0),j.reviewLong("end",0),j.getString("payload"))}
        fun create(session:Long,turn:Long,view:ChatReviewDrafts,item:ChatReviewItem,q:String,a:String,options:List<String>,correct:Int?,code:String?):ChatReviewPending{
            require(view.status=="CURRENT" && item.approved==null && view.items.getOrNull(item.index)==item)
            val edited=item.draft.body().put("question",q.trim()).put("answer",a.trim()).put("options",JSONArray(options.map{it.trim()})).put("correctIndex",correct?:JSONObject.NULL).put("code",code?:JSONObject.NULL)
            GenerationCandidate.read(JSONObject(edited.toString()).put("source",item.draft.source.json())).chatCard(view.video!!,view.segment,turn,item.index)
            return ChatReviewPending(session,turn,view.video,view.segment,view.start!!,view.end!!,JSONObject().put("requestId",UUID.randomUUID().toString()).put("draftIndex",item.index).put("inputFingerprint",view.fingerprint!!).put("confirmed",true).put("editedDraft",edited).toString())
        }
    }
}
internal class ChatReviewClient(private val call:suspend(String,String,JSONObject?)->JSONObject){
    suspend fun get(session:Long,turn:Long)=ChatReviewDrafts.read(call("GET",chatReviewPath(session,turn),null),turn)
    suspend fun send(p:ChatReviewPending):StudyCard{
        val j=call("POST",chatReviewPath(p.session,p.turn)+"/approvals",p.body());j.reviewBoolean("reused")
        val detail=j.getJSONObject("detail");require(detail.getString("semanticSupport")=="NOT_ASSESSED")
        val raw=detail.getJSONObject("card");val c=StudyCard.read(raw);val content=raw.getJSONObject("content");val edited=p.body().getJSONObject("editedDraft")
        require(c.videoId==p.video && (p.segment==null || c.segmentId==p.segment) && c.startMs==p.start && c.endMs==p.end && c.origin=="AI_REVIEWED")
        require(content.isNull("generationJobId") && content.reviewLong("chatTurnId")==p.turn && content.reviewLong("generationDraftIndex",0)==p.body().reviewLong("draftIndex",0))
        require(c.kind==edited.getString("kind") && c.question==edited.getString("question") && c.answer==edited.getString("answer") && content.getString("quote")==edited.getString("quote"))
        require(c.options==(0 until edited.getJSONArray("options").length()).map{edited.getJSONArray("options").getString(it)} && c.correctIndex==(if(edited.isNull("correctIndex"))null else edited.getInt("correctIndex")) && c.code==(if(edited.isNull("code"))null else edited.getString("code")))
        return c
    }
}
