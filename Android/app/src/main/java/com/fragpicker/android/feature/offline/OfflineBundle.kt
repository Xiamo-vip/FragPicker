package com.fragpicker.android.feature.offline

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.math.BigDecimal
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.util.Locale

internal const val OFFLINE_VERSION="OFFLINE_TOPIC_V1"
internal const val OFFLINE_CLIP_VERSION="OFFLINE_TOPIC_CLIPS_V2"
internal fun offlineVersion(clips:List<Long>)=if(clips.isEmpty())OFFLINE_VERSION else OFFLINE_CLIP_VERSION
internal const val OFFLINE_REVIEW_VERSION="OFFLINE_REVIEW_SYNC_V1"
internal const val OFFLINE_ALGORITHM="JAVA_FSRS_1.0.0_DEFAULT_V1"
internal class OfflineFailure(val code:String):IllegalStateException(code)
internal fun offRequire(value:Boolean,code:String="OFFLINE_INVALID_BUNDLE"){if(!value)throw OfflineFailure(code)}
internal fun offHash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
internal fun offSha(value:String){offRequire(value.matches(Regex("[a-f0-9]{64}")))}
internal fun JSONObject.offKeys(vararg keys:String){offRequire(keys().asSequence().toSet()==keys.toSet())}
internal fun JSONObject.offText(key:String,max:Int=262144):String{val v=get(key);offRequire(v is String && v.length<=max);return v as String}
internal fun JSONObject.offLong(key:String,min:Long=0):Long{val v=get(key);offRequire(v is Int || v is Long);return (v as Number).toLong().also{offRequire(it>=min && it<Long.MAX_VALUE)}}
internal fun JSONObject.offBool(key:String):Boolean{val v=get(key);offRequire(v is Boolean);return v as Boolean}
internal fun JSONObject.offArray(key:String,max:Int=20000):JSONArray=getJSONArray(key).also{offRequire(it.length()<=max)}
internal fun JSONObject.offMaybeText(key:String)=if(!has(key) || isNull(key))"" else offText(key)
internal fun JSONObject.offMaybeLong(key:String)=if(!has(key) || isNull(key))null else offLong(key)

/** Bounded strict JSON, including duplicates, exact numeric types, UTF-8 and trailing input. */
internal object OfflineJson {
    fun read(bytes:ByteArray,max:Int):JSONObject {
        offRequire(bytes.isNotEmpty() && bytes.size<=max)
        try{
            val decoder=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            JsonReader(InputStreamReader(ByteArrayInputStream(bytes),decoder)).use{r->
                r.isLenient=false;var nodes=0
                fun value(depth:Int):Any {
                    offRequire(depth<=48 && ++nodes<=250000)
                    return when(r.peek()){
                        JsonToken.BEGIN_OBJECT->{r.beginObject();val obj=JSONObject();val seen=hashSetOf<String>();while(r.hasNext()){val name=r.nextName();offRequire(name.length<=128 && seen.add(name) && seen.size<=256);obj.put(name,value(depth+1))};r.endObject();obj}
                        JsonToken.BEGIN_ARRAY->{r.beginArray();val a=JSONArray();while(r.hasNext()){offRequire(a.length()<20000);a.put(value(depth+1))};r.endArray();a}
                        JsonToken.STRING->r.nextString().also{offRequire(it.length<=1024*1024)}
                        JsonToken.NUMBER->{val s=r.nextString();offRequire(s.length<=96);if(s.matches(Regex("-?(0|[1-9][0-9]*)")))s.toLongOrNull()?:throw OfflineFailure("OFFLINE_INVALID_BUNDLE") else BigDecimal(s).also{offRequire(it.scale() in -300..300)}}
                        JsonToken.BOOLEAN->r.nextBoolean()
                        JsonToken.NULL->{r.nextNull();JSONObject.NULL}
                        else->throw OfflineFailure("OFFLINE_INVALID_BUNDLE")
                    }
                }
                val result=value(0);offRequire(result is JSONObject && r.peek()==JsonToken.END_DOCUMENT);return result as JSONObject
            }
        }catch(e:OfflineFailure){throw e}catch(_:Exception){throw OfflineFailure("OFFLINE_INVALID_BUNDLE")}
    }
}

/** Metadata must come from the authenticated READY job, not a user-selected arbitrary archive. */
internal data class OfflineInstall(val packageId:Long,val topicId:Long,val revision:Long,val manifestSha:String,val serverInstanceId:String?=null,val version:String?=null){
    init{offRequire(packageId>0 && topicId>0 && revision>0 && revision<Long.MAX_VALUE);offSha(manifestSha);serverInstanceId?.let(::offInstance);offRequire(version==null || version in setOf(OFFLINE_VERSION,OFFLINE_CLIP_VERSION))}
}
internal data class OfflineResource(val sha:String,val kind:String,val mime:String,val size:Long){override fun toString()="OfflineResource[kind=$kind,size=$size]"}
internal data class OfflineManifest(val receipt:OfflineInstall,val fingerprint:String,val generatedAt:Instant,val documentSha:String,val includesImages:Boolean,val total:Long,val resources:List<OfflineResource>,val raw:String,val version:String=OFFLINE_VERSION,val includesClips:Boolean=false){
    override fun toString()="OfflineManifest[REDACTED]"
    companion object {
        fun read(receipt:OfflineInstall,bytes:ByteArray):OfflineManifest=try{decode(receipt,bytes)}catch(e:OfflineFailure){throw e}catch(_:Exception){throw OfflineFailure("OFFLINE_INVALID_BUNDLE")}
        private fun decode(receipt:OfflineInstall,bytes:ByteArray):OfflineManifest {
            offRequire(offHash(bytes)==receipt.manifestSha);val j=OfflineJson.read(bytes,512*1024)
            j.offKeys("version","packageId","topicId","inputFingerprint","generatedAt","documentSha256","totalBytes","reviewSyncVersion","includesImages","includesVideoClips","resources")
            offRequire(j.offText("version") in setOf(OFFLINE_VERSION,OFFLINE_CLIP_VERSION) && (receipt.version==null || j.offText("version")==receipt.version) && j.offText("reviewSyncVersion")==OFFLINE_REVIEW_VERSION && j.offLong("packageId",1)==receipt.packageId && j.offLong("topicId",1)==receipt.topicId && j.offBool("includesVideoClips")== (j.offText("version")==OFFLINE_CLIP_VERSION))
            val fingerprint=j.offText("inputFingerprint");offSha(fingerprint);val document=j.offText("documentSha256");offSha(document)
            val resources=j.offArray("resources",4096);offRequire(resources.length()>0);val seen=hashSetOf<String>()
            val list=(0 until resources.length()).map{i->val r=resources.getJSONObject(i);r.offKeys("sha256","kind","contentType","sizeBytes");val sha=r.offText("sha256");offSha(sha);offRequire(seen.add(sha));val kind=r.offText("kind");val mime=r.offText("contentType");val size=r.offLong("sizeBytes",1);offRequire(size<=16*1024*1024 && (kind=="DOCUMENT" && mime=="application/json" || kind=="FRAME" && mime=="image/jpeg" && size<=3*1024*1024 || j.offText("version")==OFFLINE_CLIP_VERSION && kind=="VIDEO_CLIP" && mime=="video/mp4" && size>=32));OfflineResource(sha,kind,mime,size)}
            val total=j.offLong("totalBytes",1);val images=j.offBool("includesImages");offRequire(total<=64*1024*1024 && list.sumOf{it.size}==total && list.count{it.kind=="DOCUMENT"}==1 && list.single{it.kind=="DOCUMENT"}.sha==document && (images || list.none{it.kind=="FRAME"}))
            offRequire((list.any{it.kind=="VIDEO_CLIP"})==j.offBool("includesVideoClips"));return OfflineManifest(receipt,fingerprint,Instant.parse(j.offText("generatedAt")),document,images,total,list,bytes.toString(Charsets.UTF_8),j.offText("version"),j.offBool("includesVideoClips"))
        }
    }
}

internal data class OfflineProjection(val title:String,val builtAt:Instant,val rows:List<OfflineContentRow>,val states:List<OfflineCardState>){
    override fun toString()="OfflineProjection[REDACTED]"
    companion object {
        fun read(manifest:OfflineManifest,bytes:ByteArray):OfflineProjection=try{decode(manifest,bytes)}catch(e:OfflineFailure){throw e}catch(_:Exception){throw OfflineFailure("OFFLINE_INVALID_BUNDLE")}
        private fun decode(manifest:OfflineManifest,bytes:ByteArray):OfflineProjection {
            offRequire(offHash(bytes)==manifest.documentSha)
            val doc=OfflineJson.read(bytes,16*1024*1024);doc.offKeys(*(listOf("version","sourceFingerprint","builtAt","reviewSyncVersion","timeZone","timeUnits","meaning","knowledge","reviewStates")+if(manifest.includesClips)listOf("videoClips") else emptyList()).toTypedArray())
            offRequire(doc.offText("version")==manifest.version && doc.offText("sourceFingerprint")==manifest.fingerprint && doc.offText("reviewSyncVersion")==OFFLINE_REVIEW_VERSION && doc.offText("timeZone")=="UTC" && doc.offText("timeUnits")=="milliseconds" && doc.offText("meaning")=="ORIGINAL_TRANSCRIPT_AND_OCR;INFERRED_CAPTIONS_SUMMARIES_RELATIONS;NO_MASTERY_CLAIM")
            val built=Instant.parse(doc.offText("builtAt"));offRequire(!built.isAfter(manifest.generatedAt.plusSeconds(300)))
            val k=doc.getJSONObject("knowledge");offRequire(k.offText("version")=="PORTABLE_KNOWLEDGE_V1" && k.offText("scope")=="TOPIC" && k.offText("idScope")=="SERVER_INSTANCE_LOCAL_IDS" && k.offBool("includesImages")==manifest.includesImages && k.offText("timeZone")=="UTC" && k.offText("timeUnits")=="milliseconds")
            val ids=k.offArray("selectionIds",1);offRequire(ids.length()==1 && (ids.get(0) is Long || ids.get(0) is Int) && ids.getLong(0)==manifest.receipt.topicId)
            val topics=k.offArray("topics",1);offRequire(topics.length()==1 && topics.getJSONObject(0).offLong("id",1)==manifest.receipt.topicId);val title=topics.getJSONObject(0).offText("name",2000)
            fun textValues(value:Any?):String=when(value){is String->value;is JSONObject->value.keys().asSequence().map{textValues(value.get(it))}.joinToString("\n");is JSONArray->(0 until value.length()).joinToString("\n"){textValues(value.get(it))};else->""}
            val rows=mutableListOf<OfflineContentRow>();val keys=hashSetOf<String>();val videos=hashSetOf<Long>();val segments=hashMapOf<Long,Long>();val cards=hashMapOf<Long,Long>();val referenced=hashSetOf<String>()
            fun add(video:Long,kind:String,key:String,source:Long?,start:Long?,end:Long?,heading:String,text:String,payload:JSONObject){
                offRequire(rows.size<20000 && keys.add(key));if(start!=null)offRequire(start>=0 && (end==null || end>=start))
                val raw=payload.toString();val search=OfflineTokens.normal("$heading\n$text");val tokens=OfflineTokens.index(search)
                offRequire(raw.toByteArray(Charsets.UTF_8).size<=256*1024 && search.length<=128*1024 && tokens.length<=256*1024,"OFFLINE_ROW_TOO_LARGE")
                rows+=OfflineContentRow(packageId=manifest.receipt.packageId,videoId=video,kind=kind,rowKey=key,sourceId=source,startMs=start,endMs=end,title=heading,searchText=search,tokens=tokens,payload=raw)
            }
            val videoArray=k.offArray("videos",1000)
            for(i in 0 until videoArray.length()){
                val v=videoArray.getJSONObject(i);val id=v.offLong("id",1);offRequire(videos.add(id) && v.offText("sourceId")=="urn:fragpicker:video:$id");val heading=v.offText("title",2000)
                val meta=JSONObject();val children=setOf("segments","transcript","evidence","cards","frames","concepts","relations");v.keys().asSequence().filter{it !in children}.forEach{meta.put(it,v.get(it))}
                add(id,"VIDEO","VIDEO:$id",id,null,null,heading,listOf("summary","enrichedSummary","introduction","note","author","keywords","bulletPoints","categories","collectionIntent").joinToString("\n"){textValues(v.opt(it))},meta)
                val segmentArray=v.offArray("segments");for(n in 0 until segmentArray.length()){val s=segmentArray.getJSONObject(n);val sid=s.offLong("id",1);offRequire(segments.put(sid,id)==null);s.offLong("revision",1);add(id,"SEGMENT","SEGMENT:$sid",sid,s.offLong("start_ms"),s.offLong("end_ms"),heading,s.offMaybeText("note"),s)}
                val transcript=v.offArray("transcript");for(n in 0 until transcript.length()){val t=transcript.getJSONObject(n);add(id,"TRANSCRIPT","TRANSCRIPT:$id:${t.offLong("ordinal")}",null,t.offLong("start_ms"),t.offLong("end_ms"),heading,t.offText("content"),t)}
                val evidence=v.offArray("evidence");for(n in 0 until evidence.length()){val e=evidence.getJSONObject(n);offRequire(segments[e.offLong("segment_id",1)]==id);add(id,"EVIDENCE","EVIDENCE:$id:$n",null,e.offLong("start_ms"),e.offLong("end_ms"),heading,e.offText("excerpt"),e)}
                val cardArray=v.offArray("cards");for(n in 0 until cardArray.length()){val c=cardArray.getJSONObject(n);val cid=c.offLong("id",1);val revision=c.offLong("revision",1);offRequire(cards.put(cid,revision)==null && segments[c.offLong("segment_id",1)]==id);add(id,"CARD","CARD:$cid",cid,null,null,heading,c.offText("question")+"\n"+c.offText("answer")+"\n"+textValues(c.opt("typed_content")),c)}
                val frames=v.offArray("frames",60);for(n in 0 until frames.length()){val f=frames.getJSONObject(n);val at=f.offLong("atMs");val sha=f.offText("sha256");offSha(sha)
                    if(manifest.includesImages){offRequire(f.offText("assetPath")=="resources/$sha" && f.offText("imageAvailability")=="BUNDLED");val resource=manifest.resources.singleOrNull{it.sha==sha};offRequire(resource?.kind=="FRAME" && resource.size==f.offLong("sizeBytes",1));referenced+=sha}else offRequire(f.isNull("assetPath") && f.offText("imageAvailability")=="NOT_REQUESTED")
                    add(id,"FRAME","FRAME:$id:$at",null,at,at,heading,f.offMaybeText("ocrText")+"\n"+f.offMaybeText("captionText"),f)
                }
                for(kind in listOf("CONCEPT","RELATION")){val a=v.offArray(if(kind=="CONCEPT")"concepts" else "relations");for(n in 0 until a.length()){val e=a.getJSONObject(n);add(id,kind,"$kind:$id:$n",if(kind=="CONCEPT")e.offLong("id",1) else null,e.offMaybeLong("start_ms"),e.offMaybeLong("end_ms"),heading,e.offMaybeText("display_name")+"\n"+e.offMaybeText("content"),e)}}
            }
            rows+=OfflineClip.readRows(manifest,doc,rows)
            offRequire(referenced==manifest.resources.filter{it.kind=="FRAME"}.map{it.sha}.toSet())
            val states=mutableListOf<OfflineCardState>();val seen=hashSetOf<Long>();val stateArray=doc.offArray("reviewStates")
            for(i in 0 until stateArray.length()){val s=stateArray.getJSONObject(i);val id=s.offLong("cardId",1);offRequire(id in cards && seen.add(id));val availability=s.offText("availability");val revision=s.offMaybeLong("cardRevision");offRequire(availability in setOf("AVAILABLE","UNAVAILABLE") && (availability!="AVAILABLE" || revision==cards[id]));val raw=s.toString();offRequire(raw.length<=65536);states+=OfflineCardState(id,revision,availability,built.toEpochMilli(),raw,manifest.receipt.serverInstanceId)}
            offRequire(seen==cards.keys)
            return OfflineProjection(title,built,rows,states)
        }
    }
}

/** FTS token prefilter + exact normalized substring terms: no SQL/FTS operators from user input. */
internal object OfflineTokens {
    fun normal(value:String)=Normalizer.normalize(value,Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    fun index(value:String):String {val out=StringBuilder();var inWord=false;value.codePoints().forEach{cp->if(Character.UnicodeScript.of(cp)==Character.UnicodeScript.HAN){out.append(' ').appendCodePoint(cp).append(' ');inWord=false}else if(Character.isLetterOrDigit(cp) || cp==95){if(!inWord)out.append(' ');out.appendCodePoint(cp);inWord=true}else{out.append(' ');inWord=false}};return out.toString()}
    data class Query(val match:String,val patterns:List<String>)
    fun query(value:String):Query {offRequire(value.length<=200,"OFFLINE_QUERY_TOO_LONG");val text=normal(value);val terms=Regex("[\\p{L}\\p{N}_]+").findAll(text).map{it.value}.distinct().toList();offRequire(terms.isNotEmpty() && terms.size<=8,"OFFLINE_QUERY_INVALID");val tokens=index(terms.joinToString(" ")).trim().split(Regex("\\s+")).distinct();offRequire(tokens.size<=64,"OFFLINE_QUERY_TOO_LONG");return Query(tokens.joinToString(" "){"\"$it\""},terms.map{"%"+it.replace("!","!!").replace("%","!%").replace("_","!_")+"%"}.let{it+List(8-it.size){"%"}})}
}
