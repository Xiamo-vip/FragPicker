package com.fragpicker.android.feature.offline

import org.json.JSONObject
import java.time.Instant

internal const val OFFLINE_API="/api/v1/offline-packages"
internal data class OfflinePreview(val topicId:Long,val title:String,val images:Boolean,val fingerprint:String,val videos:Int,val frames:Int,val cards:Int,val bytes:Long,val clips:List<Long> = emptyList()){
    fun selection()=offlineSelection(topicId,images,clips)
    override fun toString()="OfflinePreview[REDACTED]"
    companion object {fun read(topic:Long,title:String,images:Boolean,j:JSONObject,clips:List<Long> = emptyList()):OfflinePreview{
        val chosen=offlineClipIds(clips)
        offRequire(j.offText("version")==offlineVersion(chosen) && !j.offBool("modelInvoked") && j.offBool("confirmationRequired"));offRequire(j.offBool("workerEnabled"),"OFFLINE_SERVICE_DISABLED");val s=j.getJSONObject("selection");offRequire(s.offLong("topicId",1)==topic && s.offBool("includeImages")==images)
        s.offKeys(*(listOf("topicId","includeImages")+if(chosen.isEmpty())emptyList() else listOf("clipSegmentIds")).toTypedArray());if(chosen.isNotEmpty()){val ids=s.offArray("clipSegmentIds",8);offRequire((0 until ids.length()).map{val n=ids.get(it);offRequire(n is Int || n is Long);(n as Number).toLong()}==chosen)}
        val fp=j.offText("inputFingerprint");offSha(fp);val videos=j.offLong("videos");val frames=j.offLong("frames");val cards=j.offLong("cards");offRequire(videos<=1000 && frames<=60000 && cards<=20000)
        return OfflinePreview(topic,title.take(80),images,fp,videos.toInt(),frames.toInt(),cards.toInt(),j.offLong("assetBytes")+j.offLong("documentBytes"),chosen)
    }}
}
internal data class OfflineRemote(val id:Long,val topic:Long,val state:String,val revision:Long,val fingerprint:String,val sha:String?,val manifestBytes:Long?,val total:Long?,val expires:Instant?,val serverInstanceId:String?=null,val version:String=OFFLINE_VERSION){
    fun receipt()=OfflineInstall(id,topic,revision,sha?:throw OfflineFailure("OFFLINE_NOT_READY"),serverInstanceId,version)
    companion object{fun read(j:JSONObject):OfflineRemote{
        offRequire(j.offText("version") in setOf(OFFLINE_VERSION,OFFLINE_CLIP_VERSION));val state=j.offText("state");offRequire(state in setOf("PENDING","RUNNING","PAUSED","READY","FAILED","CANCELLED","INVALIDATED","EXPIRED"));val fp=j.offText("inputFingerprint");offSha(fp)
        val sha=if(j.isNull("manifestSha256"))null else j.offText("manifestSha256").also(::offSha);val size=j.offMaybeLong("manifestBytes");val total=j.offMaybeLong("totalBytes");val expires=if(j.isNull("expiresAt"))null else Instant.parse(j.offText("expiresAt"))
        if(state=="READY")offRequire(sha!=null && size!=null && size in 1..512*1024 && total!=null && total in 1..64L*1024*1024 && expires!=null)
        return OfflineRemote(j.offLong("id",1),j.offLong("topicId",1),state,j.offLong("revision",1),fp,sha,size,total,expires,if(j.isNull("serverInstanceId"))null else j.offText("serverInstanceId",36).also(::offInstance),j.offText("version"))
    }}
}
internal data class OfflineDownload(val nonce:String,val generation:String,val requestKey:String,val topic:Long,val title:String,val images:Boolean,val fingerprint:String,val wifi:Boolean,val state:String="QUEUED",val serverId:Long?=null,val bytes:Long=0,val total:Long=0,val error:String?=null,val clips:List<Long> = emptyList()){
    init{for(v in listOf(nonce,generation,requestKey))offRequire(runCatching{java.util.UUID.fromString(v).toString()==v && v.length==36}.getOrDefault(false));offRequire(topic>0 && title.length<=80 && state in STATES && bytes>=0 && total>=0 && total<=64L*1024*1024 && (serverId==null || serverId>0));offSha(fingerprint);offRequire(clips==offlineClipIds(clips))}
    val active get()=state in setOf("QUEUED","PREPARING","DOWNLOADING")
    fun request()=JSONObject().put("version",offlineVersion(clips)).put("requestKey",requestKey).put("selection",offlineSelection(topic,images,clips)).put("expectedFingerprint",fingerprint).put("confirmed",true)
    fun json()=JSONObject().put("nonce",nonce).put("generation",generation).put("requestKey",requestKey).put("topic",topic).put("title",title).put("images",images).put("fingerprint",fingerprint).put("wifi",wifi).put("state",state).put("serverId",serverId?:JSONObject.NULL).put("bytes",bytes).put("total",total).put("error",error?:JSONObject.NULL).also{if(clips.isNotEmpty())it.put("clips",org.json.JSONArray(clips))}
    override fun toString()="OfflineDownload[state=$state]"
    companion object{
        val STATES=setOf("QUEUED","PREPARING","DOWNLOADING","PAUSED","COMPLETE","FAILED","CANCELLED")
        fun read(j:JSONObject):OfflineDownload{j.offKeys(*(listOf("nonce","generation","requestKey","topic","title","images","fingerprint","wifi","state","serverId","bytes","total","error")+if(j.has("clips"))listOf("clips") else emptyList()).toTypedArray());val clips=if(j.has("clips")){val a=j.offArray("clips",8);offRequire(a.length()>0);(0 until a.length()).map{val n=a.get(it);offRequire(n is Int || n is Long);(n as Number).toLong()}}else emptyList();return OfflineDownload(j.offText("nonce"),j.offText("generation"),j.offText("requestKey"),j.offLong("topic",1),j.offText("title",80),j.offBool("images"),j.offText("fingerprint"),j.offBool("wifi"),j.offText("state"),j.offMaybeLong("serverId"),j.offLong("bytes"),j.offLong("total"),if(j.isNull("error"))null else j.offText("error",96),clips)}
    }
}
internal data class OfflineTransferLease(val task:OfflineDownload,val token:String)
