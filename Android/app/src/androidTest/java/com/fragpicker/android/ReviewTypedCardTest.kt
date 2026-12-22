package com.fragpicker.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.feature.review.*
import org.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class ReviewTypedCardTest {
    @get:Rule val ui=createComposeRule()
    private val text="根据回忆表现安排复习。int x = 1;"
    private fun card(kind:String):JSONObject {
        val source=JSONObject().put("sourceKind","TRANSCRIPT").put("sourceOrdinal",0).put("startMs",0).put("endMs",1000).put("text",text)
        val content=JSONObject().put("options",JSONArray()).put("correctIndex",JSONObject.NULL).put("code",JSONObject.NULL).put("source",source).put("quote",text)
            .put("generationJobId",77).put("generationDraftIndex",0).put("protocolVersion","EVIDENCE_REVIEW_DRAFT_V1")
        val card=JSONObject().put("id",9).put("fragmentId",4).put("segmentId",5).put("revision",1).put("startMs",0).put("endMs",1000)
            .put("question","怎样安排复习？").put("answer","根据回忆表现安排。").put("kind",kind).put("origin","AI_REVIEWED").put("content",content)
        when(kind){
            "MULTIPLE_CHOICE"->{content.put("options",JSONArray(listOf("回忆表现","播放次数"))).put("correctIndex",0);card.put("answer","回忆表现")}
            "TRUE_FALSE"->card.put("answer","TRUE")
            "CLOZE"->card.put("question","根据{{blank}}安排复习").put("answer","回忆表现")
            "CODE_UNDERSTANDING"->content.put("code","int x = 1;")
            "IMAGE_QUESTION"->{source.put("sourceKind","OCR").put("sourceOrdinal",3_000_000_000L).put("startMs",3_000_000_000L).put("endMs",3_000_000_000L);card.put("startMs",3_000_000_000L).put("endMs",3_000_000_001L)}
        }
        return card
    }
    @Test fun allSixKindsKeepMetadataAndPrivateToString(){
        for(kind in listOf("QUESTION_ANSWER","MULTIPLE_CHOICE","TRUE_FALSE","CLOZE","IMAGE_QUESTION","CODE_UNDERSTANDING")){
            val c=StudyCard.read(card(kind));assertEquals(kind,c.kind);assertEquals("AI_REVIEWED",c.origin);assertFalse(c.toString().contains("回忆表现"))
            if(kind=="IMAGE_QUESTION")assertEquals(3_000_000_000L,c.sourceOrdinal)
        }
    }
    @Test fun invalidTypeMetadataAndIndexOverflowNeverSilentlyBecomeQa(){
        val cases=listOf(card("UNKNOWN"),card("MULTIPLE_CHOICE").also{it.getJSONObject("content").put("correctIndex",4294967296L)},
            card("MULTIPLE_CHOICE").also{it.getJSONObject("content").put("correctIndex",0.5)},card("MULTIPLE_CHOICE").put("answer","错误选项"),
            card("IMAGE_QUESTION").also{it.getJSONObject("content").getJSONObject("source").put("sourceKind","TRANSCRIPT")},
            card("CODE_UNDERSTANDING").also{it.getJSONObject("content").put("code","不是来源代码")},card("TRUE_FALSE").put("answer","也许"),
            card("CLOZE").put("question","没有空位"),card("QUESTION_ANSWER").put("origin","AUTO_APPROVED"))
        for(value in cases)assertTrue(runCatching{StudyCard.read(value)}.isFailure)
    }
    private fun queue(c:StudyCard)=StudyQueue(listOf(StudyDue(c,StudyMemory("NEW",Instant.EPOCH,0,0))),Instant.EPOCH,null,null)
    @Test fun choiceOptionsAreVisibleButAnswerAndRatingsWaitForReveal(){
        val c=StudyCard.read(card("MULTIPLE_CHOICE"));ui.setContent{MaterialTheme{ReviewScreen({queue(c)},{it},{error("No submit")},{null},{},{},{})}}
        ui.onNodeWithTag("review_option_0").assertTextEquals("1. 回忆表现");ui.onNodeWithTag("review_answer").assertDoesNotExist();ui.onNodeWithTag("review_rate_GOOD").assertDoesNotExist()
        ui.onNodeWithTag("review_reveal").performScrollTo().performClick();ui.onNodeWithTag("review_answer").assertTextEquals("回忆表现")
    }
    @Test fun codeIsRenderedAsSourceAndImageKeepsLongTime(){
        val c=StudyCard.read(card("CODE_UNDERSTANDING"));ui.setContent{MaterialTheme{ReviewCardContext(c)}};ui.onNodeWithTag("review_code").assertTextEquals("int x = 1;")
    }
    @Test fun imageQuestionExplainsHowToReachOriginalFrame(){
        val c=StudyCard.read(card("IMAGE_QUESTION"));ui.setContent{MaterialTheme{ReviewCardContext(c)}};ui.onNodeWithTag("review_image_source").assertTextContains("3000000",substring=true)
    }
}
