package com.fragpicker.android
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.offline.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
class OfflineClipDownloadTest {
 private val c=InstrumentationRegistry.getInstrumentation().targetContext
 @Before fun clear(){OfflineDownloads.clearAll(c);OfflineLibrary.clearAll(c)}
 @After fun clean(){OfflineDownloads.clearAll(c);OfflineLibrary.clearAll(c)}
 @Test fun partialVideoResumesSameConfirmedRequestAndPublishesOnlySelectedClip()=runBlocking{
  val b=OfflineClipFixtures.bundle();val root=JSONObject(b.manifest.toString(Charsets.UTF_8));val doc=JSONObject(b.resources.getValue(root.getString("documentSha256")).toString(Charsets.UTF_8));val chosen=doc.getJSONArray("videoClips").getJSONObject(0).getLong("segmentId");val clipSha=doc.getJSONArray("videoClips").getJSONObject(0).getString("resourceSha256");val instance="10000000-0000-4000-8000-000000000001"
  val s=OfflineDownloads(c,1,"https://clip.fixture");val l=OfflineLibrary(c,1,"https://clip.fixture");val t=s.create(OfflinePreview(1,"主动缓存",false,root.getString("inputFingerprint"),1,0,1,100,listOf(chosen)),false);var posts=0;var cut=false;val offsets=mutableListOf<Long>()
  fun meta()=JSONObject().put("id",1).put("topicId",1).put("version",OFFLINE_CLIP_VERSION).put("state","READY").put("revision",3).put("inputFingerprint",t.fingerprint).put("manifestSha256",b.receipt.manifestSha).put("manifestBytes",b.manifest.size).put("totalBytes",root.getLong("totalBytes")).put("serverInstanceId",instance).put("expiresAt","2099-01-01T00:00:00Z")
  val engine=OfflineDownloadEngine(s,l,{method,path,body->when{
   method=="POST" && path==OFFLINE_API->{posts++;assertEquals(t.requestKey,body!!.getString("requestKey"));assertEquals(chosen,body.getJSONObject("selection").getJSONArray("clipSegmentIds").getLong(0));JSONObject().put("job",meta())}
   path=="$OFFLINE_API/1"->meta()
   path=="/api/v1/sync/identity"->JSONObject().put("version","SERVER_IDENTITY_V1").put("instanceId",instance)
   path.startsWith("/api/v1/sync/offline-packages")->JSONObject().put("version",OFFLINE_VERSION).put("highWatermark",0).put("through",0).put("nextAfter",0).put("items",org.json.JSONArray())
   else->error("Unexpected fixture path")
  }},{path,sha,size,mime,start,sink->val bytes=if(path.endsWith("/manifest"))b.manifest else b.resources.getValue(sha);assertEquals(bytes.size.toLong(),size);if(sha==clipSha){assertEquals("video/mp4",mime);offsets+=start;if(!cut){cut=true;val n=minOf(64,bytes.size-1);sink(bytes.copyOfRange(0,n),n);throw java.io.IOException("controlled disconnect")}};var offset=start.toInt();while(offset<bytes.size){val n=minOf(32768,bytes.size-offset);sink(bytes.copyOfRange(offset,offset+n),n);offset+=n}},{it()})
  val first=s.claim(t.nonce,t.generation)!!;assertNotNull(runCatching{engine.run(first)}.exceptionOrNull());s.release(first);assertTrue(l.packages().isEmpty());val second=s.claim(t.nonce,t.generation)!!;assertTrue(engine.run(second));s.release(second);assertEquals(1,posts);assertEquals(listOf(0L,64L),offsets);assertEquals("COMPLETE",s.tasks().single().state);assertEquals(1,l.rows(1,"VIDEO_CLIP").size)
 }
}
