package com.fragpicker.android

import com.fragpicker.android.feature.action.*
import org.json.JSONArray
import org.json.JSONObject

internal object ActionAiFixtures {
    fun caps(enabled:Boolean=true)=JSONObject().put("enabled",enabled).put("version",ACTION_AI_VERSION).put("evidenceScope",ACTION_AI_SCOPE).put("confirmationRequired",true).put("reviewRequired",true)
    fun source()=ActionFixtures.source().getJSONArray("sources").getJSONObject(0)
    fun preview(goal:String="",enabled:Boolean=true):JSONObject{
        val b=GenerationFixtures.preview().getJSONObject("budget").put("coveredPurposes",JSONArray(listOf("ACTION_GENERATE")))
        return JSONObject().put("segmentId",7).put("fragmentId",4).put("segmentRevision",1).put("startMs",1000).put("endMs",2000).put("version",ACTION_AI_VERSION).put("evidenceScope",ACTION_AI_SCOPE).put("goal",goal).put("sourceFingerprint","c".repeat(64)).put("inputFingerprint","a".repeat(64)).put("sources",JSONArray().put(source())).put("invalidExcluded",0).put("notExhaustive",true).put("confirmationRequired",true).put("reviewRequired",true).put("evidenceValidation","NOT_ASSESSED").put("generationAvailable",enabled).put("unavailableReason",if(enabled)JSONObject.NULL else "ACTION_AI_DISABLED").put("budget",b)
    }
    fun job(state:String="SUCCEEDED",revision:Long=2,id:Long=11)=GenerationFixtures.job(state).put("id",id).put("segmentId",7).put("version",ACTION_AI_VERSION).put("revision",revision).put("dueAt","2026-12-25T12:00:00").put("createdAt","2026-12-25T12:00:00").put("updatedAt","2026-12-25T12:00:00").put("model",if(state=="SUCCEEDED")"action-fixture" else JSONObject.NULL)
    fun candidate():JSONObject{val s=source().apply{remove("sourceHash");remove("truncated")};return JSONObject().put("index",0).put("title","练习创建项目").put("description","先核对环境。\n再运行测试并记录结果。").put("conditions",JSONArray(listOf("确认本地环境可用"))).put("sourceIndex",0).put("source",s).put("quote",s.getString("text"))}
    fun detail(evidence:String="CURRENT",state:String="SUCCEEDED",empty:Boolean=false)=JSONObject().put("job",job(state)).put("evidenceStatus",evidence).put("goal",if(evidence=="INVALID_SNAPSHOT")JSONObject.NULL else "").put("drafts",if(evidence!="CURRENT")JSONObject.NULL else JSONObject().put("version",ACTION_AI_VERSION).put("status",if(empty)"NO_ACTION_SUGGESTION" else "DRAFT_ONLY").put("items",if(empty)JSONArray() else JSONArray().put(candidate())).put("evidenceValidation","FULL_WINDOW_LITERAL_MATCH_ONLY").put("semanticSupport","NOT_ASSESSED").put("reviewRequired",true).put("persisted",false).put("notExhaustive",true))
    fun page(vararg jobs:JSONObject,next:Long?=null)=JSONObject().put("items",JSONArray(jobs.toList())).put("nextAfter",next?:JSONObject.NULL)
    fun receipt(body:JSONObject,reused:Boolean=false):JSONObject{
        val d=ActionFixtures.detail(local=true);d.getJSONObject("action").put("origin","USER_REVIEWED_MODEL").put("suggestionVersion",ACTION_AI_VERSION).put("title",body.get("editedTitle")).put("description",body.get("editedDescription")).put("dueDate",body.get("dueDate"));return JSONObject().put("detail",d).put("reused",reused)
    }
}
internal class ActionAiMemoryJournal:ActionAiJournal{
    var value:ActionAiPending?=null;var broken=false;var failPut=false
    override fun read():ActionAiPending?{check(!broken);return value}
    override fun put(value:ActionAiPending){check(!broken && !failPut);check(this.value==null || this.value==value);this.value=value}
    override fun acknowledge(value:ActionAiPending){check(this.value==null || this.value==value);this.value=null}
    override fun discard(){value=null;broken=false}
}
