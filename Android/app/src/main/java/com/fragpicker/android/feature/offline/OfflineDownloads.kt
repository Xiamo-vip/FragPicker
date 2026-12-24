package com.fragpicker.android.feature.offline

import android.content.Context
import androidx.work.WorkManager
import org.json.JSONArray
import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.util.UUID

/** Durable intents, not credentials or knowledge. Every chunk/activation is fenced against pause/logout. */
internal class OfflineDownloads(context:Context,val owner:Long,val base:String,expectedEpoch:String?=null){
    private val context=context.applicationContext
    val scope:String
    val epoch:String
    private val prefs=this.context.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    init{offRequire(owner>0 && base.length<=2000);val u=URI(base.trimEnd('/')).normalize();offRequire(u.scheme in listOf("http","https") && u.host!=null && u.userInfo==null && u.query==null && u.fragment==null)
        val port=if(u.port==-1 || u.scheme=="https" && u.port==443 || u.scheme=="http" && u.port==80)"" else ":${u.port}"
        scope=offHash((u.scheme+"://"+u.host.lowercase(java.util.Locale.ROOT)+port+u.rawPath.orEmpty().trimEnd('/')+"|"+owner).toByteArray())
        synchronized(lock){epoch=prefs.getString("epoch","initial")!!;offRequire(expectedEpoch==null || expectedEpoch==epoch,"OFFLINE_SESSION_CHANGED")}
    }
    private fun live(){offRequire(prefs.getString("epoch","initial")==epoch,"OFFLINE_SESSION_CHANGED")}
    fun tasks():List<OfflineDownload> = synchronized(lock){live();val raw=prefs.getString("$scope:tasks",null)?:return@synchronized emptyList();val j=OfflineJson.read(raw.toByteArray(),160000);j.offKeys("tasks");val a=j.offArray("tasks",20);val result=(0 until a.length()).map{OfflineDownload.read(a.getJSONObject(it))};offRequire(result.map{it.nonce}.distinct().size==result.size);result}
    private fun write(values:List<OfflineDownload>){offRequire(values.size<=20);val a=JSONArray();values.forEach{a.put(it.json())};offRequire(prefs.edit().putString("$scope:tasks",org.json.JSONObject().put("tasks",a).toString()).commit(),"OFFLINE_STORAGE_FAILED")}
    fun create(p:OfflinePreview,wifi:Boolean):OfflineDownload=synchronized(lock){live();var values=tasks();offRequire(values.none{it.topic==p.topicId && (it.active || it.state=="PAUSED")},"OFFLINE_ALREADY_QUEUED");offRequire(values.count{it.active || it.state=="PAUSED"}<5,"OFFLINE_QUEUE_FULL");if(values.size>=20)values=values.filter{it.active || it.state=="PAUSED"}.take(19)
        val t=OfflineDownload(uuid(),uuid(),uuid(),p.topicId,p.title,p.images,p.fingerprint,wifi,clips=p.clips);write(values+t);t}
    fun change(nonce:String,action:String):OfflineDownload=synchronized(lock){live();val values=tasks();val old=values.single{it.nonce==nonce};val state=when(action){"pause"->{offRequire(old.active);"PAUSED"};"resume"->{offRequire(old.state in setOf("PAUSED","FAILED"));offRequire(values.count{it.active || it.state=="PAUSED"}<5 || old.state=="PAUSED","OFFLINE_QUEUE_FULL");"QUEUED"};"cancel"->{offRequire(old.state!="CANCELLED");"CANCELLED"};else->throw OfflineFailure("OFFLINE_INVALID_ACTION")};val next=old.copy(generation=uuid(),state=state,error=null);write(values.map{if(it.nonce==nonce)next else it});active.remove("$scope:$nonce");if(action=="cancel")erase(nonce);next}
    fun claim(nonce:String,generation:String):OfflineTransferLease?=synchronized(lock){live();val t=tasks().singleOrNull{it.nonce==nonce && it.generation==generation && it.active}?:return@synchronized null;val key="$scope:$nonce";if(active.containsKey(key))return@synchronized null;val token=uuid();active[key]=token;OfflineTransferLease(t,token)}
    fun check(l:OfflineTransferLease)=synchronized(lock){live();offRequire(active["$scope:${l.task.nonce}"]==l.token && tasks().any{it.nonce==l.task.nonce && it.generation==l.task.generation && it.active},"OFFLINE_INTERRUPTED")}
    fun update(l:OfflineTransferLease,change:(OfflineDownload)->OfflineDownload):OfflineDownload=synchronized(lock){check(l);val values=tasks();val old=values.single{it.nonce==l.task.nonce};val n=change(old);offRequire(n.copy(state=old.state,serverId=old.serverId,bytes=old.bytes,total=old.total,error=old.error)==old);write(values.map{if(it.nonce==old.nonce)n else it});n}
    fun release(l:OfflineTransferLease)=synchronized(lock){if(active["$scope:${l.task.nonce}"]==l.token)active.remove("$scope:${l.task.nonce}");Unit}
    private fun dir(nonce:String):File{offRequire(runCatching{UUID.fromString(nonce).toString()==nonce && nonce.length==36}.getOrDefault(false));val parent=File(root(context),scope);offRequire(parent.mkdirs() || parent.isDirectory);offRequire(parent.canonicalFile.parentFile==root(context).canonicalFile);return File(parent,nonce).also{offRequire(it.mkdirs() || it.isDirectory);offRequire(it.canonicalFile.parentFile==parent.canonicalFile)}}
    fun part(l:OfflineTransferLease,sha:String):File=synchronized(lock){check(l);offSha(sha);File(dir(l.task.nonce),"$sha.part")}
    fun append(l:OfflineTransferLease,sha:String,offset:Long,bytes:ByteArray,count:Int)=synchronized(lock){check(l);offRequire(count in 1..32768 && offset>=0 && offset+count<=16L*1024*1024);val f=part(l,sha);offRequire((if(f.exists())f.length() else 0)==offset,"OFFLINE_TRANSFER_CHANGED");RandomAccessFile(f,"rw").use{it.seek(offset);it.write(bytes,0,count)}}
    fun truncate(l:OfflineTransferLease,sha:String)=synchronized(lock){check(l);part(l,sha).delete();Unit}
    fun <T> publish(l:OfflineTransferLease,block:()->T):T=synchronized(lock){check(l);val result=block();update(l){it.copy(state="COMPLETE",error=null,bytes=it.total)};active.remove("$scope:${l.task.nonce}");erase(l.task.nonce);result}
    fun cursor():Long=synchronized(lock){live();prefs.getLong("$scope:cursor",0).also{offRequire(it>=0)}}
    fun advance(expected:Long,next:Long)=synchronized(lock){live();offRequire(next>=expected && cursor()==expected,"OFFLINE_CURSOR_CHANGED");offRequire(prefs.edit().putLong("$scope:cursor",next).commit())}
    fun <T> owned(block:()->T):T=synchronized(lock){live();block()}
    fun reset()=synchronized(lock){live();offRequire(prefs.edit().remove("$scope:tasks").remove("$scope:cursor").commit());active.keys.removeAll{it.startsWith("$scope:")};runCatching{WorkManager.getInstance(context).cancelAllWorkByTag("offline_scope_$scope")};val dir=File(root(context),scope);if(dir.exists()){offRequire(dir.canonicalFile.parentFile==root(context).canonicalFile);offRequire(dir.deleteRecursively())}}
    private fun erase(nonce:String){val parent=File(root(context),scope);val d=File(parent,nonce);if(d.exists()){offRequire(d.canonicalFile.parentFile==parent.canonicalFile && parent.canonicalFile.parentFile==root(context).canonicalFile);offRequire(d.deleteRecursively(),"OFFLINE_STORAGE_FAILED")}}
    companion object{
        const val NAME="offline_downloads_v1";const val TAG="offline_downloads"
        private val lock=Any();private val active=mutableMapOf<String,String>();private fun uuid()=UUID.randomUUID().toString()
        private fun root(c:Context)=File(c.noBackupFilesDir,"offline_downloads_v1").also{offRequire(it.mkdirs() || it.isDirectory);offRequire(it.canonicalFile.parentFile==c.noBackupFilesDir.canonicalFile)}
        fun clearAll(context:Context)=synchronized(lock){val c=context.applicationContext;val p=c.getSharedPreferences(NAME,0);offRequire(p.edit().clear().putString("epoch",uuid()).commit());active.clear();runCatching{WorkManager.getInstance(c).cancelAllWorkByTag(TAG)};val root=root(c);for(dir in root.listFiles().orEmpty()){offRequire(dir.name.matches(Regex("[a-f0-9]{64}")) && dir.canonicalFile.parentFile==root.canonicalFile);offRequire(dir.deleteRecursively())}}
    }
}
