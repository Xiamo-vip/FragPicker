package com.fragpicker.android.feature.review

import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.usage.UsageBudget
import org.json.JSONObject
import java.time.LocalDateTime
import java.util.UUID

internal const val FEYNMAN_PATH="/api/v1/reviews/feynman"
internal const val FEYNMAN_VERSION="EVIDENCE_FEYNMAN_V1"
internal const val FEYNMAN_SCOPE="CURRENT_RANGE_FIRST_6_TRANSCRIPT_6_OCR_500_CHARS"
internal fun feynmanText(s:String,max:Int=4000,trimmed:Boolean=false):String{
    require(s.isNotBlank() && s.codePointCount(0,s.length)<=max && (!trimmed || s==s.trim()))
    var i=0;while(i<s.length){val c=s[i];require(!Character.isISOControl(c) || c=='\n' || c=='\r' || c=='\t')
        if(Character.isHighSurrogate(c)){i++;require(i<s.length && Character.isLowSurrogate(s[i]))}else require(!Character.isLowSurrogate(c));i++}
    return s
}
private fun JSONObject.ft(key:String,max:Int,trimmed:Boolean=false)=feynmanText(get(key) as String,max,trimmed)
private fun JSONObject.fh(key:String)=(get(key) as String).also{require(it.matches(Regex("[a-f0-9]{64}")))}
internal data class FeynmanPreview(val segment:Long,val video:Long,val input:String,val sources:List<GenerationSource>,val budget:UsageBudget,val available:Boolean,val explanation:String){
    override fun toString()="FeynmanPreview[segment=$segment]"
    companion object{fun read(j:JSONObject,text:String):FeynmanPreview{
        feynmanText(text);require(j.get("version")==FEYNMAN_VERSION && j.get("evidenceScope")==FEYNMAN_SCOPE && j.get("evidenceValidation")=="NOT_ASSESSED")
        require(j.reviewBoolean("notExhaustive") && j.reviewBoolean("confirmationRequired") && j.reviewBoolean("reviewRequired") && j.reviewLong("learnerCodePoints")==text.codePointCount(0,text.length).toLong())
        j.reviewLong("segmentRevision");val start=j.reviewLong("startMs",0);val end=j.reviewLong("endMs",0);require(end>start)
        val a=j.getJSONArray("sources");require(a.length() in 1..12);val seen=mutableSetOf<String>()
        val sources=(0 until a.length()).map{val n=a.getJSONObject(it);n.fh("sourceHash");n.reviewBoolean("truncated");val s=GenerationSource.read(n);feynmanText(s.text,500)
            require(seen.add("${s.kind}:${s.ordinal}"));require(if(s.kind=="OCR")s.start>=start && s.start<end else s.start<end && (s.end>start || s.end==s.start && s.start>=start));s}
        val budget=UsageBudget.read(j.getJSONObject("budget"));require("FEYNMAN_FEEDBACK" in budget.coverage);val available=j.reviewBoolean("generationAvailable")
        require(if(available)j.isNull("unavailableReason") && budget.quote.providerEnabled else j.get("unavailableReason") in setOf("FEYNMAN_GENERATION_DISABLED","FEYNMAN_PROVIDER_DISABLED"))
        return FeynmanPreview(j.reviewLong("segmentId"),j.reviewLong("fragmentId"),j.fh("inputFingerprint"),sources,budget,available,text)
    }}
}
internal data class FeynmanJob(val id:Long,val segment:Long,val video:Long,val revision:Long,val state:String,val callState:String,val input:String,val price:String,val charges:Boolean,val error:String?){
    val active get()=state in setOf("PENDING","RUNNING","BUDGET_WAIT")
    companion object{fun read(j:JSONObject):FeynmanJob{
        require(j.get("version")==FEYNMAN_VERSION);val state=j.get("state") as String;val call=j.get("callState") as String
        require(state in setOf("PENDING","RUNNING","BUDGET_WAIT","SUCCEEDED","FAILED","CANCELLED","UNKNOWN") && call in setOf("NOT_STARTED","STARTED","RESPONSE_SAVED"));require(state!="SUCCEEDED" || call=="RESPONSE_SAVED")
        val charges=j.reviewBoolean("chargesMayHaveOccurred");require(j.has("usageId") && charges==(!j.isNull("usageId") || call!="NOT_STARTED"));if(!j.isNull("usageId"))j.reviewLong("usageId")
        val error=if(j.isNull("errorCode"))null else (j.get("errorCode") as String).also{require(it.matches(Regex("[A-Z_]{1,64}")))}
        val created=LocalDateTime.parse(j.getString("createdAt"));require(LocalDateTime.parse(j.getString("updatedAt"))>=created);LocalDateTime.parse(j.getString("dueAt"))
        return FeynmanJob(j.reviewLong("id"),j.reviewLong("segmentId"),j.reviewLong("fragmentId"),j.reviewLong("revision"),state,call,j.fh("inputFingerprint"),j.fh("pricingFingerprint"),charges,error)
    }}
}
internal data class FeynmanItem(val source:GenerationSource,val quote:String,val learnerQuote:String?,val feedback:String){
    override fun toString()="FeynmanItem[REDACTED]"
    fun destination(video:Long)=VideoDestination(video,source.start,if(source.end>source.start)source.end else null)
}
internal data class FeynmanResult(val status:String,val covered:List<FeynmanItem>,val missing:List<FeynmanItem>,val checking:List<FeynmanItem>,val suggestion:String){
    override fun toString()="FeynmanResult[status=$status]"
    companion object{fun read(j:JSONObject,text:String):FeynmanResult{
        require(j.keys().asSequence().toSet()==setOf("version","status","covered","missing","needsChecking","evidenceValidation","reviewRequired","nextReviewSuggestion","scheduleChanged"))
        require(j.get("version")==FEYNMAN_VERSION && j.get("evidenceValidation")=="LITERAL_QUOTES_ONLY" && j.reviewBoolean("reviewRequired") && !j.reviewBoolean("scheduleChanged"))
        val seen=mutableSetOf<String>();val sources=mutableMapOf<Long,GenerationSource>()
        fun items(key:String):List<FeynmanItem>{val a=j.getJSONArray(key);require(a.length()<=5);return (0 until a.length()).map{val n=a.getJSONObject(it)
            require(n.keys().asSequence().toSet()==setOf("sourceIndex","source","quote","learnerQuote","feedback"));val index=n.reviewLong("sourceIndex",0);require(index<=11)
            val source=GenerationSource.read(n.getJSONObject("source"));feynmanText(source.text,500);require(sources[index]==null || sources[index]==source);sources[index]=source
            val quote=n.ft("quote",500,true);require(source.text.contains(quote) && seen.add("$index:$quote"))
            val learner=if(key=="missing"){require(n.isNull("learnerQuote"));null}else n.ft("learnerQuote",1000,true).also{require(text.contains(it))}
            FeynmanItem(source,quote,learner,n.ft("feedback",600,true))}}
        val covered=items("covered");val missing=items("missing");val checking=items("needsChecking");val total=covered.size+missing.size+checking.size;require(total<=12)
        val status=j.get("status") as String;require(status==if(total==0)"INSUFFICIENT_FOR_FEEDBACK" else "MODEL_SUGGESTION")
        val suggestion=j.get("nextReviewSuggestion") as String;require(suggestion==if(total==0)"REVIEW_SOURCE_MANUALLY" else if(missing.isEmpty() && checking.isEmpty())"FOLLOW_EXISTING_SCHEDULE" else "REVISIT_SOURCE")
        return FeynmanResult(status,covered,missing,checking,suggestion)
    }}
}
internal data class FeynmanDetail(val job:FeynmanJob,val evidence:String,val explanation:String?,val feedback:FeynmanResult?){
    override fun toString()="FeynmanDetail[id=${job.id}]"
    companion object{fun read(j:JSONObject):FeynmanDetail{
        val job=FeynmanJob.read(j.getJSONObject("job"));val evidence=j.get("evidenceStatus") as String;require(evidence in setOf("NOT_CHECKED","CURRENT","STALE","INVALID_RESPONSE","INVALID_SNAPSHOT"))
        val text=if(j.isNull("learnerText"))null else j.ft("learnerText",4000);require((evidence=="INVALID_SNAPSHOT")== (text==null))
        if(evidence!="CURRENT"){require(j.isNull("feedback"));return FeynmanDetail(job,evidence,text,null)}
        require(job.state=="SUCCEEDED");return FeynmanDetail(job,evidence,text,FeynmanResult.read(j.getJSONObject("feedback"),text!!))
    }}
}
/** Immutable exact request saved before network; never manufacture a new operation ID on retry. */
internal data class FeynmanPending(val kind:String,val key:String,val target:Long,val segment:Long,val video:Long,val payload:String){
    init{
        require(UUID.fromString(key).toString()==key && target>0 && segment>0 && video>0 && payload.length<=32768);val j=JSONObject(payload)
        when(kind){
            "SUBMIT"->{require(j.keys().asSequence().toSet()==setOf("segmentId","learnerText","inputFingerprint","pricingFingerprint","confirmed"));require(target==segment && j.reviewLong("segmentId")==segment && j.reviewBoolean("confirmed"));j.ft("learnerText",4000);j.fh("inputFingerprint");j.fh("pricingFingerprint")}
            "CANCEL"->{require(j.keys().asSequence().toSet()==setOf("expectedRevision"));j.reviewLong("expectedRevision")}
            else->error("Invalid Feynman intent")
        }
    }
    override fun toString()="FeynmanPending[kind=$kind]"
    fun body()=JSONObject(payload)
    fun json()=JSONObject().put("kind",kind).put("key",key).put("target",target).put("segment",segment).put("video",video).put("payload",payload).toString()
    companion object{
        fun read(raw:String):FeynmanPending{require(raw.length<=40000);val j=JSONObject(raw);return FeynmanPending(j.getString("kind"),j.getString("key"),j.reviewLong("target"),j.reviewLong("segment"),j.reviewLong("video"),j.getString("payload"))}
        fun submit(p:FeynmanPreview):FeynmanPending{require(p.available);return FeynmanPending("SUBMIT",UUID.randomUUID().toString(),p.segment,p.segment,p.video,JSONObject().put("segmentId",p.segment).put("learnerText",p.explanation).put("inputFingerprint",p.input).put("pricingFingerprint",p.budget.quote.fingerprint).put("confirmed",true).toString())}
        fun cancel(j:FeynmanJob)=FeynmanPending("CANCEL",UUID.randomUUID().toString(),j.id,j.segment,j.video,JSONObject().put("expectedRevision",j.revision).toString())
    }
}
internal class FeynmanClient(private val call:suspend(String,String,JSONObject?,String?)->JSONObject){
    private val shared=ReviewGenerationClient(call)
    suspend fun segments(before:Long?=null)=shared.segments(before)
    suspend fun enabled():Boolean{val j=call("GET","$FEYNMAN_PATH/capabilities",null,null);require(j.get("version")==FEYNMAN_VERSION && j.get("evidenceScope")==FEYNMAN_SCOPE && j.reviewBoolean("confirmationRequired") && j.reviewBoolean("reviewRequired"));return j.reviewBoolean("enabled")}
    suspend fun preview(segment:Long,text:String)=FeynmanPreview.read(call("POST","$FEYNMAN_PATH/preview",JSONObject().put("segmentId",segment).put("learnerText",feynmanText(text)),null),text).also{require(it.segment==segment)}
    suspend fun page(after:Long=0):Pair<List<FeynmanJob>,Long?>{
        val j=call("GET","$FEYNMAN_PATH/jobs?after=$after&limit=20",null,null);val a=j.getJSONArray("items");require(a.length()<=20);val rows=(0 until a.length()).map{FeynmanJob.read(a.getJSONObject(it))}
        require(rows.all{it.id>after} && rows.zipWithNext().all{(a,b)->a.id<b.id});val next=if(j.isNull("nextAfter"))null else j.reviewLong("nextAfter");require(next==null || rows.isNotEmpty() && rows.last().id==next);return rows to next
    }
    suspend fun detail(id:Long)=FeynmanDetail.read(call("GET","$FEYNMAN_PATH/jobs/$id",null,null)).also{require(it.job.id==id)}
    suspend fun send(p:FeynmanPending):FeynmanJob{
        val row=FeynmanJob.read(call("POST",if(p.kind=="SUBMIT")"$FEYNMAN_PATH/jobs" else "$FEYNMAN_PATH/jobs/${p.target}/cancel",p.body(),if(p.kind=="SUBMIT")p.key else null))
        require(row.segment==p.segment && row.video==p.video)
        if(p.kind=="SUBMIT")require(row.input==p.body().getString("inputFingerprint") && row.price==p.body().getString("pricingFingerprint")) else require(row.id==p.target && row.state=="CANCELLED")
        return row
    }
}
