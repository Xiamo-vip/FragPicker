package com.fragpicker.android

import com.fragpicker.android.feature.review.*
import org.json.*

internal object FeynmanFixtures {
    const val learner="我理解导数是函数的瞬时变化率。"
    fun preview(text:String=learner,available:Boolean=true):JSONObject{
        val j=GenerationFixtures.preview();j.remove("draftVersion");j.remove("semanticSupport");j.put("version",FEYNMAN_VERSION).put("segmentRevision",1).put("learnerCodePoints",text.codePointCount(0,text.length)).put("evidenceValidation","NOT_ASSESSED").put("generationAvailable",available).put("unavailableReason",if(available)JSONObject.NULL else "FEYNMAN_GENERATION_DISABLED")
        j.getJSONArray("sources").getJSONObject(0).put("sourceHash","c".repeat(64)).put("truncated",false)
        j.getJSONObject("budget").put("coveredPurposes",JSONArray(listOf("FEYNMAN_FEEDBACK")));return j
    }
    fun capability(enabled:Boolean)=JSONObject().put("enabled",enabled).put("version",FEYNMAN_VERSION).put("confirmationRequired",true).put("reviewRequired",true).put("evidenceScope",FEYNMAN_SCOPE)
    fun job(state:String="SUCCEEDED")=GenerationFixtures.job(state).put("version",FEYNMAN_VERSION).put("dueAt","2026-12-23T00:00:00").put("createdAt","2026-12-23T00:00:00").put("updatedAt","2026-12-23T00:00:01").put("model","fixture-only")
    fun result(empty:Boolean=false):JSONObject{
        val covered=JSONArray();if(!empty)covered.put(JSONObject().put("sourceIndex",0).put("source",GenerationFixtures.source()).put("quote",GenerationFixtures.text).put("learnerQuote","导数是函数的瞬时变化率").put("feedback","复述与原文相关，请回看核对条件。"))
        return JSONObject().put("version",FEYNMAN_VERSION).put("status",if(empty)"INSUFFICIENT_FOR_FEEDBACK" else "MODEL_SUGGESTION").put("covered",covered).put("missing",JSONArray()).put("needsChecking",JSONArray()).put("evidenceValidation","LITERAL_QUOTES_ONLY").put("reviewRequired",true).put("scheduleChanged",false).put("nextReviewSuggestion",if(empty)"REVIEW_SOURCE_MANUALLY" else "FOLLOW_EXISTING_SCHEDULE")
    }
    fun detail(state:String="SUCCEEDED",evidence:String=if(state=="SUCCEEDED")"CURRENT" else "NOT_CHECKED")=JSONObject().put("job",job(state)).put("evidenceStatus",evidence).put("learnerText",if(evidence=="INVALID_SNAPSHOT")JSONObject.NULL else learner).put("feedback",if(evidence=="CURRENT")result() else JSONObject.NULL)
    fun page(state:String?=null)=JSONObject().put("items",JSONArray().also{if(state!=null)it.put(job(state))}).put("nextAfter",JSONObject.NULL)
}
