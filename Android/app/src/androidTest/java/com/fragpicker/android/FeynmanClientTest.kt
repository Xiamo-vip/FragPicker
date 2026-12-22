package com.fragpicker.android

import com.fragpicker.android.feature.review.*
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class FeynmanClientTest {
    @Test fun previewKeepsExactUnicodeTextAndDecimalPriceWithoutEnablingFeature(){
        val text=" \n理解😀";val p=FeynmanPreview.read(FeynmanFixtures.preview(text),text);assertEquals(text,p.explanation);assertEquals("1.00000001",p.budget.quote.inputRate!!.toPlainString());assertFalse(p.toString().contains(text));assertFalse(FeynmanPreview.read(FeynmanFixtures.preview(available=false),FeynmanFixtures.learner).available)
        assertTrue(runCatching{FeynmanPending.submit(FeynmanPreview.read(FeynmanFixtures.preview(available=false),FeynmanFixtures.learner))}.isFailure)
    }
    @Test fun invalidUnicodeEmptyTextAndExcessiveLengthAreRejectedWithoutTruncation(){
        assertEquals(4000,feynmanText("😀".repeat(4000)).codePointCount(0,8000))
        for(text in listOf(""," \n","字".repeat(4001),"坏\u0000","坏\u001b","坏\ud800","坏\udc00"))assertTrue(runCatching{feynmanText(text)}.isFailure)
    }
    @Test fun previewRejectsWrongScopeCoverageCountTimeAndSourceHash(){
        for(mode in listOf("scope","coverage","count","hash","time","fraction","unknown")){
            val n=FeynmanFixtures.preview();when(mode){"scope"->n.put("evidenceScope","WHOLE_VIDEO");"coverage"->n.getJSONObject("budget").put("coveredPurposes",JSONArray(listOf("CHAT")));"count"->n.put("learnerCodePoints",1);"hash"->n.getJSONArray("sources").getJSONObject(0).put("sourceHash","bad");"time"->n.getJSONArray("sources").getJSONObject(0).put("startMs",2000).put("endMs",3000);"fraction"->n.put("segmentId",5.1);else->n.put("evidenceValidation","SUPPORTED")}
            assertTrue(mode,runCatching{FeynmanPreview.read(n,FeynmanFixtures.learner)}.isFailure)
        }
    }
    @Test fun exactAnchorsAndNoMasteryOrAutomaticScheduleAreRequired(){
        val d=FeynmanDetail.read(FeynmanFixtures.detail());assertEquals(VideoDestination(4,0,1000),d.feedback!!.covered.single().destination(4));assertFalse(d.toString().contains(FeynmanFixtures.learner));assertFalse(d.feedback!!.toString().contains("瞬时变化率"))
        for(mode in listOf("quote","learner","index","score","schedule","truth")){
            val n=FeynmanFixtures.result();val item=n.getJSONArray("covered").getJSONObject(0);when(mode){"quote"->item.put("quote","不存在的证据");"learner"->item.put("learnerQuote","我已经精通");"index"->item.put("sourceIndex",0.5);"score"->n.put("score",100);"schedule"->n.put("scheduleChanged",true);else->n.put("evidenceValidation","SEMANTICALLY_PROVEN")}
            assertTrue(mode,runCatching{FeynmanResult.read(n,FeynmanFixtures.learner)}.isFailure)
        }
    }
    @Test fun staleInvalidAndPendingDetailsCannotContainFeedback(){
        for(status in listOf("STALE","INVALID_RESPONSE","INVALID_SNAPSHOT","NOT_CHECKED")){
            val raw=FeynmanFixtures.detail(evidence=status);assertNull(FeynmanDetail.read(raw).feedback);raw.put("feedback",FeynmanFixtures.result());assertTrue(runCatching{FeynmanDetail.read(raw)}.isFailure)
        }
        val d=FeynmanFixtures.detail();d.put("job",FeynmanFixtures.job("PENDING"));assertTrue(runCatching{FeynmanDetail.read(d)}.isFailure)
    }
    @Test fun emptyFeedbackNeverMeansMasteryAndCategoryNullRulesAreExact(){
        val r=FeynmanResult.read(FeynmanFixtures.result(true),FeynmanFixtures.learner);assertEquals("INSUFFICIENT_FOR_FEEDBACK",r.status);assertEquals("REVIEW_SOURCE_MANUALLY",r.suggestion)
        val wrong=FeynmanFixtures.result();val i=wrong.getJSONArray("covered").getJSONObject(0);wrong.put("covered",JSONArray());wrong.getJSONArray("missing").put(i);assertTrue(runCatching{FeynmanResult.read(wrong,FeynmanFixtures.learner)}.isFailure)
        i.put("learnerQuote",JSONObject.NULL);wrong.put("nextReviewSuggestion","REVISIT_SOURCE");assertEquals(1,FeynmanResult.read(wrong,FeynmanFixtures.learner).missing.size)
    }
    @Test fun ocrPointAndLongTimelineUseUnmodifiedTimestampInsteadOfFakeRange(){
        val raw=FeynmanFixtures.result();val item=raw.getJSONArray("covered").getJSONObject(0);item.getJSONObject("source").put("sourceKind","OCR").put("sourceOrdinal",3_000_000_000L).put("startMs",3_000_000_000L).put("endMs",3_000_000_000L)
        assertEquals(VideoDestination(4,3_000_000_000L,null),FeynmanResult.read(raw,FeynmanFixtures.learner).covered.single().destination(4))
    }
    @Test fun pendingIntentIsImmutableAndRepeatedSendUsesSameKeyBodyAndScope()=runBlocking{
        val p=FeynmanPending.submit(FeynmanPreview.read(FeynmanFixtures.preview(),FeynmanFixtures.learner));val stored=FeynmanPending.read(p.json());assertEquals(p,stored);assertFalse(p.toString().contains(FeynmanFixtures.learner));val keys=mutableListOf<String?>();val bodies=mutableListOf<String>()
        val client=FeynmanClient{m,path,b,k->assertEquals("POST",m);assertEquals("$FEYNMAN_PATH/jobs",path);keys+=k;bodies+=b!!.toString();FeynmanFixtures.job("PENDING")}
        client.send(p);client.send(stored);assertEquals(listOf(p.key,p.key),keys);assertEquals(bodies[0],bodies[1]);assertEquals(FeynmanFixtures.learner,stored.body().getString("learnerText"))
    }
    @Test fun wrongReceiptAndImpossibleFeeMarkerAreRejected()=runBlocking{
        val p=FeynmanPending.submit(FeynmanPreview.read(FeynmanFixtures.preview(),FeynmanFixtures.learner));val client=FeynmanClient{_,_,_,_->FeynmanFixtures.job("PENDING").put("fragmentId",99)};assertTrue(runCatching{client.send(p)}.isFailure)
        assertTrue(runCatching{FeynmanJob.read(FeynmanFixtures.job("PENDING").put("chargesMayHaveOccurred",true))}.isFailure)
    }
    @Test fun pagesAndCancelReceiptAreBoundedOwnedAndNeverCreateAnExtraSubmit()=runBlocking{
        val j=FeynmanJob.read(FeynmanFixtures.job("PENDING"));val p=FeynmanPending.cancel(j);var count=0
        val c=FeynmanClient{m,path,b,k->assertEquals("POST",m);assertEquals("$FEYNMAN_PATH/jobs/7/cancel",path);assertEquals(j.revision,b!!.getLong("expectedRevision"));assertNull(k);count++;FeynmanFixtures.job("CANCELLED")};assertEquals(7L,c.send(p).id);assertEquals(1,count)
        val bad=FeynmanClient{_,_,_,_->FeynmanFixtures.page("PENDING").put("nextAfter",99)};assertTrue(runCatching{bad.page()}.isFailure)
    }
}
