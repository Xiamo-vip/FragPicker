package com.fragpicker.android.feature.action

import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.review.GenerationSource
import com.fragpicker.android.feature.review.ReviewGenerationClient
import com.fragpicker.android.feature.topic.topicText
import com.fragpicker.android.feature.usage.UsageBudget
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

internal const val ACTION_AI="/api/v1/actions/ai"
internal const val ACTION_AI_VERSION="ACTION_MODEL_DRAFTS_V1"
internal const val ACTION_AI_SCOPE="MAX_3_TRANSCRIPT_3_OCR_500_CHARS_NOT_EXHAUSTIVE"
private fun JSONObject.n(k:String,min:Long=1):Long=when(val v=get(k)){is Int->v.toLong();is Long->v;else->error("Invalid action AI integer")}.also{require(it>=min)}
private fun JSONObject.b(k:String)=get(k) as Boolean
private fun JSONObject.h(k:String)=(get(k) as String).also{require(it.matches(Regex("[a-f0-9]{64}")))}
private fun JSONObject.t(k:String,max:Int,required:Boolean=false)=(get(k) as String).also{require(it.codePointCount(0,it.length)<=max);topicText(it,max,required)}
private fun JSONObject.rows(k:String,max:Int):List<JSONObject>{val a=getJSONArray(k);require(a.length()<=max);return (0 until a.length()).map{a.getJSONObject(it)}}
internal fun actionAiGoal(s:String)=topicText(s,1000,false)
internal fun actionAiDate(s:String)=s.trim().takeIf{it.isNotEmpty()}?.let{LocalDate.parse(it).also{d->require(d.year in 1000..9999)}}
private fun nullable(v:Any?)=v?:JSONObject.NULL
private fun meaningful(s:String)=s.codePoints().anyMatch{!Character.isWhitespace(it) && !Character.isSpaceChar(it) && Character.getType(it)!=Character.FORMAT.toInt()}
private fun source(j:JSONObject):GenerationSource{
    val s=GenerationSource.read(j);require(s.text.codePointCount(0,s.text.length)<=500);topicText(s.text,500,false);require(meaningful(s.text));return s
}
internal data class ActionAiPreview(val segment:Long,val video:Long,val revision:Long,val start:Long,val end:Long,val goal:String,val input:String,val sourceHash:String,val sources:List<ActionEvidence>,val excluded:Long,val budget:UsageBudget,val available:Boolean){
    override fun toString()="ActionAiPreview[segment=$segment]"
    companion object{fun read(j:JSONObject,goal:String):ActionAiPreview{
        require(j.get("version")==ACTION_AI_VERSION && j.get("evidenceScope")==ACTION_AI_SCOPE && j.get("evidenceValidation")=="NOT_ASSESSED")
        require(j.b("notExhaustive") && j.b("confirmationRequired") && j.b("reviewRequired"));val actual=j.t("goal",1000);require(actual==actionAiGoal(goal))
        val start=j.n("startMs",0);val end=j.n("endMs",0);require(end>start);val seen=mutableSetOf<String>()
        val sources=j.rows("sources",6).map{n->val s=source(n);require(seen.add("${s.kind}:${s.ordinal}"));require(if(s.kind=="OCR")s.start>=start && s.start<end else s.start<end && (s.end>start || s.end==s.start && s.start>=start));ActionEvidence(s.kind,s.ordinal,s.start,s.end,s.text,n.h("sourceHash"),n.b("truncated"))};require(sources.isNotEmpty() && sources.groupingBy{it.kind}.eachCount().values.all{it<=3})
        val budgetJson=j.getJSONObject("budget");budgetJson.getJSONObject("policy").let{it.b("enabled");it.b("blocked");require(it.n("dailyCallLimit",0)<=1000000);it.n("revision",0)};budgetJson.getJSONObject("currentQuote").let{it.b("priced");it.b("providerEnabled")}
        val budget=UsageBudget.read(budgetJson);require("ACTION_GENERATE" in budget.coverage);val available=j.b("generationAvailable");require(if(available)j.isNull("unavailableReason") && budget.quote.providerEnabled else j.get("unavailableReason") in setOf("ACTION_AI_DISABLED","ACTION_AI_PROVIDER_DISABLED"))
        return ActionAiPreview(j.n("segmentId"),j.n("fragmentId"),j.n("segmentRevision"),start,end,actual,j.h("inputFingerprint"),j.h("sourceFingerprint"),sources,j.n("invalidExcluded",0),budget,available)
    }}
}
internal data class ActionAiJob(val id:Long,val segment:Long,val video:Long,val revision:Long,val state:String,val callState:String,val input:String,val price:String,val charges:Boolean,val error:String?){
    val active get()=state in setOf("PENDING","RUNNING","BUDGET_WAIT")
    companion object{fun read(j:JSONObject):ActionAiJob{
        require(j.get("version")==ACTION_AI_VERSION);val state=j.get("state") as String;val call=j.get("callState") as String
        require(state in setOf("PENDING","RUNNING","BUDGET_WAIT","SUCCEEDED","FAILED","CANCELLED","UNKNOWN") && call in setOf("NOT_STARTED","STARTED","RESPONSE_SAVED") && (state!="SUCCEEDED" || call=="RESPONSE_SAVED"))
        val charges=j.b("chargesMayHaveOccurred");require(j.has("usageId") && charges==(!j.isNull("usageId") || call!="NOT_STARTED"));if(!j.isNull("usageId"))j.n("usageId")
        val error=if(j.isNull("errorCode"))null else (j.get("errorCode") as String).also{require(it.matches(Regex("[A-Z_]{1,64}")))}
        val created=LocalDateTime.parse(j.getString("createdAt"));require(LocalDateTime.parse(j.getString("updatedAt"))>=created);LocalDateTime.parse(j.getString("dueAt"));if(!j.isNull("model"))j.t("model",128,true)
        return ActionAiJob(j.n("id"),j.n("segmentId"),j.n("fragmentId"),j.n("revision"),state,call,j.h("inputFingerprint"),j.h("pricingFingerprint"),charges,error)
    }}
}
internal data class ActionAiCandidate(val index:Int,val title:String,val description:String,val conditions:List<String>,val sourceIndex:Int,val source:GenerationSource,val quote:String){
    fun destination(video:Long)=VideoDestination(video,source.start,source.end.takeIf{it>source.start})
    fun defaultDescription()=(if(conditions.isEmpty())"" else "适用条件（模型提议，需核对）：\n- "+conditions.joinToString("\n- ")+"\n\n")+"实践步骤（待核对）：\n"+description
    override fun toString()="ActionAiCandidate[index=$index]"
}
internal data class ActionAiDetail(val job:ActionAiJob,val evidence:String,val goal:String?,val candidates:List<ActionAiCandidate>){
    override fun toString()="ActionAiDetail[id=${job.id}]"
    companion object{fun read(j:JSONObject):ActionAiDetail{
        val job=ActionAiJob.read(j.getJSONObject("job"));val evidence=j.get("evidenceStatus") as String;require(evidence in setOf("NOT_CHECKED","CURRENT","STALE","INVALID_RESPONSE","INVALID_SNAPSHOT"))
        val goal=if(j.isNull("goal"))null else j.t("goal",1000).also{require(it==actionAiGoal(it))};require((evidence=="INVALID_SNAPSHOT")== (goal==null))
        if(evidence!="CURRENT"){require(j.isNull("drafts"));return ActionAiDetail(job,evidence,goal,emptyList())}
        require(job.state=="SUCCEEDED");val batch=j.getJSONObject("drafts");require(batch.keys().asSequence().toSet()==setOf("version","status","items","evidenceValidation","semanticSupport","reviewRequired","persisted","notExhaustive"))
        require(batch.get("version")==ACTION_AI_VERSION && batch.get("evidenceValidation")=="FULL_WINDOW_LITERAL_MATCH_ONLY" && batch.get("semanticSupport")=="NOT_ASSESSED" && batch.b("reviewRequired") && !batch.b("persisted") && batch.b("notExhaustive"))
        val sources=mutableMapOf<Int,GenerationSource>();val keys=mutableMapOf<String,Int>();val seen=mutableSetOf<String>()
        val items=batch.rows("items",5).mapIndexed{i,c->
            require(c.keys().asSequence().toSet()==setOf("index","title","description","conditions","sourceIndex","source","quote") && c.n("index",0)==i.toLong());val index=c.n("sourceIndex",0).also{require(it<=5)}.toInt();val s=source(c.getJSONObject("source"));require(sources[index]==null || sources[index]==s);sources[index]=s
            val key="${s.kind}:${s.ordinal}";require(keys[key]==null || keys[key]==index);keys[key]=index
            val quote=c.t("quote",500);require(quote==s.text);val title=c.t("title",200,true).also{require(it==it.trim())};val description=c.t("description",1000).also{require(meaningful(it))}
            val a=c.getJSONArray("conditions");require(a.length()<=5);val conditions=(0 until a.length()).map{n->(a.get(n) as String).also{v->require(v.codePointCount(0,v.length)<=150);topicText(v,150,false);require(meaningful(v))}}
            require(seen.add("$index:$title:$description"));ActionAiCandidate(i,title,description,conditions,index,s,quote)
        };require(sources.values.groupingBy{it.kind}.eachCount().values.all{it<=3});require(batch.get("status")==if(items.isEmpty())"NO_ACTION_SUGGESTION" else "DRAFT_ONLY")
        return ActionAiDetail(job,evidence,goal,items)
    }}
}
/** Exact immutable user-confirmed operation. Journaled before HTTP; never regenerated on retry. */
internal data class ActionAiPending(val kind:String,val key:String,val target:Long,val segment:Long,val video:Long,val payload:String){
    init{
        require(UUID.fromString(key).toString()==key && target>0 && segment>0 && video>0 && payload.length<=20000);val b=body()
        when(kind){
            "SUBMIT"->{require(target==segment && b.keys().asSequence().toSet()==setOf("segmentId","goal","inputFingerprint","pricingFingerprint","confirmed") && b.n("segmentId")==segment && b.b("confirmed"));require(b.t("goal",1000)==actionAiGoal(b.getString("goal")));b.h("inputFingerprint");b.h("pricingFingerprint")}
            "APPROVE"->{require(b.keys().asSequence().toSet()==setOf("requestKey","jobRevision","candidateIndex","editedTitle","editedDescription","dueDate","confirmed") && b.get("requestKey")==key && b.b("confirmed") && b.n("candidateIndex",0)<=4);b.n("jobRevision");b.t("editedTitle",200,true);b.t("editedDescription",2000);if(!b.isNull("dueDate"))require(actionAiDate(b.get("dueDate") as String)!=null)}
            "CANCEL"->{require(b.keys().asSequence().toSet()==setOf("expectedRevision"));b.n("expectedRevision")}
            else->error("Invalid model action operation")
        }
    }
    override fun toString()="ActionAiPending[kind=$kind]"
    fun body()=JSONObject(payload)
    fun json()=JSONObject().put("kind",kind).put("key",key).put("target",target).put("segment",segment).put("video",video).put("payload",payload).toString()
    companion object{
        fun read(raw:String):ActionAiPending{require(raw.length<=40000);val j=JSONObject(raw);require(j.keys().asSequence().toSet()==setOf("kind","key","target","segment","video","payload"));return ActionAiPending(j.getString("kind"),j.getString("key"),j.n("target"),j.n("segment"),j.n("video"),j.getString("payload"))}
        fun submit(p:ActionAiPreview):ActionAiPending{require(p.available);return ActionAiPending("SUBMIT",UUID.randomUUID().toString(),p.segment,p.segment,p.video,JSONObject().put("segmentId",p.segment).put("goal",p.goal).put("inputFingerprint",p.input).put("pricingFingerprint",p.budget.quote.fingerprint).put("confirmed",true).toString())}
        fun approve(d:ActionAiDetail,index:Int,title:String,description:String,due:String):ActionAiPending{require(d.evidence=="CURRENT" && index in d.candidates.indices);val key=UUID.randomUUID().toString();return ActionAiPending("APPROVE",key,d.job.id,d.job.segment,d.job.video,JSONObject().put("requestKey",key).put("jobRevision",d.job.revision).put("candidateIndex",index).put("editedTitle",topicText(title,200,true)).put("editedDescription",topicText(description,2000,false)).put("dueDate",nullable(actionAiDate(due)?.toString())).put("confirmed",true).toString())}
        fun cancel(j:ActionAiJob)=ActionAiPending("CANCEL",UUID.randomUUID().toString(),j.id,j.segment,j.video,JSONObject().put("expectedRevision",j.revision).toString())
    }
}
internal data class ActionAiSent(val job:ActionAiJob?,val task:PracticeDetail?)
internal class ActionAiClient(private val call:suspend(String,String,JSONObject?,String?)->JSONObject){
    suspend fun segments(before:Long?=null)=ReviewGenerationClient(call).segments(before)
    suspend fun enabled():Boolean{val j=call("GET","$ACTION_AI/capabilities",null,null);require(j.get("version")==ACTION_AI_VERSION && j.get("evidenceScope")==ACTION_AI_SCOPE && j.b("confirmationRequired") && j.b("reviewRequired"));return j.b("enabled")}
    suspend fun preview(segment:Long,goal:String):ActionAiPreview{require(segment>0);val normalized=actionAiGoal(goal);return ActionAiPreview.read(call("POST","$ACTION_AI/preview",JSONObject().put("segmentId",segment).put("goal",normalized),null),normalized).also{require(it.segment==segment)}}
    suspend fun page(after:Long=0):Pair<List<ActionAiJob>,Long?>{require(after>=0);val j=call("GET","$ACTION_AI/jobs?after=$after&limit=20",null,null);val rows=j.rows("items",20).map(ActionAiJob::read);require(rows.all{it.id>after} && rows.zipWithNext().all{(a,b)->a.id<b.id});val next=if(j.isNull("nextAfter"))null else j.n("nextAfter");require(next==null || rows.isNotEmpty() && next==rows.last().id);return rows to next}
    suspend fun detail(id:Long):ActionAiDetail{require(id>0);return ActionAiDetail.read(call("GET","$ACTION_AI/jobs/$id",null,null)).also{require(it.job.id==id)}}
    suspend fun send(p:ActionAiPending):ActionAiSent{
        val b=p.body();val path=when(p.kind){"SUBMIT"->"$ACTION_AI/jobs";"APPROVE"->"$ACTION_AI/jobs/${p.target}/actions";else->"$ACTION_AI/jobs/${p.target}/cancel"}
        val j=call("POST",path,b,if(p.kind=="SUBMIT")p.key else null)
        if(p.kind=="APPROVE"){
            val reused=j.b("reused");val d=PracticeDetail.read(j.getJSONObject("detail"));val t=d.task;require(t.video==p.video && t.segment==p.segment && t.origin=="USER_REVIEWED_MODEL");val raw=j.getJSONObject("detail").getJSONObject("action");require(raw.n("suggestionIndex",0)==b.n("candidateIndex",0))
            if(!reused)require(t.status=="OPEN" && t.revision==1L && d.source!=null && t.title==b.getString("editedTitle") && t.description==b.getString("editedDescription") && t.due?.toString()==(if(b.isNull("dueDate"))null else b.getString("dueDate")))
            return ActionAiSent(null,d)
        }
        val job=ActionAiJob.read(j);require(job.video==p.video && job.segment==p.segment)
        if(p.kind=="SUBMIT")require(job.input==b.getString("inputFingerprint") && job.price==b.getString("pricingFingerprint"))else require(job.id==p.target && job.state=="CANCELLED")
        return ActionAiSent(job,null)
    }
}
