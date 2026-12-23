package com.fragpicker.android

import com.fragpicker.android.feature.report.*
import org.json.*

internal object AnalysisFixtures {
    fun preview(status:String="CURRENT",enabled:Boolean=true):JSONObject {
        val current=status=="CURRENT"
        val report=JSONObject().put("version","PERIODIC_REPORT_TOOL_V1").put("status",status).put("jobState","SUCCEEDED").put("period","WEEK").put("startDate","2024-01-01").put("endExclusive","2024-01-08").put("businessZone","Asia/Shanghai").put("reportId",9).put("reportRevision",1).put("scope","RETAINED_RECORDS_AT_READ_TIME_NOT_LIFETIME_TOTALS").put("modelInvoked",false).put("writesPerformed",false).put("verifiedAt",if(current)"2024-01-08T00:00:00Z" else JSONObject.NULL).put("provisional",if(current)false else JSONObject.NULL).put("data",if(current)ReportFixtures.facts() else JSONObject.NULL)
        val policy=JSONObject().put("enabled",false).put("blocked",false).put("dailyCallLimit",0).put("dailyCostLimit",JSONObject.NULL).put("currency","CNY").put("pricingFingerprint","b".repeat(64)).put("revision",0)
        val quote=JSONObject().put("model","device-report-analysis").put("providerEnabled",enabled).put("currency","CNY").put("inputPerMillion","1.00000001").put("outputPerMillion","2").put("perRequestReserve","0.13926401").put("fingerprint","b".repeat(64)).put("priced",true).put("inputTokenCeiling",131072).put("outputTokenCeiling",4096)
        val budget=JSONObject().put("policy",policy).put("currentQuote",quote).put("businessDate","2024-01-08").put("coveredPurposes",JSONArray(listOf("CHAT"))).put("today",JSONObject().put("admitted",0).put("unpriced",0).put("committed","0.00000000").put("currencies",0).put("currency",JSONObject.NULL))
        return JSONObject().put("version",ANALYSIS_VERSION).put("report",report).put("inputFingerprint",if(current)"a".repeat(64) else JSONObject.NULL).put("confirmationRequired",true).put("modelCallsUpperBound",1).put("generationAvailable",current && enabled).put("unavailableReason",if(!current)"REPORT_CHAT_EVIDENCE_UNAVAILABLE" else if(!enabled)"CHAT_DISABLED" else JSONObject.NULL).put("budget",budget)
    }
    fun pending()=AnalysisPending.create(AnalysisPreview.read(preview(),9))
    fun session()=JSONObject().put("sessionId",3).put("replayed",false).put("createdAt","2024-01-08T01:00:00Z").put("updatedAt","2024-01-08T01:00:00Z")
    fun turn(state:String="COMPLETED")=JSONObject().put("turnId",4).put("sessionId",3).put("question",ANALYSIS_QUESTION).put("state",state).put("answer",if(state=="COMPLETED")"## 服务端报告\n本周期保存知识片段 1 条；不是掌握量。" else JSONObject.NULL).put("errorCode",if(state=="FAILED")"REPORT_SOURCE_CHANGED" else JSONObject.NULL).put("createdAt","2024-01-08T01:00:00Z").put("completedAt",if(state=="RUNNING")JSONObject.NULL else "2024-01-08T01:00:01Z").put("contextTruncated",if(state=="COMPLETED")false else JSONObject.NULL).put("modelRounds",if(state=="COMPLETED")1 else JSONObject.NULL).put("toolCalls",if(state=="COMPLETED")1 else JSONObject.NULL).put("cards",JSONArray())
}
internal class AnalysisMemoryJournal:AnalysisJournal {
    var value:AnalysisPending?=null;var previous:AnalysisLast?=null;var corrupt=false;var failWrite=false
    override fun pending():AnalysisPending?{check(!corrupt);return value}
    override fun last(report:Long)=previous?.takeIf{it.request.report==report}
    override fun put(p:AnalysisPending){check(!corrupt && !failWrite);check(value==null || value!!.sameIntent(p));value=p}
    override fun finish(p:AnalysisPending,state:String){check(!failWrite && value==p);previous=AnalysisLast(p,state);value=null}
    override fun discard(report:Long){value=null;previous=null;corrupt=false}
}
