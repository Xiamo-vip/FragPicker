package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.offline.*
import org.json.*
import java.io.ByteArrayInputStream
import java.time.Instant

/** Isolated MySQL/real local OSS-SDK JPEG fixture captured by the V55 backend gate, never production data. */
internal object OfflineFixtures {
    val now:Instant=Instant.parse("2026-12-24T10:00:00Z")
    data class Bundle(val receipt:OfflineInstall,val manifest:ByteArray,val resources:Map<String,ByteArray>){
        fun install(library:OfflineLibrary)=library.install(receipt,manifest){ByteArrayInputStream(resources[it.sha]?:error("Unknown fixture resource"))}
    }
    fun bundle(id:Long=1,topic:Long=1,images:Boolean=true,change:(JSONObject)->Unit={}):Bundle {
        val assets=InstrumentationRegistry.getInstrumentation().context.assets
        val doc=JSONObject(assets.open("offline/document.json").bufferedReader().use{it.readText()})
        doc.put("builtAt",now.minusSeconds(10).toString())
        val k=doc.getJSONObject("knowledge");k.put("selectionIds",JSONArray().put(topic));k.put("includesImages",images);k.getJSONArray("topics").getJSONObject(0).put("id",topic).put("name","导数学习专题 $topic")
        val video=k.getJSONArray("videos").getJSONObject(0);video.getJSONArray("topics").getJSONObject(0).put("id",topic)
        if(!images){val f=video.getJSONArray("frames").getJSONObject(0);f.put("assetPath",JSONObject.NULL).put("imageAvailability","NOT_REQUESTED")}
        change(doc)
        val bytes=doc.toString().toByteArray();val document=offHash(bytes);val resources=linkedMapOf(document to bytes)
        val descriptors=JSONArray().put(JSONObject().put("sha256",document).put("kind","DOCUMENT").put("contentType","application/json").put("sizeBytes",bytes.size))
        if(images){val image=assets.open("offline/frame.jpg").use{it.readBytes()};val sha=offHash(image);resources[sha]=image;descriptors.put(JSONObject().put("sha256",sha).put("kind","FRAME").put("contentType","image/jpeg").put("sizeBytes",image.size))}
        val manifest=JSONObject().put("version",OFFLINE_VERSION).put("packageId",id).put("topicId",topic).put("inputFingerprint",doc.getString("sourceFingerprint")).put("generatedAt",now.minusSeconds(5).toString()).put("documentSha256",document).put("totalBytes",resources.values.sumOf{it.size}).put("reviewSyncVersion",OFFLINE_REVIEW_VERSION).put("includesImages",images).put("includesVideoClips",false).put("resources",descriptors).toString().toByteArray()
        return Bundle(OfflineInstall(id,topic,3,offHash(manifest)),manifest,resources)
    }
    fun card(bundle:Bundle)=JSONObject(bundle.resources.values.first().toString(Charsets.UTF_8)).getJSONObject("knowledge").getJSONArray("videos").getJSONObject(0).getJSONArray("cards").getJSONObject(0).getLong("id")
    fun result(event:OfflineReviewEvent)=JSONObject().put("eventId",event.eventId).put("cardId",event.cardId).put("status","APPLIED").put("acknowledged",true).put("retryable",false).put("errorCode",JSONObject.NULL).put("receipt",JSONObject().put("eventId",event.eventId).put("serverEventId",1).put("cardId",event.cardId).put("cardRevision",event.cardRevision).put("rating",event.rating).put("reviewedAt",event.reviewedAt).put("clientReviewedAt",event.reviewedAt).put("receivedAt",now.toString()).put("algorithmVersion",event.algorithmVersion).put("sequenceNo",1))
}
