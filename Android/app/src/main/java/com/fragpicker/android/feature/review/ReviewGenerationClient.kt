package com.fragpicker.android.feature.review

import com.fragpicker.android.feature.usage.UsageBudget
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal const val GENERATION_PATH="/api/v1/reviews/drafts"
internal const val DRAFT_VERSION="EVIDENCE_REVIEW_DRAFT_V1"
internal fun JSONObject.reviewLong(key:String,min:Long=1):Long=when(val n=get(key)){is Long->n;is Int->n.toLong();else->error("Invalid review integer")}.also{require(it>=min)}
internal fun JSONObject.reviewText(key:String,max:Int):String=(get(key) as String).also{require(it.isNotBlank() && it.codePointCount(0,it.length)<=max && '\u0000' !in it)}
internal fun JSONObject.reviewBoolean(key:String):Boolean=get(key) as Boolean
internal fun JSONObject.reviewHash(key:String)=getString(key).also{require(it.matches(Regex("[a-f0-9]{64}")))}
internal data class GenerationSource(val kind:String,val ordinal:Long,val start:Long,val end:Long,val text:String){
    fun json()=JSONObject().put("sourceKind",kind).put("sourceOrdinal",ordinal).put("startMs",start).put("endMs",end).put("text",text)
    override fun toString()="GenerationSource[REDACTED]"
    companion object{fun read(j:JSONObject)=GenerationSource(j.getString("sourceKind"),j.reviewLong("sourceOrdinal",0),j.reviewLong("startMs",0),j.reviewLong("endMs",0),j.reviewText("text",500)).also{
        require(it.kind in setOf("TRANSCRIPT","OCR") && it.end>=it.start && (it.kind!="OCR" || it.ordinal==it.start && it.start==it.end))
    }}
}
internal data class GenerationPreview(val segment:Long,val video:Long,val input:String,val budget:UsageBudget,val sources:List<GenerationSource>){
    override fun toString()="GenerationPreview[segment=$segment]"
    companion object{fun read(j:JSONObject):GenerationPreview{
        require(j.getString("draftVersion")==DRAFT_VERSION && j.reviewBoolean("confirmationRequired") && j.reviewBoolean("reviewRequired") && j.reviewBoolean("notExhaustive") && j.getString("semanticSupport")=="NOT_ASSESSED")
        require(j.getString("evidenceScope")=="CURRENT_RANGE_FIRST_6_TRANSCRIPT_6_OCR_500_CHARS")
        val a=j.getJSONArray("sources");require(a.length() in 1..12)
        val start=j.reviewLong("startMs",0);val end=j.reviewLong("endMs",0);require(end>start)
        return GenerationPreview(j.reviewLong("segmentId"),j.reviewLong("fragmentId"),j.reviewHash("inputFingerprint"),UsageBudget.read(j.getJSONObject("budget")).also{require("REVIEW_GENERATE" in it.coverage)},(0 until a.length()).map{GenerationSource.read(a.getJSONObject(it))})
    }}
}
internal data class GenerationJob(val id:Long,val segment:Long,val video:Long,val revision:Long,val state:String,val callState:String,val input:String,val price:String,val charges:Boolean,val error:String?){
    val active get()=state in setOf("PENDING","RUNNING","BUDGET_WAIT")
    companion object{fun read(j:JSONObject)=GenerationJob(j.reviewLong("id"),j.reviewLong("segmentId"),j.reviewLong("fragmentId"),j.reviewLong("revision"),j.getString("state"),j.getString("callState"),j.reviewHash("inputFingerprint"),j.reviewHash("pricingFingerprint"),j.reviewBoolean("chargesMayHaveOccurred"),if(j.isNull("errorCode"))null else j.getString("errorCode")).also{
        require(j.getString("version")==DRAFT_VERSION && it.state in setOf("PENDING","RUNNING","BUDGET_WAIT","SUCCEEDED","FAILED","CANCELLED","UNKNOWN") && it.callState in setOf("NOT_STARTED","STARTED","RESPONSE_SAVED"))
        require(it.state!="SUCCEEDED" || it.callState=="RESPONSE_SAVED");require(it.error==null || it.error.matches(Regex("[A-Z_]{1,64}")))
        require(it.charges==(!j.isNull("usageId") || it.callState!="NOT_STARTED"));if(!j.isNull("usageId"))j.reviewLong("usageId")
    }}
}
internal data class GenerationCandidate(val raw:String,val source:GenerationSource){
    override fun toString()="GenerationCandidate[REDACTED]"
    fun body()=JSONObject(raw).also{it.remove("source")}
    fun card(job:GenerationJob,index:Int):StudyCard{
        return previewCard(job.video,job.segment,job.id,null,index)
    }
    fun chatCard(video:Long,segment:Long?,turn:Long,index:Int):StudyCard=previewCard(video,segment?:1,null,turn,index)
    private fun previewCard(video:Long,segment:Long,job:Long?,turn:Long?,index:Int):StudyCard{
        val n=JSONObject(raw);val content=JSONObject().put("options",n.getJSONArray("options")).put("correctIndex",n.get("correctIndex")).put("code",n.get("code"))
            .put("source",source.json()).put("quote",n.getString("quote")).put("generationJobId",job?:JSONObject.NULL).put("chatTurnId",turn?:JSONObject.NULL).put("generationDraftIndex",index).put("protocolVersion",DRAFT_VERSION)
        val end=if(source.end>source.start)source.end else Math.addExact(source.start,1)
        return StudyCard.read(JSONObject().put("id",1).put("fragmentId",video).put("segmentId",segment).put("revision",1).put("startMs",source.start).put("endMs",end)
            .put("question",n.getString("question")).put("answer",n.getString("answer")).put("kind",n.getString("kind")).put("origin","AI_REVIEWED").put("content",content))
    }
    fun edited(job:GenerationJob,index:Int,question:String,answer:String,options:List<String>,correct:Int?,code:String?):String{
        val n=body().put("question",question.trim()).put("answer",answer.trim()).put("options",JSONArray(options.map{it.trim()})).put("correctIndex",correct?:JSONObject.NULL).put("code",code?:JSONObject.NULL)
        val checked=GenerationCandidate(n.put("source",source.json()).toString(),source);checked.card(job,index)
        return checked.body().toString()
    }
    companion object{fun read(j:JSONObject):GenerationCandidate{
        require(j.keys().asSequence().toSet()==setOf("kind","question","answer","options","correctIndex","code","sourceIndex","source","quote"))
        require(j.reviewLong("sourceIndex",0)<=11);val source=GenerationSource.read(j.getJSONObject("source"));require(source.text.contains(j.reviewText("quote",500)))
        return GenerationCandidate(j.toString(),source)
    }}
}
internal data class GenerationDetail(val job:GenerationJob,val evidence:String,val drafts:List<GenerationCandidate>){
    companion object{fun read(j:JSONObject):GenerationDetail{
        val job=GenerationJob.read(j.getJSONObject("job"));val evidence=j.getString("evidenceStatus");require(evidence in setOf("NOT_CHECKED","CURRENT","STALE","INVALID_RESPONSE"))
        if(evidence!="CURRENT"){require(j.isNull("drafts"));return GenerationDetail(job,evidence,emptyList())}
        require(job.state=="SUCCEEDED");val batch=j.getJSONObject("drafts");require(batch.getString("version")==DRAFT_VERSION && batch.reviewBoolean("reviewRequired") && batch.getString("semanticSupport")=="NOT_ASSESSED")
        val a=batch.getJSONArray("items");require(a.length()<=5);val items=(0 until a.length()).map{GenerationCandidate.read(a.getJSONObject(it)).also{c->c.card(job,it)}}
        return GenerationDetail(job,evidence,items)
    }}
}
internal data class GenerationSegment(val id:Long,val note:String)
/** Serialized immutable write intent, journaled BEFORE HTTP. Reads and retries never manufacture a new UUID. */
internal data class GenerationPending(val kind:String,val key:String,val target:Long,val segment:Long,val payload:String){
    init{
        require(UUID.fromString(key).toString()==key && target>0 && segment>0 && payload.length<=32768)
        val j=JSONObject(payload)
        when(kind){
            "SUBMIT"->{require(j.reviewLong("segmentId")==segment && target==segment && j.reviewBoolean("confirmed"));j.reviewHash("inputFingerprint");j.reviewHash("pricingFingerprint")}
            "APPROVE"->{require(j.getString("requestId")==key && j.reviewBoolean("confirmed") && j.reviewLong("draftIndex",0)<=4);j.reviewLong("jobRevision")}
            "CANCEL"->j.reviewLong("expectedRevision")
            else->error("Invalid review pending kind")
        }
    }
    fun body()=JSONObject(payload)
    fun json()=JSONObject().put("kind",kind).put("key",key).put("target",target).put("segment",segment).put("payload",payload).toString()
    override fun toString()="GenerationPending[kind=$kind]"
    companion object{
        fun read(raw:String):GenerationPending{require(raw.length<=40000);val j=JSONObject(raw);return GenerationPending(j.getString("kind"),j.getString("key"),j.reviewLong("target"),j.reviewLong("segment"),j.getString("payload"))}
        fun submit(p:GenerationPreview)=GenerationPending("SUBMIT",UUID.randomUUID().toString(),p.segment,p.segment,JSONObject().put("segmentId",p.segment).put("inputFingerprint",p.input).put("pricingFingerprint",p.budget.quote.fingerprint).put("confirmed",true).toString())
        fun approve(job:GenerationJob,index:Int,edited:String):GenerationPending{
            val key=UUID.randomUUID().toString();return GenerationPending("APPROVE",key,job.id,job.segment,JSONObject().put("requestId",key).put("jobRevision",job.revision).put("draftIndex",index).put("confirmed",true).put("editedDraft",JSONObject(edited)).toString())
        }
        fun cancel(job:GenerationJob)=GenerationPending("CANCEL",UUID.randomUUID().toString(),job.id,job.segment,JSONObject().put("expectedRevision",job.revision).toString())
    }
}
internal class ReviewGenerationClient(private val call:suspend(String,String,JSONObject?,String?)->JSONObject){
    suspend fun segments(before:Long?=null):Pair<List<GenerationSegment>,Long?>{
        val j=call("GET","/api/v1/segments"+(before?.let{"?before=$it"}?:""),null,null);val a=j.getJSONArray("items");require(a.length()<=50)
        val rows=(0 until a.length()).map{a.getJSONObject(it).let{GenerationSegment(it.reviewLong("id"),it.getString("note").also{v->require(v.codePointCount(0,v.length)<=1000)})}}
        require(rows.zipWithNext().all{(a,b)->a.id>b.id} && (before==null || rows.all{it.id<before}))
        val next=if(j.isNull("nextBefore"))null else j.reviewLong("nextBefore");require(next==null || rows.isNotEmpty() && next==rows.last().id);return rows to next
    }
    suspend fun enabled():Boolean{val j=call("GET","$GENERATION_PATH/capabilities",null,null);require(j.getString("draftVersion")==DRAFT_VERSION && j.reviewBoolean("confirmationRequired") && j.reviewBoolean("reviewRequired"));return j.reviewBoolean("enabled")}
    suspend fun preview(segment:Long)=GenerationPreview.read(call("POST","$GENERATION_PATH/preview",JSONObject().put("segmentId",segment),null)).also{require(it.segment==segment)}
    suspend fun page(after:Long=0):Pair<List<GenerationJob>,Long?>{
        val j=call("GET","$GENERATION_PATH/jobs?after=$after&limit=20",null,null);val a=j.getJSONArray("items");require(a.length()<=20)
        val rows=(0 until a.length()).map{GenerationJob.read(a.getJSONObject(it))};require(rows.all{it.id>after} && rows.zipWithNext().all{(a,b)->a.id<b.id})
        val next=if(j.isNull("nextAfter"))null else j.reviewLong("nextAfter");require(next==null || rows.isNotEmpty() && rows.last().id==next);return rows to next
    }
    suspend fun detail(id:Long)=GenerationDetail.read(call("GET","$GENERATION_PATH/jobs/$id",null,null)).also{require(it.job.id==id)}
    suspend fun send(intent:GenerationPending):Long{
        val j=when(intent.kind){"SUBMIT"->call("POST","$GENERATION_PATH/jobs",intent.body(),intent.key);"APPROVE"->call("POST","$GENERATION_PATH/jobs/${intent.target}/cards",intent.body(),null);else->call("POST","$GENERATION_PATH/jobs/${intent.target}/cancel",intent.body(),null)}
        if(intent.kind=="APPROVE"){
            j.reviewBoolean("reused");val card=j.getJSONObject("detail").getJSONObject("card");val parsed=StudyCard.read(card);require(parsed.segmentId==intent.segment && parsed.origin=="AI_REVIEWED")
            val content=card.getJSONObject("content");require(content.reviewLong("generationJobId")==intent.target && content.reviewLong("generationDraftIndex",0)==intent.body().reviewLong("draftIndex",0));return parsed.id
        }
        val job=GenerationJob.read(j);require(job.segment==intent.segment)
        if(intent.kind=="SUBMIT")require(job.input==intent.body().getString("inputFingerprint") && job.price==intent.body().getString("pricingFingerprint")) else require(job.id==intent.target && job.state=="CANCELLED")
        return job.id
    }
}
