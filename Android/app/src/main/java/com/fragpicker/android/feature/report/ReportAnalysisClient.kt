package com.fragpicker.android.feature.report

import com.fragpicker.android.feature.chat.ChatEvent
import com.fragpicker.android.feature.topic.topicLong
import com.fragpicker.android.feature.usage.UsageBudget
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal const val ANALYSIS_VERSION="REPORT_INTERPRETATION_V1"
internal const val ANALYSIS_QUESTION="请解读我选定的这份成长报告"
private fun JSONObject.n(k:String,min:Long=1)=topicLong(k,min)
private fun JSONObject.b(k:String)=get(k) as Boolean
private fun JSONObject.s(k:String)=get(k) as String
private fun JSONObject.h(k:String)=s(k).also{require(it.matches(Regex("[a-f0-9]{64}")))}
private fun JSONObject.nullableId(k:String)=if(isNull(k))null else n(k)
internal data class AnalysisPreview(val id:Long,val revision:Long,val period:String,val start:LocalDate,val end:LocalDate,val status:String,val fingerprint:String?,val available:Boolean,val reason:String?,val budget:UsageBudget){
    fun matches(p:AnalysisPending)=id==p.report && revision==p.revision && period==p.period && start==p.start && end==p.end && fingerprint==p.input && status=="CURRENT"
    val budgetBlocked get()=budget.policy.enabled && (budget.policy.blocked || budget.admitted>=budget.policy.calls || budget.policy.fingerprint!=budget.quote.fingerprint || budget.policy.cost!=null && (!budget.quote.priced || budget.unpriced>0 || budget.committed+ (budget.quote.reserve?:java.math.BigDecimal.ZERO)>budget.policy.cost))
    override fun toString()="AnalysisPreview[REDACTED]"
    companion object{fun read(j:JSONObject,id:Long):AnalysisPreview{
        require(j.s("version")==ANALYSIS_VERSION && j.b("confirmationRequired") && j.n("modelCallsUpperBound")==1L)
        val r=j.getJSONObject("report");require(r.s("version")=="PERIODIC_REPORT_TOOL_V1" && r.s("businessZone")=="Asia/Shanghai" && r.s("scope")=="RETAINED_RECORDS_AT_READ_TIME_NOT_LIFETIME_TOTALS" && !r.b("modelInvoked") && !r.b("writesPerformed") && r.n("reportId")==id)
        val kind=r.s("period");val start=LocalDate.parse(r.s("startDate"));val end=LocalDate.parse(r.s("endExclusive"));require(reportWindow(kind,start)==(start to end));val status=r.s("status");require(status in setOf("CURRENT","NOT_READY","STALE","INVALID_WINDOW","INVALID_SNAPSHOT"));val state=r.s("jobState");require(state in setOf("PENDING","RUNNING","SUCCEEDED","FAILED","CANCELLED"));require((status=="NOT_READY")== (state!="SUCCEEDED"))
        val input=if(j.isNull("inputFingerprint"))null else j.h("inputFingerprint");require((status=="CURRENT")== (input!=null) && (status=="CURRENT")== !r.isNull("data"))
        if(status=="CURRENT"){Instant.parse(r.s("verifiedAt"));r.b("provisional");val c=r.getJSONObject("data").getJSONObject("counts");for(k in listOf("collectedVideos","savedSegments","reviewEvents"))c.n(k,0)}else require(r.isNull("verifiedAt") && r.isNull("provisional"))
        val b=j.getJSONObject("budget");val policy=b.getJSONObject("policy");policy.b("enabled");policy.b("blocked");policy.n("dailyCallLimit",0);policy.n("revision",0);val quote=b.getJSONObject("currentQuote");quote.b("providerEnabled");quote.b("priced");quote.n("inputTokenCeiling");quote.n("outputTokenCeiling");val today=b.getJSONObject("today");for(k in listOf("admitted","unpriced","currencies"))today.n(k,0)
        val budget=UsageBudget.read(b);require("CHAT" in budget.coverage);val available=j.b("generationAvailable");require(available==(status=="CURRENT" && budget.quote.providerEnabled));val reason=if(j.isNull("unavailableReason"))null else j.s("unavailableReason");require(if(available)reason==null else reason in setOf("REPORT_CHAT_EVIDENCE_UNAVAILABLE","CHAT_DISABLED"))
        return AnalysisPreview(id,r.n("reportRevision"),kind,start,end,status,input,available,reason,budget)
    }}
}
internal data class AnalysisPending(val report:Long,val revision:Long,val period:String,val start:LocalDate,val end:LocalDate,val input:String,val price:String,val key:String,val createKey:String,val session:Long?=null,val turn:Long?=null){
    init{require(report>0 && revision>0 && reportWindow(period,start)==(start to end) && listOf(input,price).all{it.matches(Regex("[a-f0-9]{64}"))});require(UUID.fromString(key).toString()==key && UUID.fromString(createKey).toString()==createKey);require(session==null || session>0);require(turn==null || turn>0 && session!=null)}
    fun confirmation()=JSONObject().put("reportId",report).put("expectedRevision",revision).put("inputFingerprint",input).put("pricingFingerprint",price).put("confirmed",true)
    fun body()=JSONObject().put("message",ANALYSIS_QUESTION).put("report",confirmation())
    fun json()=JSONObject().put("report",report).put("revision",revision).put("period",period).put("start",start.toString()).put("end",end.toString()).put("input",input).put("price",price).put("key",key).put("createKey",createKey).put("session",session?:JSONObject.NULL).put("turn",turn?:JSONObject.NULL).toString()
    fun sameIntent(p:AnalysisPending)=copy(session=null,turn=null)==p.copy(session=null,turn=null)
    override fun toString()="AnalysisPending[REDACTED]"
    companion object{
        fun create(p:AnalysisPreview):AnalysisPending{require(p.available && !p.budgetBlocked);return AnalysisPending(p.id,p.revision,p.period,p.start,p.end,p.fingerprint!!,p.budget.quote.fingerprint,UUID.randomUUID().toString(),UUID.randomUUID().toString())}
        fun read(raw:String):AnalysisPending{require(raw.length<=5000);val j=JSONObject(raw);require(j.keys().asSequence().toSet()==setOf("report","revision","period","start","end","input","price","key","createKey","session","turn"));return AnalysisPending(j.n("report"),j.n("revision"),j.s("period"),LocalDate.parse(j.s("start")),LocalDate.parse(j.s("end")),j.h("input"),j.h("price"),j.s("key"),j.s("createKey"),j.nullableId("session"),j.nullableId("turn"))}
    }
}
internal data class AnalysisTurn(val id:Long,val session:Long,val state:String,val answer:String?,val error:String?){
    val terminal get()=state!="RUNNING"
    override fun toString()="AnalysisTurn[state=$state]"
    companion object{fun read(j:JSONObject,p:AnalysisPending):AnalysisTurn{
        val id=j.n("turnId");val session=j.n("sessionId");require(p.session==session && (p.turn==null || p.turn==id) && j.s("question")==ANALYSIS_QUESTION)
        val state=j.s("state");require(state in setOf("RUNNING","COMPLETED","FAILED"));val created=Instant.parse(j.s("createdAt"));if(state!="RUNNING")require(Instant.parse(j.s("completedAt"))>=created)else require(j.isNull("completedAt"))
        val answer=if(j.isNull("answer"))null else j.s("answer");val error=if(j.isNull("errorCode"))null else j.s("errorCode").also{require(it.matches(Regex("[A-Z_]{1,64}")))};require(j.getJSONArray("cards").length()==0)
        if(state=="COMPLETED"){require(!answer.isNullOrBlank() && answer.length<=24000 && error==null && j.n("modelRounds")==1L && j.n("toolCalls")==1L);j.b("contextTruncated")}else require(answer==null && j.isNull("modelRounds") && j.isNull("toolCalls") && j.isNull("contextTruncated"))
        require((state=="FAILED")== (error!=null));return AnalysisTurn(id,session,state,answer,error)
    }}
}
internal class ReportAnalysisClient(private val call:suspend(String,String,JSONObject?,String?)->JSONObject,private val events:(Long,String,JSONObject)->Flow<ChatEvent>){
    suspend fun preview(id:Long):AnalysisPreview{require(id>0);return AnalysisPreview.read(call("GET","/api/v1/reports/$id/interpretation-preview",null,null),id)}
    suspend fun session(p:AnalysisPending):Long{require(p.session==null);val j=call("POST","/api/v1/chat/sessions",JSONObject().put("title","成长报告解读"),p.createKey);j.b("replayed");Instant.parse(j.s("createdAt"));Instant.parse(j.s("updatedAt"));return j.n("sessionId")}
    fun stream(p:AnalysisPending):Flow<ChatEvent>{require(p.session!=null && p.turn==null);return events(p.session,p.key,p.body())}
    suspend fun read(p:AnalysisPending):AnalysisTurn{require(p.session!=null && p.turn!=null);return AnalysisTurn.read(call("GET","/api/v1/chat/sessions/${p.session}/messages/${p.turn}",null,null),p)}
}
