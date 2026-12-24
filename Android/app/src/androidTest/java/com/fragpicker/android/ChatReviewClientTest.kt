package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.review.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ChatReviewClientTest {
    @Test fun sixKindsAndRangeModeDoNotInventSavedSegmentOrGenerationJob()=runBlocking{
        for(kind in ChatReviewFixtures.kinds){
            val view=ChatReviewDrafts.read(ChatReviewFixtures.view(kind),42);assertNull(view.segment)
            val p=ChatReviewFixtures.pending(kind);val client=ChatReviewClient{m,path,b->assertEquals("POST",m);assertEquals(chatReviewPath(7,42)+"/approvals",path);assertEquals(p.payload,b.toString());ChatReviewFixtures.receipt(p)}
            assertEquals(kind,client.send(p).kind);assertNull(p.segment);assertEquals(8,p.body().getJSONObject("editedDraft").length())
        }
    }
    @Test fun staleUnavailableAndEmptyResultsCannotExposeEditableDrafts(){
        for(status in listOf("STALE","NOT_AVAILABLE","INVALID_RESPONSE","UNAVAILABLE"))assertTrue(ChatReviewDrafts.read(ChatReviewFixtures.view(status=status),42).items.isEmpty())
        assertTrue(runCatching{ChatReviewDrafts.read(ChatReviewFixtures.view().put("status","STALE"),42)}.isFailure)
        val empty=ChatReviewFixtures.view();empty.getJSONArray("items").remove(0);assertTrue(ChatReviewDrafts.read(empty,42).items.isEmpty())
    }
    @Test fun rejectsCoercionsUnsupportedVersionsBadIndexAndOutsideSources(){
        val mutations=listOf<(JSONObject)->Unit>({it.put("version","future")},{it.put("confirmationRequired","true")},{it.put("fragmentId",4.0)},{it.put("inputFingerprint","x")},
            {it.getJSONArray("items").getJSONObject(0).put("index",1)},
            {it.getJSONArray("items").getJSONObject(0).getJSONObject("draft").put("quote","unrelated")},
            {it.getJSONArray("items").getJSONObject(0).getJSONObject("draft").getJSONObject("source").put("startMs",6000).put("endMs",7000)})
        for(m in mutations){val j=ChatReviewFixtures.view();m(j);assertTrue(runCatching{ChatReviewDrafts.read(j,42)}.isFailure)}
    }
    @Test fun lostResponseRoundTripRetainsExactUuidPayloadAndTarget()=runBlocking{
        val p=ChatReviewFixtures.pending();val sent=mutableListOf<String>();val client=ChatReviewClient{_,_,b->sent+=b.toString();if(sent.size==1)throw java.io.IOException("lost fixture response");ChatReviewFixtures.receipt(p,true)}
        assertTrue(runCatching{client.send(p)}.isFailure);assertEquals(9L,client.send(ChatReviewPending.read(p.json())).id)
        assertEquals(listOf(p.payload,p.payload),sent);assertFalse(p.toString().contains("回忆"));assertFalse(ChatReviewDrafts.read(ChatReviewFixtures.view(),42).toString().contains("回忆"))
    }
    @Test fun wrongReceiptCannotClearUncertainIntent()=runBlocking{
        val p=ChatReviewFixtures.pending()
        for(field in listOf("fragmentId","startMs","question","turn","job","index")){
            val client=ChatReviewClient{_,_,_->ChatReviewFixtures.receipt(p).also{j->val c=j.getJSONObject("detail").getJSONObject("card");when(field){
                "fragmentId"->c.put(field,99);"startMs"->c.put(field,1);"question"->c.put(field,"changed");"turn"->c.getJSONObject("content").put("chatTurnId",43);"job"->c.getJSONObject("content").put("generationJobId",7);else->c.getJSONObject("content").put("generationDraftIndex",1)}}}
            assertTrue(field,runCatching{client.send(p)}.isFailure)
        }
    }
    @Test fun editsKeepImmutableQuoteAndNoSourceObjectIsSubmitted(){
        val v=ChatReviewDrafts.read(ChatReviewFixtures.view(),42);val p=ChatReviewPending.create(7,42,v,v.items.single()," 修改后的问题 ","回忆表现",emptyList(),null,null)
        val d=p.body().getJSONObject("editedDraft");assertEquals("修改后的问题",d.getString("question"));assertEquals(ChatReviewFixtures.text,d.getString("quote"));assertFalse(d.has("source"));assertEquals(0,d.getInt("sourceIndex"))
        assertTrue(runCatching{ChatReviewPending.create(7,42,v,v.items.single(),"","回忆表现",emptyList(),null,null)}.isFailure)
        val tampered=JSONObject(p.json()).put("payload",p.body().put("confirmed",false).toString());assertTrue(runCatching{ChatReviewPending.read(tampered.toString())}.isFailure)
    }
    @Test fun journalIsAccountBackendScopedCannotOverwriteAndLogoutClearsIt(){
        val ctx=object:android.content.ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext){
            override fun getApplicationContext():android.content.Context=this
            override fun getSharedPreferences(name:String,mode:Int)=super.getSharedPreferences("chat_review_test_"+name,mode)
        };ChatReviewStore.clearAll(ctx)
        val a=ChatReviewStore(ctx,9001,"https://chat-review.fixture/");val b=ChatReviewStore(ctx,9002,"https://chat-review.fixture");val c=ChatReviewStore(ctx,9001,"https://other.fixture")
        val p=ChatReviewFixtures.pending();try{a.save(p);assertEquals(p,ChatReviewStore(ctx,9001,"https://chat-review.fixture").read());assertNull(b.read());assertNull(c.read())
            a.save(p);assertTrue(runCatching{a.save(ChatReviewFixtures.pending())}.isFailure);assertEquals(p,a.read());ReviewPendingStore.clearAll(ctx);assertNull(a.read())
        }finally{ChatReviewStore.clearAll(ctx)}
    }
}
