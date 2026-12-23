package com.fragpicker.android

import android.database.sqlite.SQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.offline.*
import kotlinx.coroutines.runBlocking
import org.json.*
import org.junit.*
import org.junit.Assert.*
import java.io.IOException
import java.time.Clock
import java.time.ZoneOffset
import java.util.UUID

/** Real native SQLite/Room; transport failures below are injected, not cloud integration. */
class OfflineReviewSyncTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val instance="10000000-0000-4000-8000-000000000001"
    private val other="20000000-0000-4000-8000-000000000002"
    private fun library()=OfflineLibrary(context,1,"https://review.fixture",Clock.fixed(OfflineFixtures.now,ZoneOffset.UTC))
    private fun bundle()=OfflineFixtures.bundle().let{it.copy(receipt=it.receipt.copy(serverInstanceId=instance))}
    private fun row(l:OfflineLibrary)=l.rows(1,"CARD").single()
    private fun grade(l:OfflineLibrary)=l.grade(row(l),"GOOD",UUID.randomUUID().toString())
    private fun reject(code:String?=null,block:()->Unit){val e=runCatching(block).exceptionOrNull();assertNotNull(e);if(code!=null)assertEquals(code,(e as OfflineFailure).code)}
    private fun snapshot(card:Long=28,change:(JSONObject)->Unit={}):JSONObject {
        val c=JSONObject(OfflineFixtures.bundle().resources.values.first().toString(Charsets.UTF_8)).getJSONArray("reviewStates").getJSONObject(0);c.put("cardId",card);change(c)
        return JSONObject().put("version",OFFLINE_REVIEW_VERSION).put("asOf",OfflineFixtures.now.toString()).put("cards",JSONArray().put(c))
    }
    private fun reviewed(c:JSONObject){c.getJSONObject("memory").put("state","LEARNING").put("stability",2.3).put("difficulty",5.0).put("lastReviewAt",OfflineFixtures.now.toString()).put("dueAt",OfflineFixtures.now.plusSeconds(600).toString()).put("reviewCount",1).put("revision",1)}
    private fun lookup(events:List<OfflineReviewEvent>,applied:Boolean=false)=JSONObject().put("version",OFFLINE_REVIEW_VERSION).put("asOf",OfflineFixtures.now.toString()).put("items",JSONArray(events.map{e->JSONObject().put("eventId",e.eventId).put("status",if(applied)"APPLIED" else "UNKNOWN").put("receipt",if(applied)OfflineFixtures.result(e).getJSONObject("receipt") else JSONObject.NULL)}))
    private fun sync(l:OfflineLibrary,call:OfflineReviewCall)=runBlocking{OfflineReviewSync(l,call,{it()}).run()}
    @Before fun clear(){OfflineReviewsScheduling.clearAll(context);OfflineLibrary.clearAll(context)}
    @After fun clean(){OfflineReviewsScheduling.clearAll(context);OfflineLibrary.clearAll(context)}

    @Test fun gradingPersistsImmutableIntentAndRejectsSecondPendingAnswer(){val l=library();bundle().install(l);val e=grade(l);assertEquals(instance,e.serverInstanceId);assertEquals("PENDING",l.deliveries().single().state);assertEquals(e,l.grade(row(l),"GOOD",e.eventId));reject("OFFLINE_CARD_PENDING"){grade(l)};reject("OFFLINE_EVENT_CHANGED"){l.grade(row(l),"EASY",e.eventId)};l.close();assertEquals(e,library().queued().single())}
    @Test fun legacyScoresNeverAcquireNewInstanceWhenSameContentIsPromoted(){val l=library();OfflineFixtures.bundle().install(l);reject("OFFLINE_INSTANCE_UNBOUND"){grade(l)};val e=l.enqueue(28,1,"HARD");bundle().install(l);assertEquals(instance,l.packages().single().serverInstanceId);assertEquals(instance,l.cardState(28)!!.serverInstanceId);assertNull(l.pending().single().serverInstanceId);assertEquals("LEGACY",l.deliveries().single().state);assertTrue(l.queued().isEmpty());reject("OFFLINE_INSTANCE_UNBOUND"){l.retryEvent(e.eventId)}}
    @Test fun originalDatabaseBindingSurvivesCacheEvictionAndRejectsNumericIdReuse(){val l=library();val b=bundle();b.install(l);val e=grade(l);l.remove(1);l.close();val reopened=library();assertEquals(instance,reopened.binding()!!.instanceId);reject("OFFLINE_INSTANCE_CHANGED"){b.copy(receipt=b.receipt.copy(serverInstanceId=other)).install(reopened)};assertEquals(e,reopened.pending().single());assertTrue(reopened.packages().isEmpty())}
    @Test fun staleCapturedQuestionCannotGradeReplacement(){val l=library();bundle().install(l);val old=row(l);l.remove(1);bundle().install(l);reject("OFFLINE_CARD_CHANGED"){l.grade(old,"GOOD",UUID.randomUUID().toString())};assertTrue(l.pending().isEmpty())}
    @Test fun lostCommitReplyRecoversReceiptWithoutSecondWriteOrNewUuid(){val l=library();bundle().install(l);val e=grade(l);var writes=0;var committed=false
        val call:OfflineReviewCall={path,body,id->assertEquals(instance,id);when(path){
            "/api/v1/sync/reviews/receipts"->lookup(listOf(e),committed)
            "/api/v1/sync/reviews/state"->snapshot(e.cardId)
            else->{assertEquals(e.eventId,body.getJSONArray("events").getJSONObject(0).getString("eventId"));assertEquals(e.reviewedAt,body.getJSONArray("events").getJSONObject(0).getString("reviewedAt"));writes++;committed=true;throw IOException("fixture: committed but reply lost")}}}
        assertTrue(runCatching{sync(l,call)}.exceptionOrNull() is IOException);assertEquals(e,l.pending().single());l.close();val reopened=library();assertFalse(sync(reopened,call));assertEquals(1,writes);assertTrue(reopened.pending().isEmpty());assertTrue(reopened.deliveries().isEmpty())}
    @Test fun normalBatchValidatesReceiptAndRefreshesServerMemory(){val l=library();bundle().install(l);val e=grade(l);var writes=0
        assertFalse(sync(l){path,_,_->when(path){"/api/v1/sync/reviews/receipts"->lookup(listOf(e));"/api/v1/sync/reviews/state"->snapshot(e.cardId){if(writes>0)reviewed(it)};else->{writes++;JSONObject().put("version",OFFLINE_REVIEW_VERSION).put("results",JSONArray().put(OfflineFixtures.result(e))).put("snapshot",snapshot(e.cardId){reviewed(it)})}}})
        assertEquals(1,writes);assertTrue(l.pending().isEmpty());assertEquals(1,JSONObject(l.cardState(e.cardId)!!.payload).getJSONObject("memory").getInt("reviewCount"));assertNotNull(l.binding()!!.lastSyncedAt)}
    @Test fun incompleteReceiptLookupNeverDropsEventsOrAttemptsWrite(){val l=library();bundle().install(l);val e=grade(l);var calls=0;reject("OFFLINE_SYNC_INVALID"){sync(l){_,_,_->calls++;lookup(emptyList())}};assertEquals(1,calls);assertEquals(e,l.pending().single())}
    @Test fun forgedAndPartialReceiptsNeverAcknowledge(){val l=library();bundle().install(l);val e=grade(l)
        for(field in listOf("rating","cardId","clientReviewedAt","reviewedAt")){val j=lookup(listOf(e),true);val r=j.getJSONArray("items").getJSONObject(0).getJSONObject("receipt");when(field){"cardId"->r.put(field,e.cardId+1);"rating"->r.put(field,"EASY");else->r.put(field,OfflineFixtures.now.minusSeconds(1).toString())};reject("OFFLINE_RECEIPT_INVALID"){OfflineReviewProtocol.receipts(j,listOf(e))};assertEquals(e,l.pending().single())}
        val dup=lookup(listOf(e),true);dup.getJSONArray("items").put(dup.getJSONArray("items").getJSONObject(0));reject("OFFLINE_SYNC_INVALID"){OfflineReviewProtocol.receipts(dup,listOf(e))}}
    @Test fun changedQuestionRevokesWholeSnapshotButKeepsBlockedOriginalScore(){val l=library();val b=bundle();b.install(l);val e=grade(l);assertFalse(sync(l){path,_,_->if(path.endsWith("receipts"))lookup(listOf(e)) else snapshot(e.cardId){it.put("cardRevision",2)}});assertTrue(l.packages().isEmpty());assertTrue(l.search("导数").isEmpty());assertEquals(e,l.pending().single());assertEquals("REVIEW_CARD_CHANGED",l.deliveries().single().errorCode);reject("OFFLINE_SOURCE_REVOKED"){b.install(l)}}
    @Test fun unavailableEvidenceDoesNotUploadOrDiscardOriginalEvent(){val l=library();bundle().install(l);val e=grade(l);assertFalse(sync(l){path,_,_->if(path.endsWith("receipts"))lookup(listOf(e)) else snapshot(e.cardId){it.put("availability","UNAVAILABLE");for(k in listOf("cardRevision","evidenceStatus","memory","stateErrorCode"))it.put(k,JSONObject.NULL)}});assertTrue(l.packages().isEmpty());assertEquals(e,l.pending().single());assertEquals("REVIEW_CARD_UNAVAILABLE",l.deliveries().single().errorCode)}
    @Test fun retryableBatchKeepsExactBodyAndRetryJournal(){val l=library();bundle().install(l);val e=grade(l);assertTrue(sync(l){path,_,_->when{path.endsWith("receipts")->lookup(listOf(e));path.endsWith("state")->snapshot(e.cardId);else->JSONObject().put("version",OFFLINE_REVIEW_VERSION).put("results",JSONArray().put(JSONObject().put("eventId",e.eventId).put("cardId",e.cardId).put("status","RETRYABLE").put("acknowledged",false).put("retryable",true).put("errorCode","REVIEW_RETRY").put("receipt",JSONObject.NULL))).put("snapshot",snapshot(e.cardId))}});assertEquals(e,l.queued().single());assertEquals("RETRY",l.deliveries().single().state)}
    @Test fun lateNetworkReplyAfterLogoutCannotPublishToNewLocalEpoch(){val l=library();bundle().install(l);val e=grade(l);reject("OFFLINE_SESSION_CHANGED"){sync(l){_,_,_->OfflineLibrary.clearAll(context);lookup(listOf(e),true)}};assertTrue(library().pending().isEmpty());assertTrue(library().packages().isEmpty())}
    @Test fun olderSnapshotCannotInvalidateNewerQuestionState(){val l=library();bundle().install(l);val newer=snapshot();newer.put("asOf",OfflineFixtures.now.plusSeconds(60).toString());l.applySync(instance,emptyList(),emptyList(),OfflineReviewProtocol.snapshot(newer,setOf(28),instance));val old=snapshot(){it.put("evidenceStatus","STALE")};l.applySync(instance,emptyList(),emptyList(),OfflineReviewProtocol.snapshot(old,setOf(28),instance));assertEquals(1,l.packages().size);assertEquals("CURRENT",JSONObject(l.cardState(28)!!.payload).getString("evidenceStatus"))}
    @Test fun equalMillisecondStateCannotRollMemoryRevisionBack(){val l=library();bundle().install(l);val newer=snapshot(){reviewed(it)};l.applySync(instance,emptyList(),emptyList(),OfflineReviewProtocol.snapshot(newer,setOf(28),instance));l.applySync(instance,emptyList(),emptyList(),OfflineReviewProtocol.snapshot(snapshot(),setOf(28),instance));assertEquals(1,JSONObject(l.cardState(28)!!.payload).getJSONObject("memory").getInt("revision"))}
    @Test fun packageFilteringNeverReturnsUnapprovedScope(){val l=library();bundle().install(l);assertTrue(l.search("导数",allowed=emptySet()).isEmpty());assertTrue(l.search("导数",allowed=setOf(999)).isEmpty());assertTrue(l.search("导数",allowed=setOf(1)).isNotEmpty())}
    @Test fun realVersionOneDatabaseMigratesWithoutLosingSearchOrOriginalEvent(){
        val l=library();val dbFile=context.getDatabasePath("offline_v1_${l.scope}.db");l.close();dbFile.parentFile!!.mkdirs()
        val schema=JSONObject(InstrumentationRegistry.getInstrumentation().context.assets.open("offline/schema1.json").bufferedReader().use{it.readText()}).getJSONObject("database")
        val key=UUID.randomUUID().toString()
        SQLiteDatabase.openOrCreateDatabase(dbFile,null).use{db->
            val entities=schema.getJSONArray("entities");for(i in 0 until entities.length()){val e=entities.getJSONObject(i);val table=e.getString("tableName");fun sql(s:String)=s.replace("\${TABLE_NAME}",table)
                db.execSQL(sql(e.getString("createSql")));e.optJSONArray("indices")?.let{a->for(n in 0 until a.length())db.execSQL(sql(a.getJSONObject(n).getString("createSql")))};e.optJSONArray("contentSyncTriggers")?.let{a->for(n in 0 until a.length())db.execSQL(a.getString(n))}}
            val setup=schema.getJSONArray("setupQueries");for(i in 0 until setup.length())db.execSQL(setup.getString(i))
            db.execSQL("INSERT INTO offline_packages VALUES(1,1,'legacy',3,'f','s','{}','2026-12-24T00:00:00Z',1,0)")
            db.execSQL("INSERT INTO offline_rows VALUES(1,1,28,'CARD','c:28',28,NULL,NULL,'legacy','legacy','legacy','{}')")
            db.execSQL("INSERT INTO offline_review_outbox VALUES(?,28,1,'GOOD',? ,?,1)",arrayOf(key,OfflineFixtures.now.toString(),OFFLINE_ALGORITHM));db.version=1
        }
        val migrated=library();assertEquals("legacy",migrated.packages().single().title);assertTrue(migrated.search("legacy").isNotEmpty());assertEquals(key,migrated.pending().single().eventId);assertNull(migrated.pending().single().serverInstanceId);assertEquals("LEGACY",migrated.deliveries().single().state);assertTrue(migrated.queued().isEmpty());assertNull(migrated.binding());migrated.close()
        SQLiteDatabase.openDatabase(dbFile.path,null,SQLiteDatabase.OPEN_READONLY).use{assertEquals(2,it.version)}
    }
}
