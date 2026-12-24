package com.fragpicker.android
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.offline.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
class OfflineClipLinkTest {
 private val c=InstrumentationRegistry.getInstrumentation().targetContext
 @Before fun clear(){OfflineLibrary.clearAll(c)}
 @After fun clean(){OfflineLibrary.clearAll(c)}
 private fun library(owner:Long=1)=OfflineLibrary(c,owner,"https://offline-link.fixture")
 private fun fixture(start:Long=2500,end:Long=2700)=OfflineClipFixtures.bundle{doc->val v=doc.getJSONObject("knowledge").getJSONArray("videos").getJSONObject(0);v.put("durationMs",10000);v.getJSONArray("transcript").getJSONObject(0).put("content","定位专属语句").put("start_ms",start).put("end_ms",end)}
 private fun hit(l:OfflineLibrary)=l.search("定位专属语句",1).single()
 @Test fun transcriptHitUsesOriginalTimeRatherThanLocalZero(){val l=library();fixture().install(l);val link=l.clipsFor(hit(l)).single();assertEquals("FULL",link.coverage);assertEquals(2500L,link.seekSourceMs);assertEquals(2500L,link.coveredStartMs);assertEquals(2700L,link.coveredEndMs);val file=l.clipFile(link.row);assertEquals(1500L,file.clip.localPosition(link.seekSourceMs))}
 @Test fun partialCoverageDoesNotPretendToCacheMissingSentences(){val l=library();fixture(500,5500).install(l);val link=l.clipsFor(hit(l)).single();assertEquals("PARTIAL",link.coverage);assertEquals(1000L,link.seekSourceMs);assertEquals(1000L,link.coveredStartMs);assertEquals(5000L,link.coveredEndMs)}
 @Test fun halfOpenBoundaryAndMissingRangesAreHonest(){val l=library();fixture(5000,5500).install(l);assertTrue(l.clipsFor(hit(l)).isEmpty());val row=l.rows(1,"VIDEO_CLIP").single();assertNull(OfflineClipLink.match(row,5000,5000));assertNull(OfflineClipLink.match(row,500,999));assertEquals("FULL",OfflineClipLink.match(row,1000,1000)!!.coverage);assertEquals("VIDEO",OfflineClipLink.match(row,null,null)!!.coverage)}
 @Test fun cardsUseTheirPackagedSegmentAndFramesUseTheirPoint(){val l=library();fixture().install(l);val card=l.rows(1,"CARD").first();val link=l.clipsFor(card).single();assertEquals(1000L,link.seekSourceMs);assertEquals("FULL",link.coverage);val frame=l.rows(1,"FRAME").first();val f=l.clipsFor(frame).single();assertEquals(frame.startMs,f.seekSourceMs);assertEquals("FULL",f.coverage)}
 @Test fun forgedOrForeignOrRevokedHitCannotResolveResources(){val l=library();fixture().install(l);val row=hit(l);assertNotNull(runCatching{library(2).clipsFor(row)}.exceptionOrNull());assertNotNull(runCatching{l.clipsFor(row.copy(startMs=1))}.exceptionOrNull());l.remove(1);assertNotNull(runCatching{l.clipsFor(row)}.exceptionOrNull())}
 @Test fun sameVideoInAnotherTopicIsNotBorrowedWithoutTheCurrentPackageBinding(){val l=library();OfflineFixtures.bundle(images=false).install(l);OfflineClipFixtures.bundle(2,2).install(l);assertTrue(l.clipsFor(l.rows(1,"TRANSCRIPT").first()).isEmpty());assertEquals("VIDEO",l.clipsFor(l.rows(2,"VIDEO").single()).single().coverage)}
}
