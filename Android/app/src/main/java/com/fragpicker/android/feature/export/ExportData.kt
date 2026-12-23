package com.fragpicker.android.feature.export

import android.net.Uri
import com.fragpicker.android.feature.topic.*
import org.json.*
import java.time.Instant
import java.util.UUID

internal const val EXPORTS="/api/v1/exports"
internal const val EXPORT_VERSION="PORTABLE_KNOWLEDGE_V1"
internal const val EXPORT_MAX_BYTES=48L*1024*1024
internal val EXPORT_FORMATS=listOf("JSON","MARKDOWN","OBSIDIAN_ZIP")
internal val EXPORT_SCOPES=listOf("LIBRARY","VIDEO","SEGMENTS","TOPIC")
internal fun JSONObject.exLong(k:String,min:Long=1)=topicLong(k,min)
internal fun JSONObject.exText(k:String)=(get(k) as String)
internal fun JSONObject.exBool(k:String)=(get(k) as Boolean)
internal fun exHash(s:String)=s.also{require(it.matches(Regex("[a-f0-9]{64}")))}
internal fun exUuid(s:String)=s.also{require(UUID.fromString(it).toString()==it)}
internal fun JSONObject.exFields(vararg fields:String){require(keys().asSequence().toSet()==fields.toSet())}
internal fun formatLabel(f:String)=when(f){"JSON"->"JSON 数据包";"MARKDOWN"->"Markdown ZIP";else->"Obsidian ZIP"}
internal fun scopeLabel(s:String)=when(s){"VIDEO"->"视频";"SEGMENTS"->"知识片段";"TOPIC"->"专题";else->"全库"}
internal fun sizeLabel(n:Long)=if(n<1024)"$n B" else if(n<1024*1024)"${(n+1023)/1024} KiB" else "${java.math.BigDecimal.valueOf(n).divide(java.math.BigDecimal.valueOf(1048576),2,java.math.RoundingMode.HALF_UP)} MiB"
internal data class ExportSelection(val scope:String,val ids:List<Long>,val includeImages:Boolean=false){
    init{require(scope in EXPORT_SCOPES && ids.size<=200 && ids.all{it>0} && ids.distinct().sorted()==ids && (if(scope=="LIBRARY")ids.isEmpty() else ids.isNotEmpty()) && (scope!="TOPIC" || ids.size==1))}
    fun json()=JSONObject().put("scope",scope).put("ids",JSONArray(ids)).put("includeImages",includeImages)
    override fun toString()="ExportSelection[scope=$scope]"
    companion object{fun read(j:JSONObject):ExportSelection{j.exFields("scope","ids","includeImages");val a=j.getJSONArray("ids");require(a.length()<=200);val ids=(0 until a.length()).map{when(val n=a.get(it)){is Int->n.toLong();is Long->n;else->error("Invalid export ID")}};return ExportSelection(j.exText("scope"),ids,j.exBool("includeImages"))}}
}
internal data class ExportPreview(val selection:ExportSelection,val fingerprint:String,val videos:Long,val segments:Long,val cards:Long,val frames:Long,val assetBytes:Long,val documentBytes:Long,val worker:Boolean,val formats:List<String>){
    override fun toString()="ExportPreview[REDACTED]"
    companion object{fun read(j:JSONObject,expected:ExportSelection):ExportPreview{
        require(j.exText("version")==EXPORT_VERSION && j.exBool("confirmationRequired") && !j.exBool("modelInvoked"));val selection=ExportSelection.read(j.getJSONObject("selection"));require(selection==expected)
        val f=j.getJSONArray("formats");val formats=(0 until f.length()).map{f.get(it) as String};require(formats.isNotEmpty() && formats.distinct()==formats && formats.all{it in EXPORT_FORMATS})
        return ExportPreview(selection,exHash(j.exText("inputFingerprint")),j.exLong("videos",0),j.exLong("segments",0),j.exLong("cards",0),j.exLong("frames",0),j.exLong("assetBytes",0),j.exLong("documentBytes",0),j.exBool("workerEnabled"),formats).also{require(it.videos<=5000 && listOf(it.segments,it.cards,it.frames).all{n->n<=200000} && it.assetBytes<=EXPORT_MAX_BYTES && it.documentBytes<=32L*1024*1024)}
    }}
}
internal data class ExportMeta(val id:Long,val format:String,val state:String,val revision:Long,val attempts:Int,val size:Long?,val sha:String?,val expires:Instant?,val error:String?,val created:Instant,val updated:Instant){
    val active get()=state in setOf("PENDING","RUNNING")
    val downloadable get()=state=="SUCCEEDED"
    val filename get()="FragmentsPicker-export-$id.${if(format=="JSON")"json" else "zip"}"
    val mime get()=if(format=="JSON")"application/json" else "application/zip"
    fun sameFile(other:ExportMeta)=id==other.id && format==other.format && revision==other.revision && size==other.size && sha==other.sha && expires==other.expires && downloadable && other.downloadable
    fun json()=JSONObject().put("id",id).put("version",EXPORT_VERSION).put("format",format).put("state",state).put("revision",revision).put("attempts",attempts).put("sizeBytes",size?:JSONObject.NULL).put("sha256",sha?:JSONObject.NULL).put("expiresAt",expires?.toString()?:JSONObject.NULL).put("errorCode",error?:JSONObject.NULL).put("createdAt",created.toString()).put("updatedAt",updated.toString())
    override fun toString()="ExportMeta[id=$id,state=$state]"
    companion object{fun read(j:JSONObject):ExportMeta{
        require(j.exText("version")==EXPORT_VERSION);val state=j.exText("state");require(state in setOf("PENDING","RUNNING","SUCCEEDED","FAILED","CANCELLED","INVALIDATED","EXPIRED"));val format=j.exText("format");require(format in EXPORT_FORMATS)
        val size=if(j.isNull("sizeBytes"))null else j.exLong("sizeBytes");val sha=if(j.isNull("sha256"))null else exHash(j.exText("sha256"));val expiry=if(j.isNull("expiresAt"))null else Instant.parse(j.exText("expiresAt"));val error=if(j.isNull("errorCode"))null else j.exText("errorCode").also{require(it.matches(Regex("[A-Z_]{1,64}")))}
        val created=Instant.parse(j.exText("createdAt"));val updated=Instant.parse(j.exText("updatedAt"));require(updated>=created)
        require(if(state=="SUCCEEDED")size!=null && size<=EXPORT_MAX_BYTES && sha!=null && expiry!=null && expiry>updated && error==null else size==null && sha==null && expiry==null)
        require(if(state in setOf("FAILED","INVALIDATED","EXPIRED"))error!=null else error==null)
        return ExportMeta(j.exLong("id"),format,state,j.exLong("revision"),j.exLong("attempts",0).also{require(it<=3)}.toInt(),size,sha,expiry,error,created,updated)
    }}
}
internal data class ExportPending(val key:String,val kind:String,val target:Long,val format:String,val payload:String){
    init{exUuid(key);require(format in EXPORT_FORMATS && payload.length<=15000);val j=JSONObject(payload);require(j.exBool("confirmed"));when(kind){
        "CREATE"->{require(target==0L);j.exFields("requestKey","selection","format","expectedFingerprint","confirmed");require(j.exText("requestKey")==key && j.exText("format")==format);ExportSelection.read(j.getJSONObject("selection"));exHash(j.exText("expectedFingerprint"))}
        "CANCEL"->{require(target>0);j.exFields("expectedRevision","confirmed");require(j.exLong("expectedRevision")<Long.MAX_VALUE)}
        else->error("Invalid export operation")
    }}
    fun body()=JSONObject(payload)
    fun json()=JSONObject().put("key",key).put("kind",kind).put("target",target).put("format",format).put("payload",payload).toString()
    override fun toString()="ExportPending[kind=$kind]"
    companion object{
        fun create(p:ExportPreview,format:String):ExportPending{require(format in p.formats);val key=UUID.randomUUID().toString();return ExportPending(key,"CREATE",0,format,JSONObject().put("requestKey",key).put("selection",p.selection.json()).put("format",format).put("expectedFingerprint",p.fingerprint).put("confirmed",true).toString())}
        fun cancel(m:ExportMeta)=ExportPending(UUID.randomUUID().toString(),"CANCEL",m.id,m.format,JSONObject().put("expectedRevision",m.revision).put("confirmed",true).toString())
        fun read(s:String):ExportPending{require(s.length<=20000);val j=JSONObject(s);j.exFields("key","kind","target","format","payload");return ExportPending(j.exText("key"),j.exText("kind"),j.exLong("target",0),j.exText("format"),j.exText("payload"))}
    }
}
internal data class ExportChoice(val id:Long,val title:String,val subtitle:String)
internal data class ExportPage<T>(val items:List<T>,val before:Long?)
internal class ExportClient(private val call:suspend(String,String,JSONObject?)->JSONObject){
    suspend fun preview(s:ExportSelection)=ExportPreview.read(call("POST","$EXPORTS/preview",s.json()),s)
    suspend fun get(id:Long):ExportMeta{require(id>0);return ExportMeta.read(call("GET","$EXPORTS/$id",null)).also{require(it.id==id)}}
    suspend fun list(before:Long?=null):ExportPage<ExportMeta>{require(before==null || before>0);val j=call("GET","$EXPORTS?limit=20"+(before?.let{"&before=$it"}?:""),null);val a=j.getJSONArray("items");require(a.length()<=20);val rows=(0 until a.length()).map{ExportMeta.read(a.getJSONObject(it))};require(rows.all{before==null || it.id<before} && rows.zipWithNext().all{(a,b)->a.id>b.id});val next=if(j.isNull("nextBefore"))null else j.exLong("nextBefore");require(next==null || rows.size==20 && rows.last().id==next);return ExportPage(rows,next)}
    suspend fun send(p:ExportPending):ExportMeta{val response=call("POST",if(p.kind=="CREATE")EXPORTS else "$EXPORTS/${p.target}/cancel",p.body());val m=if(p.kind=="CREATE"){response.exBool("reused");ExportMeta.read(response.getJSONObject("job"))}else ExportMeta.read(response);require(m.format==p.format && (p.kind=="CREATE" || m.id==p.target && m.state=="CANCELLED" && m.revision>=p.body().exLong("expectedRevision")+1));return m}
    suspend fun choices(kind:String,query:String,before:Long?=null):ExportPage<ExportChoice>{require(kind in EXPORT_SCOPES);val topics=TopicClient(call);return when(kind){
        "VIDEO"->{require(before==null);ExportPage(topics.candidates(query).map{ExportChoice(it.id,it.title,it.subtitle)},null)}
        "TOPIC"->{val p=topics.list(before,query.ifBlank{null});ExportPage(p.items.map{ExportChoice(it.id,it.name,"${it.videos} 个视频 · ${it.segments} 个片段")},p.before)}
        "SEGMENTS"->{val q=Uri.encode(topicText(query,128,false)).replace(".","%2E");val j=call("GET","/api/v1/segments?keyword=$q"+(before?.let{"&before=$it"}?:""),null);val a=j.getJSONArray("items");require(a.length()<=50);val rows=(0 until a.length()).map{TopicSegment.read(a.getJSONObject(it))};require(rows.all{before==null || it.id<before} && rows.zipWithNext().all{(a,b)->a.id>b.id});val next=if(j.isNull("nextBefore"))null else j.exLong("nextBefore");require(next==null || rows.size==50 && rows.last().id==next);ExportPage(rows.map{ExportChoice(it.id,it.title,"${it.start}–${it.end} 毫秒 · ${it.note.take(160)}")},next)}
        else->ExportPage(emptyList(),null)
    }}
}
