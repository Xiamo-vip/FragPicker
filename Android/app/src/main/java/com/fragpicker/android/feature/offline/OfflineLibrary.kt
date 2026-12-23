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
internal class OfflineLibrary(context:Context,owner:Long,base:String,private val clock:Clock=Clock.systemUTC()) {
    private val context=context.applicationContext
    internal val scope:String
    private val epoch:String
    private val handle:Handle
    init {
        offRequire(owner>0 && base.length<=2000,"OFFLINE_PROFILE_INVALID");val u=URI(base.trimEnd('/')).normalize()
        offRequire(u.scheme in listOf("http","https") && u.host!=null && u.userInfo==null && u.query==null && u.fragment==null,"OFFLINE_PROFILE_INVALID")
        val port=if(u.port==-1 || u.scheme=="https" && u.port==443 || u.scheme=="http" && u.port==80)"" else ":${u.port}"
        scope=offHash((u.scheme+"://"+u.host.lowercase(java.util.Locale.ROOT)+port+u.rawPath.orEmpty().trimEnd('/')+"|"+owner).toByteArray())
        synchronized(lock){offRequire(!preferences(this.context).getBoolean("cleanupPending",false),"OFFLINE_CLEANUP_REQUIRED");epoch=preferences(this.context).getString("epoch","initial")!!;handle=handles.getOrPut(scope){
            val root=root(this.context);val dir=File(root,scope);offRequire(dir.mkdirs() || dir.isDirectory,"OFFLINE_STORAGE_FAILED");offRequire(dir.canonicalFile.parentFile==root.canonicalFile,"OFFLINE_STORAGE_FAILED")
            val db=Room.databaseBuilder(this.context,OfflineDatabase::class.java,"offline_v1_$scope.db").build();Handle(db,dir,epoch)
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
    fun search(query:String,packageId:Long?=null,after:Long=0,limit:Int=50)=access{dao,_->
        offRequire((packageId==null || packageId>0) && after>=0 && limit in 1..100,"OFFLINE_QUERY_INVALID");val q=OfflineTokens.query(query);val p=q.patterns
        dao.search(q.match,packageId,after,limit,p[0],p[1],p[2],p[3],p[4],p[5],p[6],p[7])
    }
    fun cardState(card:Long)=access{dao,_->offRequire(card>0);dao.state(card)}
    fun pending(limit:Int=32)=access{dao,_->offRequire(limit in 1..64);dao.events(limit)}

    /** Only verified resources are published; metadata/FTS/ref replacement is one Room transaction. */
    fun install(receipt:OfflineInstall,manifestBytes:ByteArray,open:(OfflineResource)->InputStream)=access{dao,dir->
        val manifest=OfflineManifest.read(receipt,manifestBytes)
        offRequire((dao.revocation(receipt.packageId)?.revision?:0)<receipt.revision,"OFFLINE_SOURCE_REVOKED")
        val existing=dao.pack(receipt.packageId)
        if(existing!=null){offRequire(existing.manifestSha==receipt.manifestSha && existing.revision==receipt.revision,"OFFLINE_PACKAGE_CHANGED");if(manifest.resources.all{validFile(File(dir,it.sha),it)}){prune(dao,dir);return@access existing}}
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
            val row=OfflinePackageRow(receipt.packageId,receipt.topicId,projection.title,receipt.revision,manifest.fingerprint,receipt.manifestSha,manifest.raw,projection.builtAt.toString(),clock.millis(),manifest.total)
            live()
            // File renames precede commit: crashes leave at most unreferenced bytes, never visible partial packages.
            for((resource,file)in files){val target=File(dir,resource.sha);if(file.canonicalFile==target.canonicalFile)continue;if(target.exists()){if(validFile(target,resource)){offRequire(file.delete(),"OFFLINE_STORAGE_FAILED")}else{offRequire(target.delete() && file.renameTo(target),"OFFLINE_STORAGE_FAILED")}}else offRequire(file.renameTo(target),"OFFLINE_STORAGE_FAILED")}
            handle.db.runInTransaction {
                live();val tombstone=dao.revocation(receipt.packageId);offRequire(tombstone==null || tombstone.revision<receipt.revision,"OFFLINE_SOURCE_REVOKED")
                dao.topic(receipt.topicId)?.let{dao.deletePackage(it.id)}
                dao.insertPackage(row)
                for(resource in manifest.resources){val old=dao.resource(resource.sha);if(old!=null)offRequire(old.kind==resource.kind && old.mime==resource.mime && old.size==resource.size);dao.insertResource(OfflineResourceRow(resource.sha,resource.kind,resource.mime,resource.size))}
                dao.insertRefs(manifest.resources.map{OfflineResourceRef(receipt.packageId,it.sha)});dao.insertRows(projection.rows)
                for(state in projection.states){val old=dao.state(state.cardId);if(old==null || (state.cardRevision?:0)>(old.cardRevision?:0) || state.cardRevision==old.cardRevision && state.asOf>=old.asOf)dao.state(state)}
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
    /** Cache eviction is not remote deletion and must never silently discard unsent review events. */
    fun remove(id:Long)=access{dao,dir->offRequire(id>0);handle.db.runInTransaction{dao.deletePackage(id);dao.pruneStates()};prune(dao,dir)}
    fun revoke(id:Long,revision:Long)=access{dao,dir->
        offRequire(id>0 && revision>0 && revision<Long.MAX_VALUE)
        handle.db.runInTransaction{val old=dao.revocation(id);if(old==null || old.revision<revision){dao.revoke(OfflineRevocation(id,revision));val p=dao.pack(id);if(p!=null && p.revision<=revision)dao.deletePackage(id);dao.pruneStates()}};prune(dao,dir)
    }
    /** Immutable event UUID is written before UI acknowledgement; only server-confirmed matching receipts remove it. */
    fun enqueue(card:Long,revision:Long,rating:String,reviewedAt:Instant=clock.instant().truncatedTo(ChronoUnit.MILLIS),eventId:String=UUID.randomUUID().toString()):OfflineReviewEvent=access{dao,_->
        offRequire(card>0 && revision>0 && revision<Long.MAX_VALUE && rating in setOf("AGAIN","HARD","GOOD","EASY") && reviewedAt==reviewedAt.truncatedTo(ChronoUnit.MILLIS) && !reviewedAt.isAfter(clock.instant().plusSeconds(300)),"OFFLINE_REVIEW_INVALID")
        offRequire(runCatching{UUID.fromString(eventId).toString()==eventId && eventId.length==36}.getOrDefault(false),"OFFLINE_REVIEW_INVALID")
        val event=OfflineReviewEvent(eventId,card,revision,rating,reviewedAt.toString(),OFFLINE_ALGORITHM,clock.millis())
        var saved:OfflineReviewEvent?=null
        handle.db.runInTransaction {
            val old=dao.event(eventId)
            if(old!=null){offRequire(old.copy(createdAt=event.createdAt)==event,"OFFLINE_EVENT_CHANGED");saved=old}
            else{val content=dao.card(card)?:throw OfflineFailure("OFFLINE_CARD_UNAVAILABLE");val state=dao.state(card)?:throw OfflineFailure("OFFLINE_CARD_UNAVAILABLE");val payload=JSONObject(content.payload);offRequire(state.availability=="AVAILABLE" && state.cardRevision==revision && payload.offLong("revision",1)==revision,"OFFLINE_CARD_CHANGED");val s=JSONObject(state.payload);offRequire(!s.isNull("memory") && s.getJSONObject("memory").offText("algorithmVersion")==OFFLINE_ALGORITHM,"OFFLINE_SCHEDULER_VERSION");offRequire(dao.eventCount()<10000,"OFFLINE_OUTBOX_FULL");dao.enqueue(event);saved=event}
        };saved!!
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
        internal val KINDS=setOf("VIDEO","SEGMENT","TRANSCRIPT","EVIDENCE","FRAME","CARD","CONCEPT","RELATION")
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
