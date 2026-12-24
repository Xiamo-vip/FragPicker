package com.fragpicker.android.feature.offline

import org.json.JSONObject
import kotlin.math.abs

internal data class OfflineClip(val segment:Long,val video:Long,val start:Long,val end:Long,val duration:Long,val sha:String){
    fun sourcePosition(local:Long)=start+local.coerceIn(0,minOf(duration,end-start))
    fun localPosition(source:Long)=(source-start).coerceIn(0,minOf(duration,end-start))
    override fun toString()="OfflineClip[REDACTED]"
    companion object {
        fun read(j:JSONObject):OfflineClip {
            j.offKeys("segmentId","fragmentId","sourceStartMs","sourceEndMs","durationMs","sourceSha256","codecVersion","resourceSha256","assetPath")
            val start=j.offLong("sourceStartMs");val end=j.offLong("sourceEndMs",1);val duration=j.offLong("durationMs",1);val sha=j.offText("resourceSha256");offSha(sha);offSha(j.offText("sourceSha256"))
            offRequire(end<=14400000 && end-start in 250..120000 && duration<=120200 && abs(duration-(end-start))<=200 && j.offText("codecVersion")=="CPU_MP4_CLIP_V1" && j.offText("assetPath")=="resources/$sha")
            return OfflineClip(j.offLong("segmentId",1),j.offLong("fragmentId",1),start,end,duration,sha)
        }
        fun readRows(manifest:OfflineManifest,doc:JSONObject,rows:List<OfflineContentRow>):List<OfflineContentRow>{
            val knowledge=doc.getJSONObject("knowledge")
            if(!manifest.includesClips){offRequire(!knowledge.has("offlineClipSources"));return emptyList()}
            val refs=doc.offArray("videoClips",8);val sources=knowledge.offArray("offlineClipSources",8);offRequire(refs.length() in 1..8 && sources.length()==refs.length())
            val sourceMap=(0 until sources.length()).map{sources.getJSONObject(it)}.associateBy{it.offLong("segmentId",1)};offRequire(sourceMap.size==sources.length())
            val seen=hashSetOf<Long>();val used=hashSetOf<String>()
            val result=(0 until refs.length()).map{i->
                val j=refs.getJSONObject(i);val clip=read(j);offRequire(seen.add(clip.segment));val s=sourceMap[clip.segment]?:throw OfflineFailure("OFFLINE_INVALID_BUNDLE")
                s.offKeys("segmentId","fragmentId","startMs","endMs","segmentRevision","sourceSha256","codecVersion")
                offRequire(s.offLong("fragmentId",1)==clip.video && s.offLong("startMs")==clip.start && s.offLong("endMs",1)==clip.end && s.offText("sourceSha256")==j.offText("sourceSha256") && s.offText("codecVersion")==j.offText("codecVersion"))
                val segment=rows.singleOrNull{it.kind=="SEGMENT" && it.sourceId==clip.segment && it.videoId==clip.video}?:throw OfflineFailure("OFFLINE_INVALID_BUNDLE")
                offRequire(segment.startMs==clip.start && segment.endMs==clip.end && JSONObject(segment.payload).offLong("revision",1)==s.offLong("segmentRevision",1))
                offRequire(manifest.resources.singleOrNull{it.sha==clip.sha}?.kind=="VIDEO_CLIP");used+=clip.sha
                val text="已缓存视频片段 ${segment.title} ${clip.start/1000.0}–${clip.end/1000.0} 秒"
                OfflineContentRow(packageId=manifest.receipt.packageId,videoId=clip.video,kind="VIDEO_CLIP",rowKey="VIDEO_CLIP:${clip.segment}",sourceId=clip.segment,startMs=clip.start,endMs=clip.end,title=segment.title,searchText=OfflineTokens.normal(text),tokens=OfflineTokens.index(text),payload=j.toString())
            }
            offRequire(seen==sourceMap.keys && used==manifest.resources.filter{it.kind=="VIDEO_CLIP"}.map{it.sha}.toSet());return result
        }
    }
}
internal fun offlineClipIds(ids:List<Long>):List<Long>{offRequire(ids.size<=8 && ids.all{it>0} && ids.distinct().size==ids.size);return ids.sorted()}
internal fun offlineSelection(topic:Long,images:Boolean,clips:List<Long>):JSONObject=JSONObject().put("topicId",topic).put("includeImages",images).also{if(clips.isNotEmpty())it.put("clipSegmentIds",org.json.JSONArray(offlineClipIds(clips)))}

internal data class OfflineLocalClip(val uri:android.net.Uri,val clip:OfflineClip){override fun toString()="OfflineLocalClip[REDACTED]"}
internal fun offlineVideoDuration(file:java.io.File):Long {
    return try{java.io.FileInputStream(file).use{input->
        val head=ByteArray(8);offRequire(input.read(head)==8 && String(head,4,4,Charsets.US_ASCII)=="ftyp","OFFLINE_RESOURCE_CORRUPT")
        val reader=android.media.MediaMetadataRetriever();try{reader.setDataSource(input.fd);offRequire(reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)=="yes","OFFLINE_RESOURCE_CORRUPT");val width=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?:0;val height=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?:0;offRequire(width in 1..1280 && height in 1..720,"OFFLINE_RESOURCE_CORRUPT");val duration=reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0;offRequire(duration in 1..120200,"OFFLINE_RESOURCE_CORRUPT");duration}finally{reader.release()}
    }}catch(e:OfflineFailure){throw e}catch(_:Exception){throw OfflineFailure("OFFLINE_RESOURCE_CORRUPT")}
}
