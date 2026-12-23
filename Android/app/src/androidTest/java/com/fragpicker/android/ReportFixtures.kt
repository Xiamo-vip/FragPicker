package com.fragpicker.android

import com.fragpicker.android.feature.report.*
import org.json.*
import java.time.LocalDate

internal object ReportFixtures {
    fun meta(rev:Long=1,state:String="SUCCEEDED",id:Long=9,kind:String="WEEK"):JSONObject {
        val w=reportWindow(kind,LocalDate.of(2024,1,1));return JSONObject().put("id",id).put("period",kind).put("startDate",w.first.toString()).put("endExclusive",w.second.toString()).put("creationOrigin","USER").put("version",REPORT_VERSION).put("state",state).put("revision",rev).put("attempts",if(state=="PENDING")0 else 1).put("dueAt","2024-01-08T00:00:00Z").put("observedAt",if(state=="SUCCEEDED")"2024-01-08T00:00:00Z" else JSONObject.NULL).put("builtAt",if(state=="SUCCEEDED")"2024-01-08T00:00:01Z" else JSONObject.NULL).put("errorCode",JSONObject.NULL).put("createdAt","2024-01-08T00:00:00Z").put("updatedAt","2024-01-08T00:00:01Z")
    }
    fun caps(enabled:Boolean=true)=JSONObject().put("version",REPORT_VERSION).put("mode","FACTS_ONLY_NO_MODEL").put("workerEnabled",enabled).put("modelInvoked",false).put("confirmationRequired",true).put("maxPending",12).put("businessZone","Asia/Shanghai")
    fun lookup(row:JSONObject?=null,kind:String="WEEK"):JSONObject{val w=reportWindow(kind,LocalDate.of(2024,1,1));return JSONObject().put("period",kind).put("startDate",w.first.toString()).put("endExclusive",w.second.toString()).put("expectedRevision",row?.getLong("revision")?:0).put("report",row?:JSONObject.NULL)}
    fun page(vararg rows:JSONObject,next:Long?=null)=JSONObject().put("items",JSONArray(rows.toList())).put("nextBefore",next?:JSONObject.NULL)
    fun ratio(n:Long,d:Long,meaning:String)=JSONObject().put("numerator",n).put("denominator",d).put("percent",if(d==0L)JSONObject.NULL else java.math.BigDecimal.valueOf(n).multiply(java.math.BigDecimal.valueOf(100)).divide(java.math.BigDecimal.valueOf(d),4,java.math.RoundingMode.HALF_UP)).put("interpretation",meaning)
    fun facts():JSONObject{
        val c=JSONObject();mapOf("collectedVideos" to 1,"savedSegments" to 1,"submissionRequests" to 2,"duplicateResourceRequests" to 1,"reviewEvents" to 2,"reviewedCards" to 1,"reviewedVideos" to 1,"practiceCompletions" to 1,"practiceReopens" to 1,"practicedActions" to 1,"activeLearningDays" to 1,"longestLearningStreakDays" to 1).forEach{(k,v)->c.put(k,v)};c.put("ratings",JSONObject().put("again",0).put("hard",0).put("good",2).put("easy",0))
        val days=JSONArray();repeat(7){i->val first=i==0;days.put(JSONObject().put("date",LocalDate.of(2024,1,1).plusDays(i.toLong()).toString()).put("collections",if(first)1 else 0).put("savedSegments",if(first)1 else 0).put("reviewEvents",if(first)2 else 0).put("practiceCompletions",if(first)1 else 0).put("practiceReopens",if(first)1 else 0).put("learningActivity",first))}
        return JSONObject().put("version","GROWTH_FACTS_V1").put("period","WEEK").put("startDate","2024-01-01").put("endExclusive","2024-01-08").put("businessZone","Asia/Shanghai").put("observedAt","2024-01-08T00:00:00Z").put("provisional",false).put("scope","RETAINED_RECORDS_AT_READ_TIME_NOT_LIFETIME_TOTALS").put("counts",c).put("collectedReviewCohort",ratio(1,1,"PERIOD_COLLECTIONS_WITH_FSRS_REVIEW_IN_SAME_PERIOD_NOT_VIEWS")).put("duplicateResourceSubmissions",ratio(1,2,"DUPLICATE_RESOURCE_SUBMISSIONS_NOT_SEMANTIC_KNOWLEDGE_DUPLICATION")).put("days",days).put("mostReviewedVideos",JSONArray().put(JSONObject().put("fragmentId",3).put("reviewEvents",2).put("reviewedCards",1).put("lastReviewedAt","2024-01-01T02:00:00Z"))).put("unavailable",JSONArray().put(JSONObject().put("metric","WATCH_DURATION_MS").put("reason","NO_VERIFIED_PLAYBACK_INTERVAL_LEDGER")))
    }
    fun detail(rev:Long=1,state:String="SUCCEEDED",status:String=if(state=="SUCCEEDED")"CURRENT" else "NOT_READY")=JSONObject().put("report",meta(rev,state)).put("evidenceStatus",status).put("verifiedAt",if(status in setOf("CURRENT","STALE"))"2024-01-08T00:00:00Z" else JSONObject.NULL).put("facts",if(status=="CURRENT")facts() else JSONObject.NULL).put("interpretation","FACTS_ONLY_NO_MODEL;CLIENT_REVIEW_TIME_AND_SELF_REPORTED_PRACTICE_NOT_WATCH_TIME_OR_MASTERY;VERIFIED_AGAINST_CURRENT_RETAINED_RECORDS")
}
internal class ReportMemoryJournal:ReportJournal {
    var value:ReportPending?=null;var corrupt=false;var failWrite=false
    override fun read():ReportPending?{check(!corrupt);return value}
    override fun put(value:ReportPending){check(!corrupt && !failWrite && (this.value==null || this.value==value));this.value=value}
    override fun acknowledge(value:ReportPending){check(this.value==value);this.value=null}
    override fun discard(){value=null;corrupt=false}
}
