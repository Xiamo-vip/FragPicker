package com.fragpicker.android.feature.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.time.Clock
import java.time.Instant
import java.util.UUID

internal interface ExportJournal{fun pending():ExportPending?;fun put(p:ExportPending);fun acknowledge(p:ExportPending);fun discard()}
internal data class ExportDelivery(val id:String,val mode:String,val meta:ExportMeta,val uri:String?=null,val grants:Int=0){
    init{exUuid(id);require(mode in setOf("SAVE","SHARE") && meta.downloadable && grants in 0..3 && (uri!=null || grants==0) && (mode!="SHARE" || uri==null));uri?.let{require(it.length<=4096 && Uri.parse(it).scheme=="content" && !Uri.parse(it).authority.isNullOrBlank() && Uri.parse(it).fragment==null)}}
    fun json()=JSONObject().put("id",id).put("mode",mode).put("meta",meta.json()).put("uri",uri?:JSONObject.NULL).put("grants",grants).toString()
    override fun toString()="ExportDelivery[mode=$mode]"
    companion object{fun read(raw:String):ExportDelivery{require(raw.length<=10000);val j=JSONObject(raw);j.exFields("id","mode","meta","uri","grants");return ExportDelivery(j.exText("id"),j.exText("mode"),ExportMeta.read(j.getJSONObject("meta")),if(j.isNull("uri"))null else j.exText("uri"),j.exLong("grants",0).also{require(it<=3)}.toInt())}}
}
internal data class ExportSaved(val meta:ExportMeta,val uri:String,val grants:Int){
    init{ExportDelivery(UUID.randomUUID().toString(),"SAVE",meta,uri,grants);require(grants in 0..1)}
    fun json()=JSONObject().put("meta",meta.json()).put("uri",uri).put("grants",grants).toString()
    override fun toString()="ExportSaved[REDACTED]"
    companion object{fun read(raw:String):ExportSaved{require(raw.length<=10000);val j=JSONObject(raw);j.exFields("meta","uri","grants");return ExportSaved(ExportMeta.read(j.getJSONObject("meta")),j.exText("uri"),j.exLong("grants",0).also{require(it<=1)}.toInt())}}
}
internal data class ExportShare(val token:String,val scope:String,val epoch:Long,val meta:ExportMeta,val expires:Instant){
    init{exUuid(token);require(scope.length<=3000 && epoch>=0 && meta.downloadable && expires<=meta.expires!!)}
    val name get()="$token.${if(meta.format=="JSON")"json" else "zip"}"
    fun json()=JSONObject().put("token",token).put("scope",scope).put("epoch",epoch).put("meta",meta.json()).put("expires",expires.toString()).toString()
    override fun toString()="ExportShare[REDACTED]"
    companion object{fun read(raw:String):ExportShare{require(raw.length<=8000);val j=JSONObject(raw);j.exFields("token","scope","epoch","meta","expires");return ExportShare(j.exText("token"),j.exText("scope"),j.exLong("epoch",0),ExportMeta.read(j.getJSONObject("meta")),Instant.parse(j.exText("expires")))}}
}
internal data class ExportLease(val delivery:ExportDelivery,val token:String)

/** Private operation receipts only, never video/notes/file contents. Every async file write is epoch-fenced. */
internal class ExportStore(context:Context,owner:Long,base:String,private val clock:Clock=Clock.systemUTC()):ExportJournal {
    private val context=context.applicationContext
    private val prefs=this.context.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    internal val scope="${base.trimEnd('/')}:$owner"
    private val epoch=synchronized(lock){prefs.getLong("epoch",0)}
    init{require(owner>0 && base.length<=2000);val u=java.net.URI(base);require(u.scheme in listOf("http","https") && u.host!=null && u.userInfo==null && u.query==null && u.fragment==null)}
    private val requestKey get()="$scope:request"
    private val deliveryKey get()="$scope:delivery"
    private val savedKey get()="$scope:saved"
    internal fun live()=synchronized(lock){check(prefs.getLong("epoch",0)==epoch){"Export session changed"}}
    override fun pending()=synchronized(lock){live();prefs.getString(requestKey,null)?.let(ExportPending::read)}
    override fun put(p:ExportPending)=synchronized(lock){live();check(pending()==null || pending()==p);check(prefs.edit().putString(requestKey,p.json()).commit())}
    override fun acknowledge(p:ExportPending)=synchronized(lock){live();check(pending()==null || pending()==p);check(prefs.edit().remove(requestKey).commit())}
    override fun discard()=synchronized(lock){live();check(prefs.edit().remove(requestKey).commit())}
    fun delivery()=synchronized(lock){live();prefs.getString(deliveryKey,null)?.let(ExportDelivery::read)}
    fun saved()=synchronized(lock){live();prefs.getString(savedKey,null)?.let(ExportSaved::read)}
    fun prepare(meta:ExportMeta,mode:String):ExportDelivery=synchronized(lock){live();check(delivery()==null);check(meta.downloadable && meta.expires!!>clock.instant());val d=ExportDelivery(UUID.randomUUID().toString(),mode,meta);check(prefs.edit().putString(deliveryKey,d.json()).commit());d}
    fun attach(d:ExportDelivery,uri:Uri,flags:Int):ExportDelivery=synchronized(lock){live();check(delivery()==d && d.mode=="SAVE" && d.uri==null);require(flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION!=0);ExportDelivery(d.id,d.mode,d.meta,uri.toString(),0)
        var retained=0
        try{if(flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION!=0){val mask=flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION);try{context.contentResolver.takePersistableUriPermission(uri,mask);retained=mask}catch(_:SecurityException){}};val value=d.copy(uri=uri.toString(),grants=retained);check(prefs.edit().putString(deliveryKey,value.json()).commit());value}catch(e:Exception){release(context,uri.toString(),retained);throw e}
    }
    fun abandonDelivery()=synchronized(lock){live();val d=delivery();check(d==null || !active.containsKey(d.id));check(prefs.edit().remove(deliveryKey).commit());d?.let{release(context,it.uri,it.grants)}}
    fun claim(d:ExportDelivery):ExportLease=synchronized(lock){live();check(delivery()==d && !active.containsKey(d.id));val lease=ExportLease(d,UUID.randomUUID().toString());active[d.id]=lease.token;lease}
    fun check(lease:ExportLease)=synchronized(lock){live();check(delivery()==lease.delivery && active[lease.delivery.id]==lease.token){"Export transfer changed"}}
    fun release(lease:ExportLease)=synchronized(lock){if(active[lease.delivery.id]==lease.token)active.remove(lease.delivery.id);Unit}
    fun finish(lease:ExportLease,saved:ExportSaved?=null)=synchronized(lock){check(lease);val old=this.saved();val edit=prefs.edit().remove(deliveryKey);saved?.let{edit.putString(savedKey,it.json())};check(edit.commit());active.remove(lease.delivery.id)
        if(saved!=null){release(context,lease.delivery.uri,lease.delivery.grants and 2);if(old?.uri!=saved.uri)release(context,old?.uri,old?.grants?:0)}
    }
    fun stage(lease:ExportLease):File=synchronized(lock){check(lease);val dir=directory(context,"staging");val f=File(dir,"${lease.token}.part");check(f.canonicalFile.parentFile==dir.canonicalFile && f.createNewFile());f}
    fun publish(lease:ExportLease,file:File):ExportShare=synchronized(lock){check(lease);require(lease.delivery.mode=="SHARE");val m=lease.delivery.meta;check(file.canonicalFile.parentFile==directory(context,"staging").canonicalFile && file.name=="${lease.token}.part" && file.length()==m.size)
        prune();var entries=shares();while(entries.size>=3 || entries.sumOf{it.meta.size!!}+file.length()>96L*1024*1024){val first=entries.minByOrNull{it.expires}?:error("Export cache limit");erase(first);entries=shares()}
        val value=ExportShare(lease.token,scope,epoch,m,minOf(m.expires!!,clock.instant().plusSeconds(3600)));check(value.expires>clock.instant());val target=File(directory(context,"share"),value.name);check(!target.exists() && file.renameTo(target));try{check(prefs.edit().putString("share:${value.token}",value.json()).commit())}catch(e:Exception){target.delete();throw e};value
    }
    fun removeShare(s:ExportShare)=synchronized(lock){live();require(s.scope==scope);erase(s)}
    fun clearShares(job:Long?=null)=synchronized(lock){live();for(e in shares().filter{it.scope==scope && (job==null || it.meta.id==job)})erase(e)}
    fun prune()=synchronized(lock){live();for(e in shares().filter{it.expires<=clock.instant() || it.epoch!=epoch})erase(e);val dir=directory(context,"staging");dir.listFiles()?.filter{it.name.matches(Regex("[a-f0-9-]{36}\\.part")) && it.canonicalFile.parentFile==dir.canonicalFile && it.lastModified()<clock.millis()-3600000}?.forEach{it.delete()};Unit}
    private fun shares()=prefs.all.filterKeys{it.startsWith("share:")}.map{(_,v)->ExportShare.read(v as String)}
    private fun erase(e:ExportShare){check(prefs.edit().remove("share:${e.token}").commit());context.revokeUriPermission(shareUri(context,e),Intent.FLAG_GRANT_READ_URI_PERMISSION);val dir=directory(context,"share");val f=File(dir,e.name);check(f.canonicalFile.parentFile==dir.canonicalFile);f.delete()}
    companion object {
        internal const val NAME="knowledge_exports_local_v1"
        private val lock=Any();private val active=mutableMapOf<String,String>()
        internal fun directory(context:Context,kind:String):File{require(kind in setOf("share","staging"));val dir=File(context.cacheDir,"exports/$kind");check(dir.mkdirs() || dir.isDirectory);check(dir.canonicalPath.startsWith(context.cacheDir.canonicalPath+File.separator));return dir}
        internal fun shareUri(context:Context,e:ExportShare)=Uri.Builder().scheme("content").authority("${context.packageName}.exports").appendPath("export_share").appendPath(e.name).build()
        internal fun resolve(context:Context,uri:Uri):Pair<ExportShare,File> = synchronized(lock){
            require(uri.scheme=="content" && uri.authority=="${context.packageName}.exports" && uri.query==null && uri.fragment==null);val path=uri.pathSegments;require(path.size==2 && path[0]=="export_share" && path[1].matches(Regex("[a-f0-9-]{36}\\.(json|zip)")))
            val token=path[1].substringBefore('.');exUuid(token);val prefs=context.getSharedPreferences(NAME,Context.MODE_PRIVATE);val e=ExportShare.read(prefs.getString("share:$token",null)?:error("Export cache unavailable"));require(e.token==token && path[1]==e.name && e.epoch==prefs.getLong("epoch",0) && e.expires>Instant.now());val dir=directory(context,"share");val file=File(dir,e.name);require(file.canonicalFile.parentFile==dir.canonicalFile && file.isFile && file.length()==e.meta.size);e to file
        }
        internal fun release(context:Context,uri:String?,flags:Int){if(uri!=null && flags!=0)runCatching{context.contentResolver.releasePersistableUriPermission(Uri.parse(uri),flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))}}
        fun clearAll(context:Context)=synchronized(lock){
            val c=context.applicationContext;val p=c.getSharedPreferences(NAME,Context.MODE_PRIVATE);val values=p.all.values.filterIsInstance<String>();val grants=values.mapNotNull{runCatching{ExportDelivery.read(it)}.getOrNull()}.map{it.uri to it.grants}+values.mapNotNull{runCatching{ExportSaved.read(it)}.getOrNull()}.map{it.uri to it.grants}
            val epoch=(p.all["epoch"] as? Long)?.takeIf{it>=0 && it<Long.MAX_VALUE}?:System.currentTimeMillis();check( p.edit().clear().putLong("epoch",epoch+1).commit());active.clear();for((uri,flags)in grants)release(c,uri,flags)
            for(kind in listOf("share","staging")){val dir=directory(c,kind);dir.listFiles()?.filter{it.isFile && it.canonicalFile.parentFile==dir.canonicalFile && it.name.matches(Regex("[a-f0-9-]{36}\\.(json|zip|part)"))}?.forEach{f->if(kind=="share")runCatching{c.revokeUriPermission(Uri.Builder().scheme("content").authority("${c.packageName}.exports").appendPath("export_share").appendPath(f.name).build(),Intent.FLAG_GRANT_READ_URI_PERMISSION)};f.delete()}}
        }
    }
}
