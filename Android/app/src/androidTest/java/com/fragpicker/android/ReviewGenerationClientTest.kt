package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.review.*
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.Assert.*
import org.junit.Test

class ReviewGenerationClientTest {
    @Test fun previewPreservesExactQuoteAndSourceAndRejectsCoercion(){
        val p=GenerationPreview.read(GenerationFixtures.preview());assertEquals("1.00000001",p.budget.quote.inputRate!!.toPlainString());assertEquals(GenerationFixtures.text,p.sources.single().text)
        assertTrue(runCatching{GenerationPreview.read(GenerationFixtures.preview().put("segmentId",1.5))}.isFailure)
        assertTrue(runCatching{GenerationPreview.read(GenerationFixtures.preview().put("confirmationRequired","true"))}.isFailure)
    }
    @Test fun currentDraftsAreStrictAndStaleEvidenceCannotContainPublishableDrafts(){
        val detail=GenerationDetail.read(GenerationFixtures.detail());assertEquals("QUESTION_ANSWER",detail.drafts.single().card(detail.job,0).kind)
        assertTrue(GenerationDetail.read(GenerationFixtures.detail("STALE")).drafts.isEmpty())
        assertTrue(runCatching{GenerationDetail.read(GenerationFixtures.detail().put("evidenceStatus","STALE"))}.isFailure)
        val bad=GenerationFixtures.detail();bad.getJSONObject("drafts").getJSONArray("items").getJSONObject(0).put("quote","无关依据");assertTrue(runCatching{GenerationDetail.read(bad)}.isFailure)
    }
    @Test fun retryUsesSameConfirmedBodyAndKeyAndDoesNotManufactureAnotherRequest()=runBlocking{
        val pending=GenerationPending.submit(GenerationPreview.read(GenerationFixtures.preview()));val bodies=mutableListOf<String>();val keys=mutableListOf<String?>()
        val client=ReviewGenerationClient{_,_,b,k->bodies+=b.toString();keys+=k;if(bodies.size==1)throw java.io.IOException("fixture");GenerationFixtures.job()}
        assertTrue(runCatching{client.send(pending)}.isFailure);client.send(GenerationPending.read(pending.json()));assertEquals(bodies[0],bodies[1]);assertEquals(pending.key,keys[0]);assertEquals(keys[0],keys[1])
        assertFalse(pending.toString().contains("inputFingerprint"))
    }
    @Test fun editedApprovalContainsOnlyProtocolFieldsAndChecksReceiptProvenance()=runBlocking{
        val detail=GenerationDetail.read(GenerationFixtures.detail());val candidate=detail.drafts.single();val raw=candidate.edited(detail.job,0,"审核问题","答案",emptyList(),null,null)
        assertFalse(JSONObject(raw).has("source"));assertEquals(8,JSONObject(raw).length());val intent=GenerationPending.approve(detail.job,0,raw)
        val client=ReviewGenerationClient{_,_,b,_->GenerationFixtures.receipt(b!!)};assertEquals(9,client.send(intent))
        val wrong=ReviewGenerationClient{_,_,b,_->GenerationFixtures.receipt(b!!).also{it.getJSONObject("detail").getJSONObject("card").getJSONObject("content").put("generationJobId",99)}}
        assertTrue(runCatching{wrong.send(intent)}.isFailure)
    }
    @Test fun journalIsScopedByOwnerAndBackendAndLogoutClearsAll(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext;val value=GenerationPending.submit(GenerationPreview.read(GenerationFixtures.preview()))
        val a=ReviewGenerationStore(context,9001,"http://review.fixture");val b=ReviewGenerationStore(context,9002,"http://review.fixture");val c=ReviewGenerationStore(context,9001,"http://other.fixture")
        ReviewGenerationStore.clearAll(context);a.save(value);assertEquals(value,ReviewGenerationStore(context,9001,"http://review.fixture/").read());assertNull(b.read());assertNull(c.read())
        ReviewPendingStore.clearAll(context);assertNull(a.read())
    }
    @Test fun cancelKeepsOriginalRevisionAndPageCannotAcceptForeignReceipt()=runBlocking{
        val j=GenerationJob.read(GenerationFixtures.job("PENDING"));val intent=GenerationPending.cancel(j);assertEquals(j.revision,intent.body().getLong("expectedRevision"))
        val client=ReviewGenerationClient{_,_,_,_->GenerationFixtures.job("CANCELLED").put("id",99)};assertTrue(runCatching{client.send(intent)}.isFailure)
    }
}
