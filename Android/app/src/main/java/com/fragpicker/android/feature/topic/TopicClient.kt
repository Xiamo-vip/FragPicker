package com.fragpicker.android.feature.topic

import android.net.Uri
import com.fragpicker.android.core.ui.VideoDestination
import org.json.JSONObject
import java.time.LocalDateTime
import java.util.UUID

internal const val TOPICS="/api/v1/topics"
internal fun JSONObject.topicLong(key:String,min:Long=1):Long=when(val v=get(key)){is Int->v.toLong();is Long->v;else->error("Invalid topic number")}.also{require(it>=min)}
internal fun topicText(value:String,max:Int,required:Boolean):String {
    val s=value.trim{Character.isWhitespace(it)}
    require(s.codePointCount(0,s.length)<=max)
    var i=0
    while(i<s.length){val c=s[i];require(!Character.isISOControl(c) || !required && c in "\r\n\t")
        if(Character.isHighSurrogate(c)){i++;require(i<s.length && Character.isLowSurrogate(s[i]))}else require(!Character.isLowSurrogate(c));i++}
    require(!required || s.codePoints().anyMatch{!Character.isWhitespace(it) && !Character.isSpaceChar(it) && Character.getType(it)!=Character.FORMAT.toInt()})
    return s
}
private fun JSONObject.topicString(key:String,max:Int,required:Boolean=true)=(get(key) as String).also{require(topicText(it,max,required)==it)}
private fun JSONObject.topicDisplay(key:String,max:Int)=(get(key) as String).also{require(it.codePointCount(0,it.length)<=max);topicText(it,max,false)}
internal data class TopicRow(val id:Long,val name:String,val description:String,val revision:Long,val videos:Long,val segments:Long) {
    override fun toString()="TopicRow[id=$id]"
    companion object { fun read(j:JSONObject):TopicRow {
        val created=LocalDateTime.parse(j.getString("createdAt"));require(LocalDateTime.parse(j.getString("updatedAt"))>=created)
        return TopicRow(j.topicLong("id"),j.topicString("name",80),j.topicString("description",2000,false),j.topicLong("revision"),j.topicLong("fragmentCount",0),j.topicLong("segmentCount",0))
    } }
}
internal data class TopicVideo(val id:Long,val title:String,val subtitle:String) {
    override fun toString()="TopicVideo[id=$id]"
}
internal data class TopicSegment(val id:Long,val video:Long,val start:Long,val end:Long,val note:String,val title:String,val origin:String) {
    fun destination()=VideoDestination(video,start,end)
    override fun toString()="TopicSegment[id=$id]"
    companion object { fun read(j:JSONObject):TopicSegment {
        val start=j.topicLong("startMs",0);val end=j.topicLong("endMs");require(end>start);j.topicLong("revision")
        val origin=j.getString("sourceOrigin");require(origin in setOf("USER","AI_CLAIM"))
        return TopicSegment(j.topicLong("id"),j.topicLong("fragmentId"),start,end,j.topicDisplay("note",1000),j.topicDisplay("title",200).ifBlank{"未命名视频"},origin)
    } }
}
internal data class TopicPage<T>(val items:List<T>,val before:Long?)
/** Exact confirmed operation, persisted before HTTP and never rebased automatically after conflict. */
internal data class TopicPending(val key:String,val kind:String,val topic:Long,val video:Long,val payload:String) {
    init {
        require(UUID.fromString(key).toString()==key && payload.length<=20000)
        val j=body()
        when(kind){
            "CREATE"->{require(topic==0L && video==0L && j.keys().asSequence().toSet()==setOf("requestKey","name","description") && j.getString("requestKey")==key);j.topicString("name",80);j.topicString("description",2000,false)}
            "EDIT"->{require(topic>0 && video==0L && j.keys().asSequence().toSet()==setOf("revision","name","description"));j.topicLong("revision");j.topicString("name",80);j.topicString("description",2000,false)}
            "ADD","REMOVE"->{require(topic>0 && video>0 && j.keys().asSequence().toSet()==setOf("revision"));j.topicLong("revision")}
            "DELETE"->{require(topic>0 && video==0L && j.keys().asSequence().toSet()==setOf("revision"));j.topicLong("revision")}
            else->error("Invalid topic operation")
        }
    }
    fun body()=JSONObject(payload)
    fun json()=JSONObject().put("key",key).put("kind",kind).put("topic",topic).put("video",video).put("payload",payload).toString()
    override fun toString()="TopicPending[kind=$kind]"
    companion object {
        fun read(raw:String):TopicPending { require(raw.length<=40000);val j=JSONObject(raw);require(j.keys().asSequence().toSet()==setOf("key","kind","topic","video","payload"));return TopicPending(j.getString("key"),j.getString("kind"),j.topicLong("topic",0),j.topicLong("video",0),j.getString("payload")) }
        fun create(name:String,description:String):TopicPending {val key=UUID.randomUUID().toString();return TopicPending(key,"CREATE",0,0,JSONObject().put("requestKey",key).put("name",topicText(name,80,true)).put("description",topicText(description,2000,false)).toString())}
        fun edit(row:TopicRow,name:String,description:String)=edit(row.id,row.revision,name,description)
        fun edit(id:Long,revision:Long,name:String,description:String)=TopicPending(UUID.randomUUID().toString(),"EDIT",id,0,JSONObject().put("revision",revision).put("name",topicText(name,80,true)).put("description",topicText(description,2000,false)).toString())
        fun member(row:TopicRow,video:Long,add:Boolean)=TopicPending(UUID.randomUUID().toString(),if(add)"ADD" else "REMOVE",row.id,video,JSONObject().put("revision",row.revision).toString())
        fun delete(row:TopicRow)=TopicPending(UUID.randomUUID().toString(),"DELETE",row.id,0,JSONObject().put("revision",row.revision).toString())
    }
}
internal class TopicClient(private val call:suspend(String,String,JSONObject?)->JSONObject) {
    private fun query(before:Long?,keyword:String?,video:Long?=null):String {
        require(before==null || before>0);require(video==null || video>0)
        // Dots belong to the literal query value, never to the API path/traversal guard.
        return "?limit=20"+(before?.let{"&before=$it"}?:"")+(keyword?.takeIf{it.isNotBlank()}?.let{"&keyword=${Uri.encode(topicText(it,128,true)).replace(".","%2E")}"}?:"")+(video?.let{"&fragmentId=$it"}?:"")
    }
    private fun <T> page(j:JSONObject,before:Long?,parse:(JSONObject)->T,id:(T)->Long):TopicPage<T> {
        val a=j.getJSONArray("items");require(a.length()<=20);val items=(0 until a.length()).map{parse(a.getJSONObject(it))}
        require(items.all{before==null || id(it)<before} && items.zipWithNext().all{(a,b)->id(a)>id(b)})
        val next=if(j.isNull("nextBefore"))null else j.topicLong("nextBefore");require(next==null || items.isNotEmpty() && next==id(items.last()))
        return TopicPage(items,next)
    }
    suspend fun list(before:Long?=null,keyword:String?=null,video:Long?=null)=page(call("GET",TOPICS+query(before,keyword,video),null),before,TopicRow::read,TopicRow::id)
    suspend fun get(id:Long):TopicRow {require(id>0);return TopicRow.read(call("GET","$TOPICS/$id",null)).also{require(it.id==id)}}
    suspend fun videos(id:Long,before:Long?=null,keyword:String?=null):TopicPage<TopicVideo> {
        require(id>0)
        return page(call("GET","$TOPICS/$id/fragments"+query(before,keyword),null),before,{j->
            LocalDateTime.parse(j.getString("joinedAt"));j.topicLong("segmentCount",0);val status=j.getString("status");require(status.matches(Regex("[A-Z_]{1,32}")))
            val author=if(j.isNull("author"))"" else j.getString("author");val host=j.topicString("sourceHost",255)
            TopicVideo(j.topicLong("fragmentId"),j.topicDisplay("title",200).ifBlank{"未命名视频"},"${author.ifBlank{host}} · ${when(status){"READY"->"已整理";"FAILED"->"处理失败";"QUEUED"->"排队中";else->"处理中（$status）"}}")
        },TopicVideo::id)
    }
    suspend fun segments(id:Long,before:Long?=null,keyword:String?=null):TopicPage<TopicSegment> {require(id>0);return page(call("GET","$TOPICS/$id/segments"+query(before,keyword),null),before,TopicSegment::read,TopicSegment::id)}
    suspend fun candidates(query:String):List<TopicVideo> {
        val j=call("POST","/api/v1/fragments/search",JSONObject().put("query",topicText(query,200,true)).put("limit",20));val a=j.getJSONArray("items");require(a.length()<=20)
        val seen=mutableSetOf<Long>();return (0 until a.length()).map{a.getJSONObject(it).let{n->TopicVideo(n.topicLong("fragmentId"),n.topicDisplay("title",200).ifBlank{"未命名视频"},"知识库检索结果")}}.also{require(it.all{s->seen.add(s.id)})}
    }
    suspend fun send(p:TopicPending):TopicRow? {
        val body=p.body();val path=if(p.kind=="CREATE")TOPICS else "$TOPICS/${p.topic}"+if(p.kind in setOf("ADD","REMOVE"))"/fragments/${p.video}" else ""
        val deleting=p.kind in setOf("DELETE","REMOVE")
        val result=call(if(deleting)"DELETE" else if(p.kind=="CREATE")"POST" else "PUT",path+if(deleting)"?expectedRevision=${body.topicLong("revision")}" else "",if(deleting)null else body)
        if(p.kind=="DELETE"){require(result.length()==0);return null}
        return TopicRow.read(result).also{row->require(p.kind=="CREATE" || row.id==p.topic && row.revision>=body.topicLong("revision"));if(p.kind=="EDIT")require(row.name==body.getString("name") && row.description==body.getString("description"))}
    }
}
