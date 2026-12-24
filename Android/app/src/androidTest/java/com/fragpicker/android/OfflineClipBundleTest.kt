package com.fragpicker.android
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.offline.*
import org.json.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*
@RunWith(AndroidJUnit4::class)
class OfflineClipBundleTest {
 @Test fun explicitV2ManifestWithLocalVideoIsAccepted(){
  val b=OfflineFixtures.bundle(images=false);val root=JSONObject(b.manifest.toString(Charsets.UTF_8));val video=InstrumentationRegistry.getInstrumentation().context.assets.open("player-test.mp4").use{it.readBytes()};root.put("version","OFFLINE_TOPIC_CLIPS_V2").put("includesVideoClips",true).put("totalBytes",root.getLong("totalBytes")+video.size);root.getJSONArray("resources").put(JSONObject().put("sha256",offHash(video)).put("kind","VIDEO_CLIP").put("contentType","video/mp4").put("sizeBytes",video.size));val bytes=root.toString().toByteArray();val manifest=OfflineManifest.read(b.receipt.copy(manifestSha=offHash(bytes)),bytes);assertEquals(2,manifest.resources.size)
 }
 @Test fun actualV2DocumentBindsClipToSavedRangeAndRevision(){val b=OfflineClipFixtures.bundle();val m=OfflineManifest.read(b.receipt,b.manifest);val p=OfflineProjection.read(m,b.resources.getValue(m.documentSha));assertEquals(1,p.rows.count{it.kind=="VIDEO_CLIP"});val clip=OfflineClip.read(JSONObject(p.rows.single{it.kind=="VIDEO_CLIP"}.payload));assertEquals(clip.start,clip.sourcePosition(-10));assertEquals(clip.end,clip.sourcePosition(999999));assertEquals(0,clip.localPosition(clip.start-1));assertEquals(4000,clip.duration)}
 @Test fun rehashedDocumentDoesNotPermitWrongRangePathSourceOrCodec(){for(field in listOf("sourceStartMs","assetPath","codecVersion","sourceSha256")){val b=OfflineClipFixtures.bundle{doc->val r=doc.getJSONArray("videoClips").getJSONObject(0);when(field){"sourceStartMs"->r.put(field,1001);"assetPath"->r.put(field,"../private");else->r.put(field,"bad")}};assertNotNull(runCatching{val m=OfflineManifest.read(b.receipt,b.manifest);OfflineProjection.read(m,b.resources.getValue(m.documentSha))}.exceptionOrNull())}}
 @Test fun wrongMetadataVersionAndOrphanResourcesAreRejected(){val b=OfflineClipFixtures.bundle();assertNotNull(runCatching{OfflineManifest.read(b.receipt.copy(version=OFFLINE_VERSION),b.manifest)}.exceptionOrNull());val orphan=OfflineClipFixtures.bundle{it.getJSONArray("videoClips").remove(0)};assertNotNull(runCatching{val m=OfflineManifest.read(orphan.receipt,orphan.manifest);OfflineProjection.read(m,orphan.resources.getValue(m.documentSha))}.exceptionOrNull())}
 @Test fun strictClipNumbersAndDuplicateJSONAreRejected(){val b=OfflineClipFixtures.bundle();val m=OfflineManifest.read(b.receipt,b.manifest);val j=JSONObject(b.resources.getValue(m.documentSha).toString(Charsets.UTF_8)).getJSONArray("videoClips").getJSONObject(0);j.put("durationMs",4000.5);assertNotNull(runCatching{OfflineClip.read(j)}.exceptionOrNull());assertNotNull(runCatching{OfflineJson.read("{\"a\":1,\"a\":2}".toByteArray(),100)}.exceptionOrNull())}
 @Test fun V1StillHasNoClipRows(){val b=OfflineFixtures.bundle();val m=OfflineManifest.read(b.receipt,b.manifest);assertFalse(m.includesClips);assertTrue(OfflineProjection.read(m,b.resources.getValue(m.documentSha)).rows.none{it.kind=="VIDEO_CLIP"})}
}

internal object OfflineClipFixtures {
 fun bundle(id:Long=1,topic:Long=1,videoOverride:ByteArray?=null,change:(JSONObject)->Unit={}):OfflineFixtures.Bundle{
  val old=OfflineFixtures.bundle(id,topic,images=false);val doc=JSONObject(old.resources.values.first().toString(Charsets.UTF_8));val k=doc.getJSONObject("knowledge");val v=k.getJSONArray("videos").getJSONObject(0);val segment=v.getJSONArray("segments").getJSONObject(0);val sid=segment.getLong("id");val vid=v.getLong("id");val start=1000L;val end=5000L;segment.put("start_ms",start).put("end_ms",end)
  val video=videoOverride?:InstrumentationRegistry.getInstrumentation().context.assets.open("player-test.mp4").use{it.readBytes()};val sha=offHash(video);doc.put("version",OFFLINE_CLIP_VERSION)
  k.put("offlineClipSources",JSONArray().put(JSONObject().put("segmentId",sid).put("fragmentId",vid).put("startMs",start).put("endMs",end).put("segmentRevision",segment.getLong("revision")).put("sourceSha256","b".repeat(64)).put("codecVersion","CPU_MP4_CLIP_V1")))
  doc.put("videoClips",JSONArray().put(JSONObject().put("segmentId",sid).put("fragmentId",vid).put("sourceStartMs",start).put("sourceEndMs",end).put("durationMs",4000).put("sourceSha256","b".repeat(64)).put("codecVersion","CPU_MP4_CLIP_V1").put("resourceSha256",sha).put("assetPath","resources/$sha")))
  change(doc);val bytes=doc.toString().toByteArray();val document=offHash(bytes);val root=JSONObject(old.manifest.toString(Charsets.UTF_8));root.put("version",OFFLINE_CLIP_VERSION).put("includesVideoClips",true).put("documentSha256",document).put("totalBytes",bytes.size+video.size);root.put("resources",JSONArray().put(JSONObject().put("sha256",document).put("kind","DOCUMENT").put("contentType","application/json").put("sizeBytes",bytes.size)).put(JSONObject().put("sha256",sha).put("kind","VIDEO_CLIP").put("contentType","video/mp4").put("sizeBytes",video.size)))
  val manifest=root.toString().toByteArray();return OfflineFixtures.Bundle(old.receipt.copy(manifestSha=offHash(manifest),version=OFFLINE_CLIP_VERSION),manifest,linkedMapOf(document to bytes,sha to video))
 }
}
