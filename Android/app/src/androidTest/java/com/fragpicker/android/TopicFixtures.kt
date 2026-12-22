package com.fragpicker.android

import com.fragpicker.android.feature.topic.*
import org.json.*

internal object TopicFixtures {
    fun row(id:Long=7,name:String="Redis 学习",revision:Long=1,videos:Long=1,segments:Long=1)=JSONObject()
        .put("id",id).put("name",name).put("description","已有资料的学习专题").put("revision",revision)
        .put("fragmentCount",videos).put("segmentCount",segments).put("createdAt","2026-12-23T00:00:00").put("updatedAt","2026-12-23T00:00:01")
    fun video(id:Long=4)=JSONObject().put("fragmentId",id).put("title","原视频导数课程").put("author","原作者").put("sourceHost","b23.tv").put("status","READY").put("segmentCount",1).put("joinedAt","2026-12-23T00:00:00")
    fun segment(id:Long=5)=JSONObject().put("id",id).put("fragmentId",4).put("startMs",1234).put("endMs",3456).put("note","共享笔记").put("title","原视频导数课程").put("revision",1).put("sourceOrigin","USER")
    fun page(vararg rows:JSONObject,before:Long?=null)=JSONObject().put("items",JSONArray(rows.toList())).put("nextBefore",before?:JSONObject.NULL)
    fun current()=TopicRow.read(row())
}
internal class TopicMemoryJournal:TopicJournal {
    var value:TopicPending?=null
    var broken=false
    var failPut=false
    override fun read():TopicPending?{check(!broken);return value}
    override fun put(value:TopicPending){check(!failPut && !broken);check(this.value==null || this.value==value);this.value=value}
    override fun acknowledge(value:TopicPending){check(this.value==value);this.value=null}
    override fun discard(){value=null;broken=false}
}
