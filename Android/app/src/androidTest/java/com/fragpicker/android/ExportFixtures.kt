package com.fragpicker.android

import com.fragpicker.android.feature.export.*
import org.json.*
import java.security.MessageDigest

internal object ExportFixtures {
    val bytes="{\"version\":\"PORTABLE_KNOWLEDGE_V1\",\"videos\":[],\"中文\":\"知识笔记\"}".toByteArray(Charsets.UTF_8)
    fun sha(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    fun meta(state:String="SUCCEEDED",id:Long=9,format:String="JSON",revision:Long=3,bytes:ByteArray=this.bytes)=JSONObject().put("id",id).put("version",EXPORT_VERSION).put("format",format).put("state",state).put("revision",revision).put("attempts",if(state=="PENDING")0 else 1).put("sizeBytes",if(state=="SUCCEEDED")bytes.size else JSONObject.NULL).put("sha256",if(state=="SUCCEEDED")sha(bytes) else JSONObject.NULL).put("expiresAt",if(state=="SUCCEEDED")"2030-01-02T00:00:00Z" else JSONObject.NULL).put("errorCode",if(state in setOf("FAILED","INVALIDATED","EXPIRED"))"EXPORT_SOURCE_CHANGED" else JSONObject.NULL).put("createdAt","2030-01-01T00:00:00Z").put("updatedAt","2030-01-01T00:00:01Z")
    fun current(format:String="JSON")=ExportMeta.read(meta(format=format))
    fun preview(s:ExportSelection=ExportSelection("LIBRARY",emptyList()),worker:Boolean=true)=JSONObject().put("version",EXPORT_VERSION).put("selection",s.json()).put("inputFingerprint","a".repeat(64)).put("videos",1).put("segments",1).put("cards",1).put("frames",0).put("assetBytes",0).put("documentBytes",1000).put("confirmationRequired",true).put("modelInvoked",false).put("workerEnabled",worker).put("formats",JSONArray(EXPORT_FORMATS)).put("limitations",JSONArray())
    fun pending()=ExportPending.create(ExportPreview.read(preview(),ExportSelection("LIBRARY",emptyList())),"JSON")
    fun page(vararg rows:JSONObject)=JSONObject().put("items",JSONArray(rows.toList())).put("nextBefore",JSONObject.NULL)
}
internal class ExportMemoryJournal:ExportJournal {
    var value:ExportPending?=null;var corrupt=false;var failWrite=false;var failAck=false
    override fun pending():ExportPending?{check(!corrupt);return value}
    override fun put(p:ExportPending){check(!failWrite && !corrupt && (value==null || value==p));value=p}
    override fun acknowledge(p:ExportPending){check(!failAck && value==p);value=null}
    override fun discard(){value=null;corrupt=false}
}
