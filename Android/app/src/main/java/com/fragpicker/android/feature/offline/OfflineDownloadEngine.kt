package com.fragpicker.android.feature.offline

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant

internal typealias OfflineJsonCall=suspend(String,String,JSONObject?)->JSONObject
internal typealias OfflineStream=suspend(String,String,Long,String,Long,(ByteArray,Int)->Unit)->Unit

internal class OfflineDownloadEngine(private val journal:OfflineDownloads,private val library:OfflineLibrary,private val call:OfflineJsonCall,private val stream:OfflineStream,private val guard:suspend(()->Unit)->Unit){
    suspend fun preview(topic:Long,title:String,images:Boolean,clips:List<Long> = emptyList())=OfflinePreview.read(topic,title,images,call("POST","$OFFLINE_API/preview",offlineSelection(topic,images,clips)),clips)
    private fun remote(j:JSONObject,t:OfflineDownload)=OfflineRemote.read(j).also{offRequire(it.version==offlineVersion(t.clips) && it.topic==t.topic && it.fingerprint==t.fingerprint && (t.serverId==null || it.id==t.serverId),"OFFLINE_SOURCE_CHANGED")}
    suspend fun syncSources(expectedInstance:String?=null){
        val binding=library.binding()?.instanceId
        val expected=expectedInstance?:binding
        if(expected==null){if(library.packages().isNotEmpty())throw OfflineFailure("OFFLINE_INSTANCE_UNBOUND");return}
        offInstance(expected);offRequire(binding==null || binding==expected,"OFFLINE_INSTANCE_CHANGED")
        val identity=call("GET","/api/v1/sync/identity",null);offRequire(identity.offText("version")=="SERVER_IDENTITY_V1" && identity.offText("instanceId",36)==expected,"OFFLINE_INSTANCE_CHANGED")
        var after=journal.cursor();var through:Long?=null
        repeat(100){
            val j=call("GET","/api/v1/sync/offline-packages?after=$after&limit=100"+(through?.let{"&through=$it"}?:""),null)
            offRequire(j.offText("version")==OFFLINE_VERSION);val head=j.offLong("highWatermark");val end=j.offLong("through");val next=j.offLong("nextAfter");offRequire(end<=head && end>=after && next in after..end && (through==null || through==end));val a=j.offArray("items",100);var previous=after
            val revocations=(0 until a.length()).map{i->a.getJSONObject(i).also{row->val seq=row.offLong("sequence",1);offRequire(seq>previous && seq<=next);previous=seq;row.offLong("packageId",1);row.offLong("topicId",1);row.offLong("revision",1);offRequire(row.offText("state") in setOf("PENDING","RUNNING","PAUSED","READY","FAILED","CANCELLED","INVALIDATED","EXPIRED"))}}
            offRequire(next==end || a.length()>0 && next==previous)
            val expectedCursor=after
            guard{journal.owned{for(row in revocations)if(row.offText("state") in setOf("CANCELLED","INVALIDATED","FAILED"))library.revokeBound(row.offLong("packageId",1),row.offLong("revision",1),expected);journal.advance(expectedCursor,next)}}
            if(next==end)return
            after=next;through=end
        }
        throw OfflineFailure("OFFLINE_SYNC_MORE")
    }
    /** Returns false while the server is still preparing; WorkManager retries without another submission key. */
    suspend fun run(lease:OfflineTransferLease):Boolean{
        journal.check(lease);
        var t=journal.update(lease){it.copy(state="PREPARING",error=null)}
        if(t.serverId==null){val created=remote(call("POST",OFFLINE_API,t.request()).getJSONObject("job"),t);t=journal.update(lease){it.copy(serverId=created.id)}}
        val id=t.serverId!!;val meta=remote(call("GET","$OFFLINE_API/$id",null),t)
        if(meta.state in setOf("PENDING","RUNNING"))return false
        offRequire(meta.state=="READY" && meta.expires!!.isAfter(Instant.now()),"OFFLINE_SOURCE_UNAVAILABLE")
        journal.update(lease){it.copy(state="DOWNLOADING",total=meta.total!!,error=null)}
        val bytes=ByteArrayOutputStream()
        stream("$OFFLINE_API/$id/manifest",meta.sha!!,meta.manifestBytes!!,"application/json",0){buffer,n->journal.check(lease);offRequire(bytes.size()+n<=512*1024);bytes.write(buffer,0,n)}
        val manifestBytes=bytes.toByteArray();val manifest=OfflineManifest.read(meta.receipt(),manifestBytes)
        offRequire(manifest.version==offlineVersion(t.clips) && manifest.fingerprint==t.fingerprint && manifest.includesImages==t.images && manifest.total==meta.total,"OFFLINE_SOURCE_CHANGED")
        var completed=0L
        for(r in manifest.resources){
            journal.check(lease)
            // Reuse only an independently verified owned resource; metadata alone is not proof of local bytes.
            val local=library.cachedResource(r.sha)
            val part=journal.part(lease,r.sha)
            if(local!=null && local.size.toLong()==r.size && offHash(local)==r.sha && !part.exists()){var copied=0;while(copied<local.size){val count=minOf(32768,local.size-copied);journal.append(lease,r.sha,copied.toLong(),local.copyOfRange(copied,copied+count),count);copied+=count}}
            var start=if(part.exists())part.length() else 0L
            if(start>r.size){journal.truncate(lease,r.sha);start=0}
            if(start==r.size && offHash(part.readBytes())!=r.sha){journal.truncate(lease,r.sha);start=0}
            if(start<r.size){
                var offset=start
                suspend fun transfer(){stream("$OFFLINE_API/$id/resources/${r.sha}",r.sha,r.size,r.mime,offset){buffer,n->journal.append(lease,r.sha,offset,buffer,n);offset+=n;journal.update(lease){it.copy(bytes=(completed+offset).coerceAtMost(manifest.total))}}}
                try{transfer()}catch(e:OfflineFailure){if(e.code!="OFFLINE_RANGE_RESET")throw e;journal.truncate(lease,r.sha);offset=0;transfer()}
            }
            offRequire(part.length()==r.size && offHash(part.readBytes())==r.sha,"OFFLINE_RESOURCE_CORRUPT");completed+=r.size
        }
        syncSources(meta.serverInstanceId);val fresh=remote(call("GET","$OFFLINE_API/$id",null),t)
        offRequire(fresh.state=="READY" && fresh.revision==meta.revision && fresh.sha==meta.sha && fresh.serverInstanceId==meta.serverInstanceId && fresh.expires!!.isAfter(Instant.now()),"OFFLINE_SOURCE_CHANGED")
        guard{journal.publish(lease){library.install(meta.receipt(),manifestBytes,expectedClips=t.clips){r->journal.part(lease,r.sha).inputStream()}}}
        return true
    }
}
