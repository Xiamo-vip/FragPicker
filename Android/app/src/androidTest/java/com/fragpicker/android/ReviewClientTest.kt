package com.fragpicker.android

import com.fragpicker.android.feature.review.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.UUID

class ReviewClientTest {
    private fun memory()=JSONObject("""{"state":"NEW","dueAt":"2024-01-01T00:00:00Z","reviewCount":0,"revision":0,"stability":null,"difficulty":null,"lastReviewAt":null,"algorithmVersion":"JAVA_FSRS_1.0.0_DEFAULT_V1","interpretation":"MODEL_ESTIMATE_NOT_MASTERY"}""")
    private fun card()=JSONObject("""{"id":3000000000,"fragmentId":4,"segmentId":5,"revision":1,"startMs":0,"endMs":1000,"question":"问题","answer":"答案","kind":"QUESTION_ANSWER","origin":"USER"}""")
    @Test fun preservesLongIdsAndRedactsAnswers(){val c=StudyCard.read(card());assertEquals(3000000000L,c.id);assertFalse(c.toString().contains("答案"))}
    @Test fun rejectsFractionalIdsAndInvalidRanges(){for(c in listOf(card().put("id",1.5),card().put("endMs",0)))assertTrue(runCatching { StudyCard.read(c) }.isFailure)}
    @Test fun neverDisplaysNewCardAsMeasuredMastery(){assertEquals(0L,StudyMemory.read(memory()).reviews);assertTrue(runCatching { StudyMemory.read(memory().put("stability",1)) }.isFailure);assertTrue(runCatching { StudyMemory.read(memory().put("interpretation","MASTERED")) }.isFailure)}
    @Test fun queueRejectsPartialCursorAndForeignFutureDue(){
        val q=JSONObject().put("items",org.json.JSONArray()).put("asOf","2024-01-01T00:00:00Z").put("nextAfterDue",JSONObject.NULL).put("nextAfterId",1)
        assertTrue(runCatching { StudyQueue.read(q) }.isFailure)
    }
    @Test fun retryUsesExactSameEventBodyWithoutGeneratingAnotherUuid()=runBlocking {
        val r=StudySubmission(3000000000,1,UUID.randomUUID().toString(),StudyRating.GOOD,Instant.parse("2024-01-01T00:00:00Z"))
        val bodies=mutableListOf<String>();val client=ReviewClient { _,_,body -> bodies+=body.toString();if(bodies.size==1)throw java.io.IOException("fixture")
            JSONObject().put("reused",true).put("event",body!!.put("cardId",r.cardId)).put("current",memory()) }
        assertTrue(runCatching { client.submit(r) }.isFailure);client.submit(r);assertEquals(bodies[0],bodies[1])
    }
    @Test fun rejectsMismatchedReceipt()=runBlocking {
        val r=StudySubmission(1,1,UUID.randomUUID().toString(),StudyRating.AGAIN,null)
        val client=ReviewClient { _,_,body -> JSONObject().put("reused",false).put("event",body!!.put("cardId",2)).put("current",memory()) }
        assertTrue(runCatching { client.submit(r) }.isFailure)
    }
}
