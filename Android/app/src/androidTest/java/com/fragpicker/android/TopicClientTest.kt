package com.fragpicker.android

import com.fragpicker.android.feature.topic.*
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.Test
import org.junit.Assert.*

class TopicClientTest {
    private fun invalid(work:()->Unit){assertTrue(runCatching(work).isFailure)}
    @Test fun namesDescriptionsAndUnicodeUseServerNormalizationWithoutSilentTruncation(){
        assertEquals("Redis",topicText(" \tRedis  ",80,true));assertEquals("🌟".repeat(80),topicText("🌟".repeat(80),80,true))
        for(s in listOf("", "\u200B\u00A0", "x\nname", "\uD800", "x".repeat(81)))invalid{topicText(s,80,true)}
        invalid{topicText("x\u0000y",2000,false)};assertEquals("行一\n行二",topicText(" 行一\n行二 ",2000,false))
    }
    @Test fun exactPendingBodyIsImmutableCanonicalAndRejectsForeignExtraFields(){
        val p=TopicPending.create("Redis","私密说明");p.body().put("name","tampered");assertEquals("Redis",p.body().getString("name"));assertEquals(p,TopicPending.read(p.json()));assertFalse(p.toString().contains("私密"))
        invalid{p.copy(payload=p.body().put("userId",2).toString())};invalid{p.copy(key="BAD")};invalid{TopicPending.delete(TopicFixtures.current()).copy(topic=0)}
        invalid{TopicPending.member(TopicFixtures.current(),0,true)};invalid{p.copy(payload=p.body().put("requestKey","different").toString())}
    }
    @Test fun listEncodesLiteralFiltersAndMaintainsDescendingCursorAndLargeIds()=runBlocking {
        val big=9007199254740993L;var path="";val client=TopicClient{m,p,b->assertEquals("GET",m);assertNull(b);path=p;TopicFixtures.page(TopicFixtures.row(big),before=big)}
        val result=client.list(big+1,"_% &中文..",42);assertEquals(big,result.items.single().id);assertEquals(big,result.before)
        val uri=android.net.Uri.parse(path);assertEquals("_% &中文..",uri.getQueryParameter("keyword"));assertFalse(path.contains(".."));assertEquals("42",uri.getQueryParameter("fragmentId"));assertEquals((big+1).toString(),uri.getQueryParameter("before"))
        for(j in listOf(TopicFixtures.page(TopicFixtures.row(1),TopicFixtures.row(1)),TopicFixtures.page(TopicFixtures.row(1),before=2),TopicFixtures.page(TopicFixtures.row().put("id","7"))))
            assertTrue(runCatching{TopicClient{_,_,_->j}.list()}.isFailure)
    }
    @Test fun sharedSegmentPreservesRealRangeAndRejectsMissingOrReversedTimestamps()=runBlocking {
        val client=TopicClient{_,p,_->assertTrue(p.contains("/7/segments"));TopicFixtures.page(TopicFixtures.segment())}
        val s=client.segments(7).items.single();assertEquals(1234L,s.destination().startMs);assertEquals(3456L,s.destination().endMs);assertEquals(4L,s.destination().fragmentId)
        invalid{TopicSegment.read(TopicFixtures.segment().put("endMs",1234))};invalid{TopicSegment.read(TopicFixtures.segment().put("sourceOrigin","CLAIMED_MASTERY"))}
    }
    @Test fun allWritesReuseExactRequestAndRevisionWithNoUserOrCloudFields()=runBlocking {
        val topic=TopicFixtures.current();val operations=listOf(TopicPending.create("Redis 学习","已有资料的学习专题"),TopicPending.edit(topic,"新专题","说明"),TopicPending.member(topic,4,true),TopicPending.member(topic,4,false),TopicPending.delete(topic))
        for(op in operations){val calls=mutableListOf<String>();val client=TopicClient{m,p,b->calls+="$m $p ${b?.toString()}";assertFalse(b?.has("userId")==true)
            if(op.kind=="DELETE")JSONObject() else TopicFixtures.row(revision=2).also{if(op.kind=="EDIT")it.put("name",op.body().get("name")).put("description",op.body().get("description"))}}
            client.send(op);client.send(TopicPending.read(op.json()));assertEquals(calls[0],calls[1])
            if(op.kind in setOf("REMOVE","DELETE"))assertTrue(calls[0].startsWith("DELETE ") && calls[0].contains("expectedRevision=1"))
        }
    }
    @Test fun mismatchedReceiptsAreNotAcceptedAsConfirmedWrites()=runBlocking {
        val edit=TopicPending.edit(TopicFixtures.current(),"新专题","说明")
        for(reply in listOf(TopicFixtures.row(8),TopicFixtures.row(),TopicFixtures.row(revision=0)))assertTrue(runCatching{TopicClient{_,_,_->reply}.send(edit)}.isFailure)
        assertTrue(runCatching{TopicClient{_,_,_->TopicFixtures.row()}.send(TopicPending.delete(TopicFixtures.current()))}.isFailure)
        invalid{TopicRow.read(TopicFixtures.row().put("fragmentCount",-1))};invalid{TopicRow.read(TopicFixtures.row().put("updatedAt","invalid"))}
    }
    @Test fun candidatesUseReadOnlyExistingSearchAndDoNotExposeOrUseStorageUrls()=runBlocking {
        val client=TopicClient{m,p,b->assertEquals("POST",m);assertEquals("/api/v1/fragments/search",p);assertEquals("导数",b!!.getString("query"));assertEquals(20,b.getInt("limit"));TopicFixtures.page(JSONObject().put("fragmentId",4).put("title"," 原视频 ").put("videoMediaPath","private-ignored"))}
        val v=client.candidates("导数").single();assertEquals(4L,v.id);assertEquals(" 原视频 ",v.title);assertFalse(v.toString().contains("原视频"))
    }
    @Test fun topicVideoRetainsQueuedStateAndNoInventedKnowledgeOrDuration()=runBlocking {
        val client=TopicClient{_,_,_->TopicFixtures.page(TopicFixtures.video().put("status","QUEUED").put("segmentCount",0))}
        val video=client.videos(7).items.single();assertTrue(video.subtitle.contains("排队中"));assertFalse(video.subtitle.contains("掌握"))
    }
}
