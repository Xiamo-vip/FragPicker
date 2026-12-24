package com.fragpicker.android

import com.fragpicker.android.feature.review.*
import org.json.*

internal object ChatReviewFixtures {
    val kinds=listOf("QUESTION_ANSWER","MULTIPLE_CHOICE","TRUE_FALSE","CLOZE","IMAGE_QUESTION","CODE_UNDERSTANDING")
    const val text="根据回忆表现安排复习。int x = 1;"
    fun candidate(kind:String="QUESTION_ANSWER"):JSONObject{
        val source=JSONObject().put("sourceKind",if(kind=="IMAGE_QUESTION")"OCR" else "TRANSCRIPT").put("sourceOrdinal",if(kind=="IMAGE_QUESTION")1000 else 0)
            .put("startMs",1000).put("endMs",if(kind=="IMAGE_QUESTION")1000 else 3000).put("text",text)
        val d=JSONObject().put("kind",kind).put("question","根据什么安排复习？").put("answer","回忆表现").put("options",JSONArray()).put("correctIndex",JSONObject.NULL).put("code",JSONObject.NULL).put("sourceIndex",0).put("source",source).put("quote",text)
        when(kind){
            "MULTIPLE_CHOICE"->d.put("options",JSONArray(listOf("回忆表现","播放次数"))).put("correctIndex",0)
            "TRUE_FALSE"->d.put("answer","TRUE")
            "CLOZE"->d.put("question","根据{{blank}}安排复习")
            "CODE_UNDERSTANDING"->d.put("code","int x = 1;")
        };return d
    }
    fun view(kind:String="QUESTION_ANSWER",status:String="CURRENT",saved:Long?=null,segment:Long?=null):JSONObject{
        val current=status=="CURRENT"
        return JSONObject().put("version",CHAT_REVIEW_VERSION).put("status",status).put("fragmentId",if(current)4 else JSONObject.NULL)
            .put("segmentId",if(current)segment?:JSONObject.NULL else JSONObject.NULL).put("startMs",if(current)0 else JSONObject.NULL).put("endMs",if(current)5000 else JSONObject.NULL)
            .put("inputFingerprint",if(current)"a".repeat(64) else JSONObject.NULL).put("confirmationRequired",true).put("reviewRequired",true).put("semanticSupport","NOT_ASSESSED")
            .put("items",if(current)JSONArray().put(JSONObject().put("index",0).put("draft",candidate(kind)).put("approvedCardId",saved?:JSONObject.NULL)) else JSONArray())
    }
    fun pending(kind:String="QUESTION_ANSWER"):ChatReviewPending{
        val v=ChatReviewDrafts.read(view(kind),42);val item=v.items.single();val c=item.draft.chatCard(4,null,42,0)
        return ChatReviewPending.create(7,42,v,item,c.question,c.answer,c.options,c.correctIndex,c.code)
    }
    fun receipt(p:ChatReviewPending,reused:Boolean=false):JSONObject{
        val d=p.body().getJSONObject("editedDraft");val source=candidate(d.getString("kind")).getJSONObject("source")
        val content=JSONObject().put("options",d.get("options")).put("correctIndex",d.get("correctIndex")).put("code",d.get("code")).put("source",source).put("quote",d.get("quote"))
            .put("generationJobId",JSONObject.NULL).put("chatTurnId",p.turn).put("generationDraftIndex",p.body().get("draftIndex")).put("protocolVersion",DRAFT_VERSION)
        val card=JSONObject().put("id",9).put("fragmentId",p.video).put("segmentId",p.segment?:5).put("revision",1).put("startMs",p.start).put("endMs",p.end)
            .put("question",d.get("question")).put("answer",d.get("answer")).put("kind",d.get("kind")).put("origin","AI_REVIEWED").put("content",content)
        return JSONObject().put("reused",reused).put("detail",JSONObject().put("card",card).put("semanticSupport","NOT_ASSESSED"))
    }
}
