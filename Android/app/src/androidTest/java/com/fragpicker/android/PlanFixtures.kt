package com.fragpicker.android

import com.fragpicker.android.feature.plan.*
import org.json.*
import java.time.LocalDate

internal object PlanFixtures {
    fun request()=PlanRequest(12,"七天学习 Redis",7,20,LocalDate.of(2026,12,25))
    fun spec(ordinal:Int,day:Int,kind:String,seconds:Int,card:Long?=null)=JSONObject().put("ordinal",ordinal).put("day",day).put("kind",kind).put("materialKey","S:5").put("estimatedSeconds",seconds).put("cardId",card?:JSONObject.NULL)
    fun draft(quiz:Boolean=false):JSONObject{
        val material=JSONObject().put("key","S:5").put("segmentId",5).put("fragmentId",4).put("startMs",1234).put("endMs",3456).put("sourceVersion","S:1").put("title","Redis 原视频").put("concepts",JSONArray())
            .put("quiz",if(quiz)JSONObject().put("cardId",9).put("revision",1).put("kind","QUESTION_ANSWER").put("question","Redis 使用什么存储？") else JSONObject.NULL)
            .put("evidence",JSONArray().put(JSONObject().put("sourceKind","TRANSCRIPT").put("sourceOrdinal",0).put("startMs",1234).put("endMs",3456).put("text","Redis 使用内存存储。").put("sourceHash","a".repeat(64)).put("truncated",false)))
        var ordinal=0;val days=JSONArray();for(i in 1..7){val steps=JSONArray();if(i==1){steps.put(spec(ordinal++,i,"LEARN",30));steps.put(spec(ordinal++,i,"RECALL",60));if(quiz)steps.put(spec(ordinal++,i,"QUIZ",60,9))};if(i in listOf(2,4))steps.put(spec(ordinal++,i,"REVIEW",60));val seconds=(0 until steps.length()).sumOf{steps.getJSONObject(it).getInt("estimatedSeconds")};days.put(JSONObject().put("number",i).put("date",request().start.plusDays(i-1L).toString()).put("budgetSeconds",1200).put("estimatedSeconds",seconds).put("objectives",JSONArray()).put("steps",steps))}
        return JSONObject().put("version","EVIDENCE_TIMEBOX_V1").put("request",request().json()).put("topicName","Redis 学习").put("topicRevision",1).put("status","READY_WITH_GAPS").put("inputFingerprint","b".repeat(64)).put("scope","SAVED_FIRST_INDEX_FALLBACK_MAX_3_TRANSCRIPT_3_OCR_500_CHARS_NOT_EXHAUSTIVE").put("interpretation","ESTIMATED_TIME_NOT_WATCHED_TIME;GOAL_LABEL_NOT_SEMANTIC_COVERAGE;COMPLETION_NOT_MASTERY").put("relationReviewRequired",false).put("fsrsChanged",false).put("materials",JSONArray().put(material)).put("prerequisites",JSONArray()).put("days",days).put("issues",JSONArray().put(JSONObject().put("code","DAY_WITHOUT_SAVED_MATERIAL").put("materialKey",JSONObject.NULL).put("conceptId",JSONObject.NULL).put("detail","部分日期没有可安排的资料，不补造视频。")))
    }
    fun summary(id:Long=7,revision:Long=1,completed:Int=0,total:Int=4)=JSONObject().put("id",id).put("topicId",12).put("goal",request().goal).put("startDate",request().start.toString()).put("days",7).put("dailySeconds",1200).put("originalSteps",total).put("currentSteps",total).put("completedSteps",completed).put("revision",revision).put("createdAt","2026-12-24T00:00:00").put("updatedAt","2026-12-24T00:00:01").put("interpretation","SELF_REPORTED_STEPS_NOT_MASTERY_OR_WATCHED_TIME")
    fun detail(id:Long=7,revision:Long=1,done:Boolean=false,stale:Boolean=false,quiz:Boolean=false):JSONObject{
        val draft=draft(quiz);val specs=PlanDraft.read(draft).specs;val steps=JSONArray();specs.forEach{s->steps.put(JSONObject().put("id",100+s.ordinal).put("ordinal",s.ordinal).put("dayNo",s.day).put("stepKind",s.kind).put("materialKey",s.key).put("fragmentId",4).put("segmentId",5).put("cardId",s.card?:JSONObject.NULL).put("estimatedSeconds",s.seconds).put("completed",done && s.ordinal==0).put("completedAt",if(done && s.ordinal==0)"2026-12-24T00:00:01" else JSONObject.NULL))}
        return JSONObject().put("plan",summary(id,revision,if(done)1 else 0,specs.size)).put("request",request().json()).put("evidenceStatus",if(stale)"STALE" else "CURRENT").put("draft",if(stale)JSONObject.NULL else draft).put("steps",steps)
    }
    fun page(vararg rows:JSONObject,before:Long?=null)=JSONObject().put("items",JSONArray(rows.toList())).put("nextBefore",before?:JSONObject.NULL)
    fun card()=JSONObject().put("evidenceStatus","CURRENT").put("card",JSONObject().put("id",9).put("fragmentId",4).put("segmentId",5).put("revision",1).put("startMs",1234).put("endMs",3456).put("question","Redis 使用什么存储？").put("answer","内存").put("kind","QUESTION_ANSWER").put("origin","USER").put("content",JSONObject.NULL))
}
internal class PlanMemoryJournal:PlanJournal{
    var value:PlanPending?=null;var broken=false;var failPut=false
    override fun read():PlanPending?{check(!broken);return value}
    override fun put(value:PlanPending){check(!broken && !failPut && (this.value==null || this.value==value));this.value=value}
    override fun acknowledge(value:PlanPending){check(this.value==value);this.value=null}
    override fun discard(){value=null;broken=false}
}
