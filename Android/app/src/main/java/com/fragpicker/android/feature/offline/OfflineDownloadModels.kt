package com.fragpicker.android.feature.offline

import org.json.JSONObject
import java.time.Instant

internal const val OFFLINE_API="/api/v1/offline-packages"
internal data class OfflinePreview(val topicId:Long,val title:String,val images:Boolean,val fingerprint:String,val videos:Int,val frames:Int,val cards:Int,val bytes:Long){
    fun selection()=JSONObject().put("topicId",topicId).put("includeImages",images)
    override fun toString()="OfflinePreview[REDACTED]"
    companion object {fun read(topic:Long,title:String,images:Boolean,j:JSONObject):OfflinePreview{
        offRequire(j.offText("version")==OFFLINE_VERSION && !j.offBool("modelInvoked") && j.offBool("confirmationRequired"));offRequire(j.offBool("workerEnabled"),"OFFLINE_SERVICE_DISABLED");val s=j.getJSONObject("selection");offRequire(s.offLong("topicId",1)==topic && s.offBool("includeImages")==images)
        val fp=j.offText("inputFingerprint");offSha(fp);val videos=j.offLong("videos");val frames=j.offLong("frames");val cards=j.offLong("cards");offRequire(videos<=1000 && frames<=60000 && cards<=20000)
        return OfflinePreview(topic,title.take(80),images,fp,videos.toInt(),frames.toInt(),cards.toInt(),j.offLong("assetBytes")+j.offLong("documentBytes"))
    }}
}
internal data class OfflineRemote(val id:Long,val topic:Long,val state:String,val revision:Long,val fingerprint:String,val sha:String?,val manifestBytes:Long?,val total:Long?,val expires:Instant?,val serverInstanceId:String?=null){
    fun receipt()=OfflineInstall(id,topic,revision,sha?:throw OfflineFailure("OFFLINE_NOT_READY"),serverInstanceId)
    companion object{fun read(j:JSONObject):OfflineRemote{
        offRequire(j.offText("version")==OFFLINE_VERSION);val state=j.offText("state");offRequire(state in setOf("PENDING","RUNNING","PAUSED","READY","FAILED","CANCELLED","INVALIDATED","EXPIRED"));val fp=j.offText("inputFingerprint");offSha(fp)
        val sha=if(j.isNull("manifestSha256"))null else j.offText("manifestSha256").also(::offSha);val size=j.offMaybeLong("manifestBytes");val total=j.offMaybeLong("totalBytes");val expires=if(j.isNull("expiresAt"))null else Instant.parse(j.offText("expiresAt"))
        if(state=="READY")offRequire(sha!=null && size!=null && size in 1..512*1024 && total!=null && total in 1..64L*1024*1024 && expires!=null)
        return OfflineRemote(j.offLong("id",1),j.offLong("topicId",1),state,j.offLong("revision",1),fp,sha,size,total,expires,if(j.isNull("serverInstanceId"))null else j.offText("serverInstanceId",36).also(::offInstance))
    }}
}
internal data class OfflineDownload(val nonce:String,val generation:String,val requestKey:String,val topic:Long,val title:String,val images:Boolean,val fingerprint:String,val wifi:Boolean,val state:String="QUEUED",val serverId:Long?=null,val bytes:Long=0,val total:Long=0,val error:String?=null){
    init{for(v in listOf(nonce,generation,requestKey))offRequire(runCatching{java.util.UUID.fromString(v).toString()==v && v.length==36}.getOrDefault(false));offRequire(topic>0 && title.length<=80 && state in STATES && bytes>=0 && total>=0 && total<=64L*1024*1024 && (serverId==null || serverId>0));offSha(fingerprint)}
    val active get()=state in setOf("QUEUED","PREPARING","DOWNLOADING")
    fun request()=JSONObject().put("version",OFFLINE_VERSION).put("requestKey",requestKey).put("selection",JSONObject().put("topicId",topic).put("includeImages",images)).put("expectedFingerprint",fingerprint).put("confirmed",true)
    fun json()=JSONObject().put("nonce",nonce).put("generation",generation).put("requestKey",requestKey).put("topic",topic).put("title",title).put("images",images).put("fingerprint",fingerprint).put("wifi",wifi).put("state",state).put("serverId",serverId?:JSONObject.NULL).put("bytes",bytes).put("total",total).put("error",error?:JSONObject.NULL)
    override fun toString()="OfflineDownload[state=$state]"
    companion object{
        val STATES=setOf("QUEUED","PREPARING","DOWNLOADING","PAUSED","COMPLETE","FAILED","CANCELLED")
        fun read(j:JSONObject):OfflineDownload{j.offKeys("nonce","generation","requestKey","topic","title","images","fingerprint","wifi","state","serverId","bytes","total","error");return OfflineDownload(j.offText("nonce"),j.offText("generation"),j.offText("requestKey"),j.offLong("topic",1),j.offText("title",80),j.offBool("images"),j.offText("fingerprint"),j.offBool("wifi"),j.offText("state"),j.offMaybeLong("serverId"),j.offLong("bytes"),j.offLong("total"),if(j.isNull("error"))null else j.offText("error",96))}
    }
}
internal data class OfflineTransferLease(val task:OfflineDownload,val token:String)
