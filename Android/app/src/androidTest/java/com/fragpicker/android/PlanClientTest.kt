package com.fragpicker.android

import com.fragpicker.android.feature.plan.*
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.Test
import org.junit.Assert.*

class PlanClientTest {
    private fun invalid(work:()->Unit){assertTrue(runCatching(work).isFailure)}
    @Test fun explicitParametersNormalizeWithoutInventingScopeOrCoercingNumbers(){
        val r=PlanFixtures.request();assertEquals(r,PlanRequest.read(r.json()));for(j in listOf(r.json().put("days",29),r.json().put("dailyMinutes",0),r.json().put("days","7"),r.json().put("topicId",1.2),r.json().put("videoIds",JSONArray(listOf(1,1))),r.json().put("userId",2),r.json().put("goal","\u200B"),r.json().put("startDate","9999-12-31")))invalid{PlanRequest.read(j)}
        assertFalse(r.toString().contains("Redis"))
    }
    @Test fun budgetsCalendarAndSourceCoordinatesAreValidatedNotJustRendered(){
        val j=PlanFixtures.draft();val d=PlanDraft.read(j);assertEquals(7,d.days.size);assertEquals(1234L,d.materials.single().destination().startMs);assertEquals(3456L,d.materials.single().destination().endMs)
        for(mutate in listOf<(JSONObject)->Unit>({it.put("fsrsChanged",true)},{it.put("inputFingerprint","bad")},{it.getJSONArray("days").getJSONObject(0).put("estimatedSeconds",1201)},{it.getJSONArray("days").getJSONObject(0).put("date","2026-12-26")},{it.getJSONArray("days").getJSONObject(0).getJSONArray("steps").getJSONObject(0).put("ordinal",2)},{it.getJSONArray("materials").getJSONObject(0).put("endMs",0)},{it.getJSONArray("materials").getJSONObject(0).getJSONArray("evidence").getJSONObject(0).put("sourceKind","AI_SUMMARY")}))invalid{PlanDraft.read(PlanFixtures.draft().also(mutate))}
    }
    @Test fun ocrPointNavigationNeverInventsAClipDuration(){
        val j=PlanFixtures.draft();val m=j.getJSONArray("materials").getJSONObject(0);m.put("key","I:4:0").put("segmentId",JSONObject.NULL).put("endMs",1234);val source=m.getJSONArray("evidence").getJSONObject(0);source.put("sourceKind","OCR").put("sourceOrdinal",1234).put("endMs",1234)
        val days=j.getJSONArray("days");for(i in 0 until days.length()){val s=days.getJSONObject(i).getJSONArray("steps");for(n in 0 until s.length())s.getJSONObject(n).put("materialKey","I:4:0")};val d=PlanDraft.read(j);assertNull(d.materials.single().destination().endMs);assertEquals(1234L,d.materials.single().destination().startMs)
    }
    @Test fun currentDetailsBindEveryStepAndStaleDetailsCannotCarryOldQuotes(){
        val d=PlanDetail.read(PlanFixtures.detail());assertEquals(4,d.steps.size)
        invalid{PlanDetail.read(PlanFixtures.detail().also{it.getJSONArray("steps").getJSONObject(0).put("fragmentId",99)})}
        invalid{PlanDetail.read(PlanFixtures.detail().put("evidenceStatus","STALE"))}
        assertNull(PlanDetail.read(PlanFixtures.detail(stale=true)).draft);invalid{PlanDetail.read(PlanFixtures.detail().also{it.getJSONObject("plan").put("completedSteps",1)})}
    }
    @Test fun immutablePendingStoresOnlyConfirmedIntentAndRejectsUnexpectedFields(){
        val p=PlanPending.create(PlanDraft.read(PlanFixtures.draft()));p.body().put("confirmed",false);assertTrue(p.body().getBoolean("confirmed"));assertEquals(p,PlanPending.read(p.json()));assertFalse(p.json().contains("原始转写"));assertFalse(p.toString().contains("Redis"))
        invalid{p.copy(payload=p.body().put("userId",2).toString())};invalid{p.copy(key="BAD")};invalid{p.copy(payload=p.body().put("confirmed","true").toString())}
        val d=PlanDetail.read(PlanFixtures.detail());val c=PlanPending.complete(d,d.steps.first());assertTrue(c.body().getBoolean("completed"));invalid{PlanPending.complete(PlanDetail.read(PlanFixtures.detail(stale=true)),d.steps.first())}
    }
    @Test fun previewIsReadOnlyAndIdentityMustMatchTheRequest()=runBlocking{
        val paths=mutableListOf<String>();val c=PlanClient{m,p,b->paths+="$m $p";assertEquals(PlanFixtures.request(),PlanRequest.read(b!!));PlanFixtures.draft()};c.preview(PlanFixtures.request());assertEquals(listOf("POST $PLANS/preview"),paths)
        assertTrue(runCatching{PlanClient{_,_,_->PlanFixtures.draft().also{it.getJSONObject("request").put("topicId",99)}}.preview(PlanFixtures.request())}.isFailure)
    }
    @Test fun pagesRetainLargeIdsAndEnforceDescendingOwnershipAndCursor()=runBlocking{
        val big=9007199254740993L;var path="";val c=PlanClient{_,p,_->path=p;PlanFixtures.page(PlanFixtures.summary(big),before=big)};assertEquals(big,c.list(12,big+1).second);assertTrue(path.contains("topicId=12"))
        for(j in listOf(PlanFixtures.page(PlanFixtures.summary(1),PlanFixtures.summary(1)),PlanFixtures.page(PlanFixtures.summary().put("topicId",99)),PlanFixtures.page(PlanFixtures.summary(),before=8)))assertTrue(runCatching{PlanClient{_,_,_->j}.list(12)}.isFailure)
    }
    @Test fun confirmedEndpointsReplayIdenticalPayloadAndDoNotAcknowledgeWrongReceipts()=runBlocking{
        val d=PlanDetail.read(PlanFixtures.detail());val create=PlanPending.create(d.draft!!);val complete=PlanPending.complete(d,d.steps.first());val delete=PlanPending.delete(d.summary)
        for(p in listOf(create,complete,delete)){val calls=mutableListOf<String>();val c=PlanClient{m,path,b->calls+="$m $path ${b?.toString()}";when(p.kind){"CREATE"->JSONObject().put("reused",false).put("detail",PlanFixtures.detail());"COMPLETE"->JSONObject().put("reused",false).put("applied",true).put("detail",PlanFixtures.detail(revision=2,done=true));else->JSONObject()}};c.send(p);c.send(PlanPending.read(p.json()));assertEquals(calls[0],calls[1]);assertFalse(calls[0].contains("userId"))}
        assertTrue(runCatching{PlanClient{_,_,_->JSONObject().put("reused",false).put("applied",true).put("detail",PlanFixtures.detail(id=8,revision=2,done=true))}.send(complete)}.isFailure)
        assertTrue(runCatching{PlanClient{_,_,_->PlanFixtures.detail()}.send(delete)}.isFailure)
    }
    @Test fun quizReadsCurrentOriginalCardWithNoGradingOrScheduleCall()=runBlocking{
        val material=PlanDraft.read(PlanFixtures.draft(true)).materials.single();val c=PlanClient{m,p,b->assertEquals("GET",m);assertEquals("/api/v1/reviews/cards/9",p);assertNull(b);PlanFixtures.card()};assertEquals("内存",c.quiz(material).answer)
        for(j in listOf(PlanFixtures.card().put("evidenceStatus","STALE"),PlanFixtures.card().also{it.getJSONObject("card").put("revision",2)}))assertTrue(runCatching{PlanClient{_,_,_->j}.quiz(material)}.isFailure)
    }
}
