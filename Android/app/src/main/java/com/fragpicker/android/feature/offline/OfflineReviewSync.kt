package com.fragpicker.android.feature.offline

import org.json.JSONArray
import org.json.JSONObject

/** Network outside Room/identity locks; publication serialized with real login/logout by guard. */
internal class OfflineReviewSync(private val library:OfflineLibrary,private val call:OfflineReviewCall,private val guard:suspend(()->Unit)->Unit){
    private fun request(field:String,values:List<Any>)=JSONObject().put("version",OFFLINE_REVIEW_VERSION).put(field,JSONArray(values))
    private fun event(e:OfflineReviewEvent)=JSONObject().put("eventId",e.eventId).put("cardId",e.cardId).put("cardRevision",e.cardRevision).put("rating",e.rating).put("reviewedAt",e.reviewedAt).put("algorithmVersion",e.algorithmVersion)
    suspend fun run():Boolean {
        val binding=library.binding()?:return false;val instance=binding.instanceId;offInstance(instance)
        for(batch in 0 until 8){
            val events=library.queued(32);if(events.isEmpty())break
            offRequire(events.all{it.serverInstanceId==instance},"OFFLINE_INSTANCE_CHANGED")
            val receipts=OfflineReviewProtocol.receipts(call("/api/v1/sync/reviews/receipts",request("eventIds",events.map{it.eventId}),instance),events)
            guard{library.applySync(instance,receipts,emptyList())}
            val acknowledged=receipts.map{it.offText("eventId")}.toSet();val pending=events.filter{it.eventId !in acknowledged}
            val snapshot=OfflineReviewProtocol.snapshot(call("/api/v1/sync/reviews/state",request("cardIds",events.map{it.cardId}.distinct()),instance),events.map{it.cardId}.toSet(),instance)
            val byId=snapshot.cards.associateBy{it.cardId};val blocked=pending.mapNotNull{e->val s=byId.getValue(e.cardId);val payload=JSONObject(s.payload);val code=when{ s.availability!="AVAILABLE"->"REVIEW_CARD_UNAVAILABLE";s.cardRevision!=e.cardRevision->"REVIEW_CARD_CHANGED";payload.offText("evidenceStatus")!="CURRENT"->"OFFLINE_EVIDENCE_CHANGED";payload.isNull("memory")->"REVIEW_SCHEDULER_VERSION";else->null};code?.let{OfflineReviewDelivery(e.eventId,"BLOCKED",it,System.currentTimeMillis())}}
            guard{library.applySync(instance,emptyList(),blocked,snapshot)}
            val reject=blocked.map{it.eventId}.toSet();val send=pending.filter{it.eventId !in reject}
            if(send.isNotEmpty()){
                val response=call("/api/v1/sync/reviews",request("events",send.map(::event)),instance)
                val (results,after)=OfflineReviewProtocol.results(response,send,instance)
                val ok=results.filter{it.offBool("acknowledged")};val failed=results.filter{!it.offBool("acknowledged")}.map{r->OfflineReviewDelivery(r.offText("eventId"),if(r.offBool("retryable"))"RETRY" else "BLOCKED",r.offText("errorCode",64),System.currentTimeMillis())}
                guard{library.applySync(instance,ok,failed,after)}
                if(failed.any{it.state=="RETRY"})return true
            }
        }
        // Bounded scan refreshes other-device memory changes without resurrecting question bodies.
        val cursor=library.binding()!!.stateCursor;val ids=library.cachedCards(instance,cursor,64)
        if(ids.isNotEmpty()){val state=OfflineReviewProtocol.snapshot(call("/api/v1/sync/reviews/state",request("cardIds",ids),instance),ids.toSet(),instance);guard{library.applySync(instance,emptyList(),emptyList(),state);library.syncStatus(instance,null,if(ids.size<64)0 else ids.last())}}
        else guard{library.syncStatus(instance,null,0)}
        return library.queued(1).isNotEmpty()
    }
}
