package com.fragpicker.android

import com.fragpicker.android.feature.review.*
import org.json.*

internal object GenerationFixtures {
    const val text="导数描述函数的瞬时变化率。"
    fun source()=JSONObject().put("sourceKind","TRANSCRIPT").put("sourceOrdinal",0).put("startMs",0).put("endMs",1000).put("text",text)
    fun preview():JSONObject {
        val policy=JSONObject().put("enabled",true).put("dailyCallLimit",10).put("dailyCostLimit","1").put("currency","CNY").put("pricingFingerprint","b".repeat(64)).put("blocked",false).put("revision",1)
        val quote=JSONObject().put("model","generation-fixture").put("providerEnabled",true).put("currency","CNY").put("inputPerMillion","1.00000001").put("outputPerMillion","2").put("perRequestReserve","0.1").put("fingerprint","b".repeat(64)).put("priced",true).put("inputTokenCeiling",8192).put("outputTokenCeiling",256)
        val today=JSONObject().put("admitted",0).put("unpriced",0).put("committed","0").put("currencies",0).put("currency",JSONObject.NULL)
        val budget=JSONObject().put("policy",policy).put("currentQuote",quote).put("today",today).put("businessDate","2026-12-22").put("coveredPurposes",JSONArray(listOf("REVIEW_GENERATE")))
        return JSONObject().put("segmentId",5).put("fragmentId",4).put("startMs",0).put("endMs",1000).put("inputFingerprint","a".repeat(64)).put("draftVersion",DRAFT_VERSION).put("confirmationRequired",true).put("reviewRequired",true).put("notExhaustive",true).put("evidenceScope","CURRENT_RANGE_FIRST_6_TRANSCRIPT_6_OCR_500_CHARS").put("semanticSupport","NOT_ASSESSED").put("sources",JSONArray().put(source())).put("budget",budget)
    }
    fun capability(enabled:Boolean)=JSONObject().put("enabled",enabled).put("draftVersion",DRAFT_VERSION).put("confirmationRequired",true).put("reviewRequired",true)
    fun job(state:String="SUCCEEDED")=JSONObject().put("id",7).put("segmentId",5).put("fragmentId",4).put("revision",2).put("version",DRAFT_VERSION).put("state",state)
        .put("callState",if(state=="SUCCEEDED")"RESPONSE_SAVED" else "NOT_STARTED").put("chargesMayHaveOccurred",state=="SUCCEEDED").put("usageId",if(state=="SUCCEEDED")8 else JSONObject.NULL).put("errorCode",JSONObject.NULL).put("inputFingerprint","a".repeat(64)).put("pricingFingerprint","b".repeat(64))
    fun draft()=JSONObject().put("kind","QUESTION_ANSWER").put("question","导数描述什么？").put("answer","函数的瞬时变化率。").put("options",JSONArray()).put("correctIndex",JSONObject.NULL).put("code",JSONObject.NULL).put("sourceIndex",0).put("source",source()).put("quote",text)
    fun detail(evidence:String="CURRENT")=JSONObject().put("job",job()).put("evidenceStatus",evidence).put("drafts",if(evidence=="CURRENT")JSONObject().put("version",DRAFT_VERSION).put("reviewRequired",true).put("semanticSupport","NOT_ASSESSED").put("items",JSONArray().put(draft())) else JSONObject.NULL)
    fun receipt(body:JSONObject):JSONObject {
        val d=body.getJSONObject("editedDraft")
        val content=JSONObject().put("options",d.get("options")).put("correctIndex",d.get("correctIndex")).put("code",d.get("code")).put("source",source()).put("quote",text).put("generationJobId",7).put("generationDraftIndex",0).put("protocolVersion",DRAFT_VERSION)
        val card=JSONObject().put("id",9).put("fragmentId",4).put("segmentId",5).put("revision",1).put("startMs",0).put("endMs",1000).put("question",d.get("question")).put("answer",d.get("answer")).put("kind",d.get("kind")).put("origin","AI_REVIEWED").put("content",content)
        return JSONObject().put("reused",false).put("detail",JSONObject().put("card",card))
    }
}
