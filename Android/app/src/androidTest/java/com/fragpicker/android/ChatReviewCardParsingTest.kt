package com.fragpicker.android

import com.fragpicker.android.feature.review.StudyCard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Native Android JSON parser checks; synthetic cards only, no API/model/account or activity. */
class ChatReviewCardParsingTest {
    private fun card(kind:String,chat:Boolean):JSONObject {
        val text="根据回忆表现安排复习。int x = 1;"
        val source=JSONObject().put("sourceKind",if(kind=="IMAGE_QUESTION")"OCR" else "TRANSCRIPT")
            .put("sourceOrdinal",if(kind=="IMAGE_QUESTION")1000 else 0).put("startMs",1000)
            .put("endMs",if(kind=="IMAGE_QUESTION")1000 else 3000).put("text",text)
        val content=JSONObject().put("options",JSONArray()).put("correctIndex",JSONObject.NULL).put("code",JSONObject.NULL)
            .put("source",source).put("quote",text).put("generationJobId",if(chat)JSONObject.NULL else 7)
            .put("chatTurnId",if(chat)42 else JSONObject.NULL).put("generationDraftIndex",0).put("protocolVersion","EVIDENCE_REVIEW_DRAFT_V1")
        val j=JSONObject().put("id",1).put("fragmentId",2).put("segmentId",3).put("revision",1)
            .put("startMs",0).put("endMs",5000).put("question","根据什么安排复习？").put("answer","回忆表现")
            .put("kind",kind).put("origin","AI_REVIEWED").put("content",content)
        when(kind) {
            "MULTIPLE_CHOICE"->{content.put("options",JSONArray().put("回忆表现").put("播放次数")).put("correctIndex",0)}
            "TRUE_FALSE"->j.put("answer","TRUE")
            "CLOZE"->j.put("question","根据{{blank}}安排复习")
            "CODE_UNDERSTANDING"->content.put("code","int x = 1;")
        }
        return j
    }
    @Test fun supportsSixChatKindsAndLegacyJobProvenance() {
        for(kind in listOf("QUESTION_ANSWER","MULTIPLE_CHOICE","TRUE_FALSE","CLOZE","IMAGE_QUESTION","CODE_UNDERSTANDING")) {
            for(chat in listOf(true,false))assertEquals(kind,StudyCard.read(card(kind,chat)).kind)
        }
    }
    @Test fun rejectsMissingAmbiguousAndNonIntegerProvenance() {
        for(value in listOf("both","none","string","zero")) {
            val j=card("QUESTION_ANSWER",true);val c=j.getJSONObject("content")
            when(value){
                "both"->c.put("generationJobId",7)
                "none"->c.put("chatTurnId",JSONObject.NULL)
                "string"->c.put("chatTurnId","42")
                "zero"->c.put("chatTurnId",0)
            }
            assertTrue(value,runCatching{StudyCard.read(j)}.isFailure)
        }
    }
}
