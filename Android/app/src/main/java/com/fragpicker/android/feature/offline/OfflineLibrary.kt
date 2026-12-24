package com.fragpicker.android.feature.offline

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Looper
import androidx.room.Room
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Blocking, process-wide epoch-fenced private library. Call from Dispatchers.IO, never the UI thread. */
internal class OfflineLibrary(context:Context,val owner:Long,val base:String,private val clock:Clock=Clock.systemUTC(),expectedEpoch:String?=null) {
    private val context=context.applicationContext
    internal val scope:String
    internal val epoch:String
    private val handle:Handle
    init {
        offRequire(owner>0 && base.length<=2000,"OFFLINE_PROFILE_INVALID");val u=URI(base.trimEnd('/')).normalize()
        offRequire(u.scheme in listOf("http","https") && u.host!=null && u.userInfo==null && u.query==null && u.fragment==null,"OFFLINE_PROFILE_INVALID")
        val port=if(u.port==-1 || u.scheme=="https" && u.port==443 || u.scheme=="http" && u.port==80)"" else ":${u.port}"
        scope=offHash((u.scheme+"://"+u.host.lowercase(java.util.Locale.ROOT)+port+u.rawPath.orEmpty().trimEnd('/')+"|"+owner).toByteArray())
        synchronized(lock){offRequire(!preferences(this.context).getBoolean("cleanupPending",false),"OFFLINE_CLEANUP_REQUIRED");epoch=preferences(this.context).getString("epoch","initial")!!;offRequire(expectedEpoch==null || epoch==expectedEpoch,"OFFLINE_SESSION_CHANGED");handle=handles.getOrPut(scope){
            val root=root(this.context);val dir=File(root,scope);offRequire(dir.mkdirs() || dir.isDirectory,"OFFLINE_STORAGE_FAILED");offRequire(dir.canonicalFile.parentFile==root.canonicalFile,"OFFLINE_STORAGE_FAILED")
            val db=Room.databaseBuilder(this.context,OfflineDatabase::class.java,"offline_v1_$scope.db").addMigrations(OfflineMigrations.V1_TO_V2).build();Handle(db,dir,epoch)
        };offRequire(handle.epoch==epoch,"OFFLINE_SESSION_CHANGED")}
    }
    private fun <T> access(block:(OfflineDao,File)->T):T {
        offRequire(Looper.myLooper()!=Looper.getMainLooper(),"OFFLINE_REQUIRES_IO")
        return synchronized(lock){live();block(handle.db.data(),handle.dir)}
    }
    private fun live(){offRequire(preferences(context).getString("epoch","initial")==epoch && handles[scope]===handle,"OFFLINE_SESSION_CHANGED")}
    data class Stats(val packages:Int,val resources:Int,val resourceBytes:Long,val pendingReviews:Int)
    fun stats()=access{dao,_->Stats(dao.packages().size,dao.resourceCount(),dao.resourceBytes(),dao.eventCount())}
    fun recoverStorage()=access{dao,dir->prune(dao,dir)}
    fun packages()=access{dao,_->dao.packages()}
    fun rows(id:Long,kind:String?=null,after:Long=0,limit:Int=50)=access{dao,_->offRequire(id>0 && after>=0 && limit in 1..100 && (kind==null || kind in KINDS),"OFFLINE_QUERY_INVALID");dao.rows(id,kind,after,limit)}
    fun search(query:String,packageId:Long?=null,after:Long=0,limit:Int=50,allowed:Set<Long>?=null)=access{dao,_->
        offRequire((packageId==null || packageId>0) && after>=0 && limit in 1..100,"OFFLINE_QUERY_INVALID");val q=OfflineTokens.query(query);val p=q.patterns
        dao.search(q.match,packageId,after,limit,p[0],p[1],p[2],p[3],p[4],p[5],p[6],p[7],if(allowed==null)0 else 1,allowed?.toList()?.ifEmpty{listOf(-1L)}?:listOf(-1L))
    }
    fun cardState(card:Long)=access{dao,_->offRequire(card>0);dao.state(card)}
    fun pending(limit:Int=32)=access{dao,_->offRequire(limit in 1..64);dao.events(limit)}

    /** Only verified resources are published; metadata/FTS/ref replacement is one Room transaction. */
    fun install(receipt:OfflineInstall,manifestBytes:ByteArray,open:(OfflineResource)->InputStream)=install(receipt,manifestBytes,null,open)
    fun install(receipt:OfflineInstall,manifestBytes:ByteArray,expectedClips:List<Long>?,open:(OfflineResource)->InputStream)=access{dao,dir->
        val manifest=OfflineManifest.read(receipt,manifestBytes)
        receipt.serverInstanceId?.let{checkBinding(dao,it)}
        val tombstone=dao.revocation(receipt.packageId)
        offRequire(tombstone==null || tombstone.serverInstanceId!=receipt.serverInstanceId || tombstone.revision<receipt.revision,"OFFLINE_SOURCE_REVOKED")
        val existing=dao.pack(receipt.packageId)
        if(existing!=null){offRequire(existing.manifestSha==receipt.manifestSha && existing.revision==receipt.revision,"OFFLINE_PACKAGE_CHANGED");if(manifest.resources.all{validFile(File(dir,it.sha),it)}){
            if(expectedClips!=null)checkClips(OfflineProjection.read(manifest,File(dir,manifest.documentSha).readBytes()),expectedClips)
            if(receipt.serverInstanceId!=null && existing.serverInstanceId==null){val projection=OfflineProjection.read(manifest,File(dir,manifest.documentSha).readBytes());handle.db.runInTransaction{bind(dao,receipt.serverInstanceId);dao.bindPackage(existing.id,receipt.serverInstanceId);insertStates(dao,projection.states)}}
            offRequire(receipt.serverInstanceId==null || existing.serverInstanceId==null || existing.serverInstanceId==receipt.serverInstanceId,"OFFLINE_INSTANCE_CHANGED");prune(dao,dir);return@access dao.pack(existing.id)!!}}
        prune(dao,dir)
        offRequire(dao.topic(receipt.topicId)!=null || dao.packages().size<5,"OFFLINE_CACHE_FULL")
        val missing=manifest.resources.filter{r->dao.resource(r.sha)==null}.sumOf{it.size}
        offRequire(dao.resourceBytes()+missing<=256L*1024*1024,"OFFLINE_CACHE_FULL")
        val staging=File(dir,"stage-${UUID.randomUUID()}");offRequire(staging.mkdir(),"OFFLINE_STORAGE_FAILED")
        try{
            val files=manifest.resources.associateWith{resource->
                val prior=File(dir,resource.sha);if(dao.resource(resource.sha)!=null && validFile(prior,resource))prior else {val file=File(staging,resource.sha);open(resource).use{input->copy(resource,input,file)};file}
            }
            val document=files.entries.single{it.key.sha==manifest.documentSha}.value.readBytes()
            val projection=OfflineProjection.read(manifest,document)
            if(expectedClips!=null)checkClips(projection,expectedClips)
            for(row in projection.rows.filter{it.kind=="VIDEO_CLIP"}){val clip=OfflineClip.read(JSONObject(row.payload));val file=files.entries.single{it.key.sha==clip.sha}.value;offRequire(kotlin.math.abs(offlineVideoDuration(file)-clip.duration)<=200,"OFFLINE_RESOURCE_CORRUPT")}
            val row=OfflinePackageRow(receipt.packageId,receipt.topicId,projection.title,receipt.revision,manifest.fingerprint,receipt.manifestSha,manifest.raw,projection.builtAt.toString(),clock.millis(),manifest.total,receipt.serverInstanceId)
            live()
            // File renames precede commit: crashes leave at most unreferenced bytes, never visible partial packages.
            for((resource,file)in files){val target=File(dir,resource.sha);if(file.canonicalFile==target.canonicalFile)continue;if(target.exists()){if(validFile(target,resource)){offRequire(file.delete(),"OFFLINE_STORAGE_FAILED")}else{offRequire(target.delete() && file.renameTo(target),"OFFLINE_STORAGE_FAILED")}}else offRequire(file.renameTo(target),"OFFLINE_STORAGE_FAILED")}
            handle.db.runInTransaction {
                live();receipt.serverInstanceId?.let{bind(dao,it)};val tombstone=dao.revocation(receipt.packageId);offRequire(tombstone==null || tombstone.serverInstanceId!=receipt.serverInstanceId || tombstone.revision<receipt.revision,"OFFLINE_SOURCE_REVOKED")
                dao.topic(receipt.topicId)?.let{dao.deletePackage(it.id)}
                dao.insertPackage(row)
                for(resource in manifest.resources){val old=dao.resource(resource.sha);if(old!=null)offRequire(old.kind==resource.kind && old.mime==resource.mime && old.size==resource.size);dao.insertResource(OfflineResourceRow(resource.sha,resource.kind,resource.mime,resource.size))}
                dao.insertRefs(manifest.resources.map{OfflineResourceRef(receipt.packageId,it.sha)});dao.insertRows(projection.rows)
                insertStates(dao,projection.states)
                dao.pruneStates()
            }
            prune(dao,dir);row
        }catch(e:Exception){runCatching{prune(dao,dir)};throw e}finally{staging.listFiles()?.forEach{file->offRequire(file.canonicalFile.parentFile==staging.canonicalFile,"OFFLINE_STORAGE_FAILED");file.delete()};staging.delete()}
    }
    fun cachedResource(sha:String):ByteArray?=access{dao,dir->offSha(sha);val r=dao.resource(sha)?:return@access null;val file=File(dir,sha);if(validFile(file,OfflineResource(r.sha,r.kind,r.mime,r.size)))file.readBytes() else null}
    fun resource(id:Long,sha:String):ByteArray=access{dao,dir->
        offSha(sha);val r=dao.ownedResource(id,sha)?:throw OfflineFailure("OFFLINE_RESOURCE_UNAVAILABLE");val descriptor=OfflineResource(r.sha,r.kind,r.mime,r.size);val file=File(dir,sha)
        if(!validFile(file,descriptor)){
            handle.db.runInTransaction{dao.deletePackage(id);dao.pruneStates()};prune(dao,dir);throw OfflineFailure("OFFLINE_RESOURCE_CORRUPT")
        }
        file.readBytes()
    }
    private fun checkClips(projection:OfflineProjection,expected:List<Long>){offRequire(projection.rows.filter{it.kind=="VIDEO_CLIP"}.map{it.sourceId!!}.sorted()==offlineClipIds(expected),"OFFLINE_SOURCE_CHANGED")}
    fun clipFile(row:OfflineContentRow)=access{dao,dir->
        offRequire(row.kind=="VIDEO_CLIP" && dao.row(row.id)?.let{it.packageId==row.packageId && it.payload==row.payload}==true,"OFFLINE_SOURCE_REVOKED")
        val clip=OfflineClip.read(JSONObject(row.payload));val r=dao.ownedResource(row.packageId,clip.sha)?:throw OfflineFailure("OFFLINE_SOURCE_REVOKED");val file=File(dir,clip.sha)
        offRequire(r.kind=="VIDEO_CLIP" && validFile(file,OfflineResource(r.sha,r.kind,r.mime,r.size)) && kotlin.math.abs(offlineVideoDuration(file)-clip.duration)<=200,"OFFLINE_RESOURCE_CORRUPT")
        OfflineLocalClip(android.net.Uri.fromFile(file),clip)
    }
    fun clipAllowed(row:OfflineContentRow)=access{dao,dir->val clip=OfflineClip.read(JSONObject(row.payload));val r=dao.ownedResource(row.packageId,clip.sha);r!=null && r.kind=="VIDEO_CLIP" && dao.row(row.id)?.let{it.packageId==row.packageId && it.payload==row.payload}==true && File(dir,clip.sha).isFile}
    fun clipsFor(hit:OfflineContentRow)=access{dao,dir->
        offRequire(dao.row(hit.id)==hit,"OFFLINE_SOURCE_REVOKED")
        var start=hit.startMs;var end=hit.endMs
        if(hit.kind=="CARD"){
            val segment=JSONObject(hit.payload).offLong("segment_id",1)
            val source=dao.packagedSegment(hit.packageId,segment)?:throw OfflineFailure("OFFLINE_SOURCE_REVOKED")
            offRequire(source.videoId==hit.videoId,"OFFLINE_SOURCE_REVOKED");start=source.startMs;end=source.endMs
        }
        val anchor=start
        dao.rows(hit.packageId,"VIDEO_CLIP",0,9).also{offRequire(it.size<=8)}.filter{it.videoId==hit.videoId}.mapNotNull{row->
            val clip=OfflineClip.read(JSONObject(row.payload));val resource=dao.ownedResource(hit.packageId,clip.sha)
            if(resource==null || resource.kind!="VIDEO_CLIP" || !File(dir,clip.sha).let{it.isFile && it.length()==resource.size})null else OfflineClipLink.match(row,start,end)
        }.sortedWith(compareBy<OfflineClipLink>{it.coverage=="PARTIAL"}.thenBy{if(anchor==null)0L else it.seekSourceMs-anchor}.thenBy{it.coveredStartMs}.thenBy{it.row.id})
    }
    /** Cache eviction is not remote deletion and must never silently discard unsent review events. */
    fun remove(id:Long)=access{dao,dir->offRequire(id>0);handle.db.runInTransaction{dao.deletePackage(id);dao.pruneStates()};prune(dao,dir)}
    private fun checkBinding(dao:OfflineDao,instance:String){offInstance(instance);val old=dao.binding();offRequire(old==null || old.instanceId==instance,"OFFLINE_INSTANCE_CHANGED")}
    private fun bind(dao:OfflineDao,instance:String){checkBinding(dao,instance);if(dao.binding()==null)dao.binding(OfflineBinding(instanceId=instance))}
    private fun insertStates(dao:OfflineDao,states:List<OfflineCardState>){for(state in states){val old=dao.state(state.cardId);if(old?.serverInstanceId!=null && state.serverInstanceId==null)continue;if(old==null || old.serverInstanceId!=state.serverInstanceId || (state.cardRevision?:0)>(old.cardRevision?:0) || state.cardRevision==old.cardRevision && state.asOf>=old.asOf)dao.state(state)}}
    private fun revokeRows(dao:OfflineDao,id:Long,revision:Long,instance:String?){val old=dao.revocation(id);if(old==null || old.serverInstanceId!=instance || old.revision<revision)dao.revoke(OfflineRevocation(id,revision,instance));val p=dao.pack(id);if(p!=null && p.serverInstanceId==instance && p.revision<=revision)dao.deletePackage(id)}
    fun revoke(id:Long,revision:Long)=access{dao,dir->offRequire(id>0 && revision>0 && revision<Long.MAX_VALUE);handle.db.runInTransaction{revokeRows(dao,id,revision,dao.pack(id)?.serverInstanceId?:dao.binding()?.instanceId);dao.pruneStates()};prune(dao,dir)}
    fun revokeBound(id:Long,revision:Long,instance:String)=access{dao,dir->offRequire(id>0 && revision>0 && revision<Long.MAX_VALUE);handle.db.runInTransaction{bind(dao,instance);revokeRows(dao,id,revision,instance);dao.pruneStates()};prune(dao,dir)}
    fun frameForCard(row:OfflineContentRow,at:Long)=access{dao,_->offRequire(dao.row(row.id)==row && row.kind=="CARD");dao.frame(row.packageId,row.videoId,at)}
    fun binding()=access{dao,_->dao.binding()}
    fun queued(limit:Int=32)=access{dao,_->offRequire(limit in 1..32);dao.queued(limit)}
    fun deliveries(limit:Int=100)=access{dao,_->offRequire(limit in 1..100);dao.deliveries(limit)}
    fun deliveryFor(ids:List<String>)=access{dao,_->offRequire(ids.size<=64);dao.deliveryFor(ids)}
    fun blockedCount()=access{dao,_->dao.blockedCount()}
    fun cardEvents(card:Long)=access{dao,_->dao.cardEvents(card)}
    fun cachedCards(instance:String,after:Long,limit:Int=64)=access{dao,_->checkBinding(dao,instance);offRequire(after>=0 && limit in 1..64);dao.cardIds(instance,after,limit)}
    fun blockInstance(instance:String,code:String)=access{dao,_->offRequire(dao.binding()?.instanceId==instance,"OFFLINE_INSTANCE_CHANGED");dao.blockInstance(instance,code,clock.millis());syncStatus(instance,code)}
    fun retryEvent(id:String)=access{dao,_->val e=dao.event(id)?:throw OfflineFailure("OFFLINE_EVENT_UNAVAILABLE");offRequire(e.serverInstanceId!=null,"OFFLINE_INSTANCE_UNBOUND");dao.delivery(OfflineReviewDelivery(id,"PENDING",null,clock.millis()))}
    fun discardEvent(id:String)=access{dao,_->dao.removeEvent(id)}
    fun syncStatus(instance:String,code:String?,cursor:Long?=null)=access{dao,_->val b=dao.binding()?:throw OfflineFailure("OFFLINE_INSTANCE_UNBOUND");offRequire(b.instanceId==instance,"OFFLINE_INSTANCE_CHANGED");dao.binding(b.copy(lastSyncedAt=if(code==null)clock.millis() else b.lastSyncedAt,lastCode=code,stateCursor=cursor?:b.stateCursor))}
    /** Event body never changes after enqueue; the delivery journal alone holds retry/conflict state. */
    fun enqueue(card:Long,revision:Long,rating:String,reviewedAt:Instant=clock.instant().truncatedTo(ChronoUnit.MILLIS),eventId:String=UUID.randomUUID().toString()):OfflineReviewEvent=access{dao,_->saveEvent(dao,dao.card(card),card,revision,rating,reviewedAt,eventId)}
    fun grade(row:OfflineContentRow,rating:String,eventId:String,reviewedAt:Instant=clock.instant().truncatedTo(ChronoUnit.MILLIS))=access{dao,_->val current=dao.row(row.id);offRequire(current==row && row.kind=="CARD","OFFLINE_CARD_CHANGED");val c=JSONObject(row.payload);offRequire(dao.cardEvents(c.offLong("id",1)).none{it.eventId!=eventId && it.cardRevision==c.offLong("revision",1)},"OFFLINE_CARD_PENDING");val p=dao.pack(row.packageId)?:throw OfflineFailure("OFFLINE_CARD_UNAVAILABLE");offRequire(p.serverInstanceId!=null,"OFFLINE_INSTANCE_UNBOUND");saveEvent(dao,current,c.offLong("id",1),c.offLong("revision",1),rating,reviewedAt,eventId)}
    private fun saveEvent(dao:OfflineDao,content:OfflineContentRow?,card:Long,revision:Long,rating:String,at:Instant,id:String):OfflineReviewEvent {
        offRequire(card>0 && revision>0 && revision<Long.MAX_VALUE && rating in setOf("AGAIN","HARD","GOOD","EASY") && at==at.truncatedTo(ChronoUnit.MILLIS) && !at.isAfter(clock.instant().plusSeconds(300)),"OFFLINE_REVIEW_INVALID");offInstance(id)
        val prior=dao.event(id)
        if(prior!=null){offRequire(prior.cardId==card && prior.cardRevision==revision && prior.rating==rating && Instant.parse(prior.reviewedAt)==at,"OFFLINE_EVENT_CHANGED");return prior}
        val row=content?:throw OfflineFailure("OFFLINE_CARD_UNAVAILABLE");val pack=dao.pack(row.packageId)?:throw OfflineFailure("OFFLINE_CARD_UNAVAILABLE");val state=dao.state(card)?:throw OfflineFailure("OFFLINE_CARD_UNAVAILABLE")
        offRequire(state.availability=="AVAILABLE" && state.cardRevision==revision && JSONObject(row.payload).offLong("revision",1)==revision && state.serverInstanceId==pack.serverInstanceId,"OFFLINE_CARD_CHANGED")
        val payload=JSONObject(state.payload);offRequire(payload.offText("evidenceStatus")=="CURRENT","OFFLINE_EVIDENCE_CHANGED");offRequire(!payload.isNull("memory") && payload.getJSONObject("memory").offText("algorithmVersion")==OFFLINE_ALGORITHM,"OFFLINE_SCHEDULER_VERSION");offRequire(dao.eventCount()<10000,"OFFLINE_OUTBOX_FULL")
        pack.serverInstanceId?.let{checkBinding(dao,it)}
        val event=OfflineReviewEvent(id,card,revision,rating,at.toString(),OFFLINE_ALGORITHM,clock.millis(),pack.serverInstanceId)
        handle.db.runInTransaction{dao.enqueue(event);dao.delivery(OfflineReviewDelivery(id,if(event.serverInstanceId==null)"LEGACY" else "PENDING",if(event.serverInstanceId==null)"OFFLINE_INSTANCE_UNBOUND" else null,clock.millis()))};return event
    }
    /** Validate the complete network reply before calling this atomic local publication. No network under the lock. */
    fun applySync(instance:String,acks:List<JSONObject>,updates:List<OfflineReviewDelivery>,snapshot:OfflineSnapshot?=null)=access{dao,dir->
        offRequire(dao.binding()?.instanceId==instance,"OFFLINE_INSTANCE_CHANGED")
        handle.db.runInTransaction{
            for(r in acks){val id=r.offText("eventId");val e=dao.event(id)?:continue;offRequire(e.serverInstanceId==instance,"OFFLINE_INSTANCE_CHANGED");OfflineReviewProtocol.receipt(e,r.getJSONObject("receipt"));acknowledgeConfirmed(id,OFFLINE_REVIEW_VERSION,r)}
            for(update in updates){val e=dao.event(update.eventId)?:continue;offRequire(e.serverInstanceId==instance && update.state in setOf("PENDING","RETRY","BLOCKED"),"OFFLINE_SYNC_INVALID");dao.delivery(update)}
            for(next in snapshot?.cards.orEmpty()){
                offRequire(next.serverInstanceId==instance,"OFFLINE_INSTANCE_CHANGED");val old=dao.state(next.cardId)
                if(old?.serverInstanceId==instance && (old.cardRevision?:0)> (next.cardRevision?:Long.MAX_VALUE))continue
                if(old?.serverInstanceId==instance && next.asOf<old.asOf && (next.cardRevision==null || (next.cardRevision?:0)<=(old.cardRevision?:0)))continue
                if(old?.serverInstanceId==instance && old.cardRevision==next.cardRevision && next.availability=="AVAILABLE" && JSONObject(next.payload).optString("evidenceStatus")=="CURRENT"){
                    val previousMemory=JSONObject(old.payload).optJSONObject("memory");val nextMemory=JSONObject(next.payload).optJSONObject("memory")
                    if(previousMemory!=null && nextMemory!=null && previousMemory.optLong("revision")>nextMemory.optLong("revision"))continue
                }
                val packs=dao.cardPackages(next.cardId,instance)
                val invalid=next.availability!="AVAILABLE" || JSONObject(next.payload).offMaybeText("evidenceStatus")!="CURRENT"
                val changed=packs.any{p->dao.packagedCard(p.id,next.cardId)?.let{JSONObject(it.payload).offLong("revision",1)!=next.cardRevision}?:false}
                if(invalid || changed){for(p in packs)revokeRows(dao,p.id,Math.addExact(p.revision,1),instance)}else if(packs.isNotEmpty())dao.state(next)
            }
            dao.pruneStates()
        };prune(dao,dir)
    }
    fun acknowledgeConfirmed(eventId:String,version:String,result:JSONObject)=access{dao,_->
        offRequire(version==OFFLINE_REVIEW_VERSION,"OFFLINE_RECEIPT_INVALID")
        result.offKeys("eventId","cardId","status","acknowledged","retryable","errorCode","receipt")
        offRequire(result.offText("eventId")==eventId && result.offText("status") in setOf("APPLIED","REUSED") && result.offBool("acknowledged") && !result.offBool("retryable") && result.isNull("errorCode"),"OFFLINE_RECEIPT_INVALID")
        val receipt=result.getJSONObject("receipt");receipt.offKeys("eventId","serverEventId","cardId","cardRevision","rating","reviewedAt","clientReviewedAt","receivedAt","algorithmVersion","sequenceNo")
        receipt.offLong("serverEventId",1);receipt.offLong("sequenceNo",1);receipt.offLong("cardId",1);receipt.offLong("cardRevision",1)
        offRequire(receipt.offText("eventId")==eventId && result.offLong("cardId",1)==receipt.offLong("cardId",1) && receipt.offText("algorithmVersion")==OFFLINE_ALGORITHM && receipt.offText("rating") in setOf("AGAIN","HARD","GOOD","EASY"),"OFFLINE_RECEIPT_INVALID")
        Instant.parse(receipt.offText("reviewedAt"));Instant.parse(receipt.offText("receivedAt"));Instant.parse(receipt.offText("clientReviewedAt"))
        val current=dao.event(eventId)
        if(current!=null){offRequire(receipt.offText("eventId")==current.eventId && result.offLong("cardId",1)==current.cardId && receipt.offLong("cardId",1)==current.cardId && receipt.offLong("cardRevision",1)==current.cardRevision && receipt.offText("rating")==current.rating && receipt.offText("algorithmVersion")==current.algorithmVersion && Instant.parse(receipt.offText("clientReviewedAt"))==Instant.parse(current.reviewedAt),"OFFLINE_RECEIPT_INVALID");dao.removeEvent(eventId)}
    }
    fun close()=synchronized(lock){if(handles[scope]===handle){handle.db.close();handles.remove(scope)};Unit}
    private fun copy(resource:OfflineResource,input:InputStream,file:File){
        val digest=MessageDigest.getInstance("SHA-256");var count=0L;val buf=ByteArray(32768)
        FileOutputStream(file).use{out->while(true){val n=input.read(buf);if(n<0)break;if(n==0)continue;count+=n;offRequire(count<=resource.size,"OFFLINE_RESOURCE_CORRUPT");out.write(buf,0,n);digest.update(buf,0,n)};out.fd.sync()}
        val sha=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)};offRequire(count==resource.size && sha==resource.sha,"OFFLINE_RESOURCE_CORRUPT")
        if(resource.kind=="FRAME"){
            val bytes=file.readBytes();offRequire(bytes.size>=4 && bytes[0]==0xff.toByte() && bytes[1]==0xd8.toByte() && bytes[bytes.size-2]==0xff.toByte() && bytes.last()==0xd9.toByte(),"OFFLINE_RESOURCE_CORRUPT")
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds);offRequire(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192 && bounds.outWidth.toLong()*bounds.outHeight<=16_000_000,"OFFLINE_RESOURCE_CORRUPT")
        }
    }
    private fun validFile(file:File,r:OfflineResource):Boolean {
        if(!file.isFile || file.canonicalFile.parentFile!=handle.dir.canonicalFile || file.length()!=r.size)return false
        return runCatching{val digest=MessageDigest.getInstance("SHA-256");FileInputStream(file).use{input->val b=ByteArray(32768);while(true){val n=input.read(b);if(n<0)break;digest.update(b,0,n)}};digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==r.sha}.getOrDefault(false)
    }
    private fun prune(dao:OfflineDao,dir:File){
        val orphans=dao.orphans();for(r in orphans){val file=File(dir,r.sha);offRequire(file.canonicalFile.parentFile==dir.canonicalFile,"OFFLINE_STORAGE_FAILED");if(file.exists())offRequire(file.delete(),"OFFLINE_STORAGE_FAILED")};dao.deleteOrphans()
        for(stage in dir.listFiles().orEmpty().filter{it.name.matches(Regex("stage-[a-f0-9-]{36}"))}){offRequire(stage.canonicalFile.parentFile==dir.canonicalFile,"OFFLINE_STORAGE_FAILED");offRequire(stage.deleteRecursively(),"OFFLINE_STORAGE_FAILED")}
        // Also recover pre-commit file renames left by a crash. No visible package references these files.
        for(file in dir.listFiles().orEmpty().filter{it.name.matches(Regex("[a-f0-9]{64}"))})if(dao.resource(file.name)==null){offRequire(file.canonicalFile.parentFile==dir.canonicalFile,"OFFLINE_STORAGE_FAILED");file.delete()}
    }
    companion object {
        internal const val NAME="offline_library_v1"
        internal val KINDS=setOf("VIDEO_CLIP","VIDEO","SEGMENT","TRANSCRIPT","EVIDENCE","FRAME","CARD","CONCEPT","RELATION")
        private val lock=Any();private data class Handle(val db:OfflineDatabase,val dir:File,val epoch:String)
        private val handles=mutableMapOf<String,Handle>()
        private fun preferences(c:Context)=c.getSharedPreferences(NAME,Context.MODE_PRIVATE)
        private fun root(c:Context)=File(c.noBackupFilesDir,"offline_library_v1").also{offRequire(it.mkdirs() || it.isDirectory,"OFFLINE_STORAGE_FAILED");offRequire(it.canonicalFile.parentFile==c.noBackupFilesDir.canonicalFile,"OFFLINE_STORAGE_FAILED")}
        fun clearAll(context:Context)=synchronized(lock){
            val c=context.applicationContext;offRequire(preferences(c).edit().clear().putString("epoch",UUID.randomUUID().toString()).putBoolean("cleanupPending",true).commit(),"OFFLINE_STORAGE_FAILED")
            handles.values.forEach{it.db.close()};handles.clear()
            for(name in c.databaseList().filter{it.matches(Regex("offline_v1_[a-f0-9]{64}\\.db"))})offRequire(c.deleteDatabase(name),"OFFLINE_STORAGE_FAILED")
            val root=root(c);for(dir in root.listFiles().orEmpty()){offRequire(dir.name.matches(Regex("[a-f0-9]{64}")) && dir.canonicalFile.parentFile==root.canonicalFile,"OFFLINE_STORAGE_FAILED");offRequire(dir.deleteRecursively(),"OFFLINE_STORAGE_FAILED")}
            offRequire(preferences(c).edit().putBoolean("cleanupPending",false).commit(),"OFFLINE_STORAGE_FAILED")
        }
    }
}
