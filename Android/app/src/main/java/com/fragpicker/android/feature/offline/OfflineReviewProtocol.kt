package com.fragpicker.android.feature.offline

import org.json.JSONObject
import java.time.Instant
import java.time.temporal.ChronoUnit
import com.fragpicker.android.feature.review.StudyMemory

internal fun offInstance(value:String){offRequire(value.length==36 && value.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) && java.util.UUID.fromString(value).toString()==value,"OFFLINE_INSTANCE_INVALID")}
internal fun offInstant(value:String):Instant {offRequire(value.length<=40 && value.endsWith("Z"),"OFFLINE_SYNC_INVALID");return Instant.parse(value).also{offRequire(it==it.truncatedTo(ChronoUnit.MILLIS),"OFFLINE_SYNC_INVALID");it.toEpochMilli()}}
internal data class OfflineSnapshot(val asOf:Long,val cards:List<OfflineCardState>)
internal object OfflineReviewProtocol {
    fun snapshot(j:JSONObject,ids:Set<Long>,instance:String):OfflineSnapshot {
        offInstance(instance);j.offKeys("version","asOf","cards");offRequire(j.offText("version")==OFFLINE_REVIEW_VERSION,"OFFLINE_SYNC_INVALID")
        val at=offInstant(j.offText("asOf",40)).toEpochMilli();val a=j.offArray("cards",64);val seen=hashSetOf<Long>()
        val rows=(0 until a.length()).map{i->val c=a.getJSONObject(i);c.offKeys("cardId","availability","cardRevision","evidenceStatus","memory","stateErrorCode");val id=c.offLong("cardId",1);offRequire(id in ids && seen.add(id),"OFFLINE_SYNC_INVALID");val available=c.offText("availability");val rev=c.offMaybeLong("cardRevision")
            if(available=="UNAVAILABLE")offRequire(rev==null && c.isNull("evidenceStatus") && c.isNull("memory") && c.isNull("stateErrorCode"),"OFFLINE_SYNC_INVALID")
            else {offRequire(available=="AVAILABLE" && rev!=null && rev>0 && c.offText("evidenceStatus") in setOf("CURRENT","STALE","NO_EVIDENCE"),"OFFLINE_SYNC_INVALID")
                if(c.isNull("memory"))offRequire(c.offText("stateErrorCode")=="REVIEW_SCHEDULER_VERSION","OFFLINE_SYNC_INVALID")
                else {offRequire(c.isNull("stateErrorCode"),"OFFLINE_SYNC_INVALID");val m=c.getJSONObject("memory");m.offKeys("state","step","stability","difficulty","dueAt","lastReviewAt","reviewCount","lapseCount","revision","algorithmVersion","interpretation");StudyMemory.read(m);offRequire(m.offLong("lapseCount")<=m.offLong("reviewCount"),"OFFLINE_SYNC_INVALID");m.offMaybeLong("step");offInstant(m.offText("dueAt",40));if(!m.isNull("lastReviewAt"))offInstant(m.offText("lastReviewAt",40))}
            };OfflineCardState(id,rev,available,at,c.toString(),instance)
        };offRequire(seen==ids,"OFFLINE_SYNC_INVALID");return OfflineSnapshot(at,rows)
    }
    fun receipt(event:OfflineReviewEvent,r:JSONObject){
        r.offKeys("eventId","serverEventId","cardId","cardRevision","rating","reviewedAt","clientReviewedAt","receivedAt","algorithmVersion","sequenceNo")
        offRequire(r.offText("eventId")==event.eventId && r.offLong("cardId",1)==event.cardId && r.offLong("cardRevision",1)==event.cardRevision && r.offText("rating")==event.rating && r.offText("algorithmVersion")==event.algorithmVersion,"OFFLINE_RECEIPT_INVALID")
        r.offLong("serverEventId",1);r.offLong("sequenceNo",1);offRequire(offInstant(r.offText("clientReviewedAt",40))==Instant.parse(event.reviewedAt) && offInstant(r.offText("reviewedAt",40))==Instant.parse(event.reviewedAt),"OFFLINE_RECEIPT_INVALID");offInstant(r.offText("receivedAt",40))
    }
    fun results(j:JSONObject,events:List<OfflineReviewEvent>,instance:String):Pair<List<JSONObject>,OfflineSnapshot>{
        j.offKeys("version","results","snapshot");offRequire(j.offText("version")==OFFLINE_REVIEW_VERSION,"OFFLINE_SYNC_INVALID");val expected=events.associateBy{it.eventId};val seen=hashSetOf<String>();val a=j.offArray("results",32)
        val results=(0 until a.length()).map{i->val r=a.getJSONObject(i);r.offKeys("eventId","cardId","status","acknowledged","retryable","errorCode","receipt");val event=expected[r.offText("eventId")]?:throw OfflineFailure("OFFLINE_SYNC_INVALID");offRequire(seen.add(event.eventId) && r.offLong("cardId",1)==event.cardId,"OFFLINE_SYNC_INVALID")
            when(r.offText("status")){"APPLIED","REUSED"->{offRequire(r.offBool("acknowledged") && !r.offBool("retryable") && r.isNull("errorCode"),"OFFLINE_SYNC_INVALID");receipt(event,r.getJSONObject("receipt"))}
                "CONFLICT","INVALID","UNAVAILABLE","RETRYABLE"->{offRequire(!r.offBool("acknowledged") && r.offBool("retryable")== (r.offText("status")=="RETRYABLE") && r.isNull("receipt") && r.offText("errorCode",64).matches(Regex("[A-Z0-9_]{1,64}")),"OFFLINE_SYNC_INVALID")}
                else->throw OfflineFailure("OFFLINE_SYNC_INVALID")};r
        };offRequire(seen==expected.keys,"OFFLINE_SYNC_INVALID");return results to snapshot(j.getJSONObject("snapshot"),events.map{it.cardId}.toSet(),instance)
    }
    fun receipts(j:JSONObject,events:List<OfflineReviewEvent>):List<JSONObject>{
        j.offKeys("version","asOf","items");offRequire(j.offText("version")==OFFLINE_REVIEW_VERSION,"OFFLINE_SYNC_INVALID");offInstant(j.offText("asOf",40));val expected=events.associateBy{it.eventId};val seen=hashSetOf<String>();val a=j.offArray("items",64)
        val confirmed=mutableListOf<JSONObject>();for(i in 0 until a.length()){val r=a.getJSONObject(i);r.offKeys("eventId","status","receipt");val event=expected[r.offText("eventId")]?:throw OfflineFailure("OFFLINE_SYNC_INVALID");offRequire(seen.add(event.eventId),"OFFLINE_SYNC_INVALID")
            if(r.offText("status")=="APPLIED"){receipt(event,r.getJSONObject("receipt"));confirmed+=JSONObject().put("eventId",event.eventId).put("cardId",event.cardId).put("status","APPLIED").put("acknowledged",true).put("retryable",false).put("errorCode",JSONObject.NULL).put("receipt",r.getJSONObject("receipt"))}
            else offRequire(r.offText("status")=="UNKNOWN" && r.isNull("receipt"),"OFFLINE_SYNC_INVALID")
        };offRequire(seen==expected.keys,"OFFLINE_SYNC_INVALID");return confirmed
    }
}
