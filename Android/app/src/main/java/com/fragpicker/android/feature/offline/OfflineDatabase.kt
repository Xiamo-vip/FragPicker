package com.fragpicker.android.feature.offline

import androidx.room.*

@Entity(tableName="offline_packages",indices=[Index(value=["topicId"],unique=true)])
internal data class OfflinePackageRow(@PrimaryKey val id:Long,val topicId:Long,val title:String,val revision:Long,val fingerprint:String,val manifestSha:String,val manifest:String,val builtAt:String,val installedAt:Long,val totalBytes:Long,@ColumnInfo(defaultValue="NULL") val serverInstanceId:String?=null){override fun toString()="OfflinePackageRow[id=$id]"}

@Entity(tableName="offline_resources")
internal data class OfflineResourceRow(@PrimaryKey val sha:String,val kind:String,val mime:String,val size:Long)

@Entity(tableName="offline_refs",primaryKeys=["packageId","sha"],foreignKeys=[ForeignKey(entity=OfflinePackageRow::class,parentColumns=["id"],childColumns=["packageId"],onDelete=ForeignKey.CASCADE),ForeignKey(entity=OfflineResourceRow::class,parentColumns=["sha"],childColumns=["sha"])],indices=[Index("sha")])
internal data class OfflineResourceRef(val packageId:Long,val sha:String)

@Entity(tableName="offline_rows",foreignKeys=[ForeignKey(entity=OfflinePackageRow::class,parentColumns=["id"],childColumns=["packageId"],onDelete=ForeignKey.CASCADE)],indices=[Index(value=["packageId","rowKey"],unique=true),Index("sourceId")])
internal data class OfflineContentRow(@PrimaryKey(autoGenerate=true) @ColumnInfo(name="rowid") val id:Long=0,val packageId:Long,val videoId:Long,val kind:String,val rowKey:String,val sourceId:Long?,val startMs:Long?,val endMs:Long?,val title:String,val searchText:String,val tokens:String,val payload:String){override fun toString()="OfflineContentRow[kind=$kind]"}

@Fts4(contentEntity=OfflineContentRow::class,tokenizer=FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName="offline_fts")
internal data class OfflineFts(@PrimaryKey @ColumnInfo(name="rowid") val id:Long,val tokens:String)

@Entity(tableName="offline_card_states")
internal data class OfflineCardState(@PrimaryKey val cardId:Long,val cardRevision:Long?,val availability:String,val asOf:Long,val payload:String,@ColumnInfo(defaultValue="NULL") val serverInstanceId:String?=null){override fun toString()="OfflineCardState[REDACTED]"}

@Entity(tableName="offline_review_outbox",indices=[Index(value=["createdAt","eventId"]),Index("cardId")])
internal data class OfflineReviewEvent(@PrimaryKey val eventId:String,val cardId:Long,val cardRevision:Long,val rating:String,val reviewedAt:String,val algorithmVersion:String,val createdAt:Long,@ColumnInfo(defaultValue="NULL") val serverInstanceId:String?=null){
    override fun toString()="OfflineReviewEvent[REDACTED]"
}

@Entity(tableName="offline_revocations")
internal data class OfflineRevocation(@PrimaryKey val packageId:Long,val revision:Long,@ColumnInfo(defaultValue="NULL") val serverInstanceId:String?=null)

@Entity(tableName="offline_binding")
internal data class OfflineBinding(@PrimaryKey val id:Int=1,val instanceId:String,val lastSyncedAt:Long?=null,val lastCode:String?=null,@ColumnInfo(defaultValue="0")val stateCursor:Long=0)

@Entity(tableName="offline_review_delivery",foreignKeys=[ForeignKey(entity=OfflineReviewEvent::class,parentColumns=["eventId"],childColumns=["eventId"],onDelete=ForeignKey.CASCADE)],indices=[Index(value=["state","eventId"])])
internal data class OfflineReviewDelivery(@PrimaryKey val eventId:String,val state:String,val errorCode:String?,val updatedAt:Long)

@Dao
internal interface OfflineDao {
    @Query("SELECT * FROM offline_packages ORDER BY installedAt DESC,id DESC") fun packages():List<OfflinePackageRow>
    @Query("SELECT * FROM offline_packages WHERE id=:id") fun pack(id:Long):OfflinePackageRow?
    @Query("SELECT * FROM offline_packages WHERE topicId=:topic") fun topic(topic:Long):OfflinePackageRow?
    @Insert fun insertPackage(value:OfflinePackageRow)
    @Query("DELETE FROM offline_packages WHERE id=:id") fun deletePackage(id:Long)
    @Insert(onConflict=OnConflictStrategy.IGNORE) fun insertResource(value:OfflineResourceRow):Long
    @Insert fun insertRefs(values:List<OfflineResourceRef>)
    @Insert fun insertRows(values:List<OfflineContentRow>)
    @Query("SELECT * FROM offline_resources WHERE sha=:sha") fun resource(sha:String):OfflineResourceRow?
    @Query("SELECT r.* FROM offline_resources r JOIN offline_refs x ON x.sha=r.sha WHERE x.packageId=:id AND r.sha=:sha") fun ownedResource(id:Long,sha:String):OfflineResourceRow?
    @Query("SELECT * FROM offline_resources WHERE sha NOT IN (SELECT sha FROM offline_refs)") fun orphans():List<OfflineResourceRow>
    @Query("DELETE FROM offline_resources WHERE sha NOT IN (SELECT sha FROM offline_refs)") fun deleteOrphans()
    @Query("SELECT COALESCE(SUM(size),0) FROM offline_resources") fun resourceBytes():Long
    @Query("SELECT COUNT(*) FROM offline_resources") fun resourceCount():Int
    @Query("SELECT * FROM offline_rows WHERE packageId=:id AND rowid>:after AND (:kind IS NULL OR kind=:kind) ORDER BY rowid LIMIT :limit") fun rows(id:Long,kind:String?,after:Long,limit:Int):List<OfflineContentRow>
    @Query("SELECT r.* FROM offline_rows r JOIN offline_packages p ON p.id=r.packageId WHERE r.kind='CARD' AND r.sourceId=:card ORDER BY p.installedAt DESC,r.rowid DESC LIMIT 1") fun card(card:Long):OfflineContentRow?
    @Query("SELECT r.* FROM offline_rows r JOIN offline_fts ON offline_fts.rowid=r.rowid WHERE offline_fts MATCH :match AND (:id IS NULL OR r.packageId=:id) AND r.rowid>:after AND (:filter=0 OR r.packageId IN (:allowed)) AND r.searchText LIKE :a ESCAPE '!' AND r.searchText LIKE :b ESCAPE '!' AND r.searchText LIKE :c ESCAPE '!' AND r.searchText LIKE :d ESCAPE '!' AND r.searchText LIKE :e ESCAPE '!' AND r.searchText LIKE :f ESCAPE '!' AND r.searchText LIKE :g ESCAPE '!' AND r.searchText LIKE :h ESCAPE '!' ORDER BY r.rowid LIMIT :limit")
    fun search(match:String,id:Long?,after:Long,limit:Int,a:String,b:String,c:String,d:String,e:String,f:String,g:String,h:String,filter:Int,allowed:List<Long>):List<OfflineContentRow>
    @Query("SELECT * FROM offline_rows WHERE packageId=:pack AND videoId=:video AND kind='FRAME' AND startMs=:at LIMIT 1") fun frame(pack:Long,video:Long,at:Long):OfflineContentRow?
    @Query("SELECT * FROM offline_rows WHERE packageId=:pack AND kind='SEGMENT' AND sourceId=:segment LIMIT 1") fun packagedSegment(pack:Long,segment:Long):OfflineContentRow?
    @Query("SELECT * FROM offline_rows WHERE rowid=:id") fun row(id:Long):OfflineContentRow?
    @Query("SELECT * FROM offline_rows WHERE packageId=:pack AND kind='CARD' AND sourceId=:card LIMIT 1") fun packagedCard(pack:Long,card:Long):OfflineContentRow?
    @Query("SELECT DISTINCT p.* FROM offline_packages p JOIN offline_rows r ON r.packageId=p.id WHERE r.kind='CARD' AND r.sourceId=:card AND p.serverInstanceId=:instance") fun cardPackages(card:Long,instance:String):List<OfflinePackageRow>
    @Query("SELECT DISTINCT r.sourceId FROM offline_rows r JOIN offline_packages p ON p.id=r.packageId WHERE r.kind='CARD' AND p.serverInstanceId=:instance AND r.sourceId>:after ORDER BY r.sourceId LIMIT :limit") fun cardIds(instance:String,after:Long,limit:Int):List<Long>
    @Query("SELECT * FROM offline_binding WHERE id=1") fun binding():OfflineBinding?
    @Insert(onConflict=OnConflictStrategy.REPLACE) fun binding(value:OfflineBinding)
    @Query("UPDATE offline_packages SET serverInstanceId=:instance WHERE id=:id") fun bindPackage(id:Long,instance:String)
    @Insert(onConflict=OnConflictStrategy.REPLACE) fun delivery(value:OfflineReviewDelivery)
    @Query("SELECT * FROM offline_review_delivery WHERE eventId=:id") fun delivery(id:String):OfflineReviewDelivery?
    @Query("SELECT * FROM offline_review_delivery ORDER BY updatedAt,eventId LIMIT :limit") fun deliveries(limit:Int):List<OfflineReviewDelivery>
    @Query("SELECT * FROM offline_review_delivery WHERE eventId IN (:ids)") fun deliveryFor(ids:List<String>):List<OfflineReviewDelivery>
    @Query("SELECT COUNT(*) FROM offline_review_delivery WHERE state NOT IN ('PENDING','RETRY')") fun blockedCount():Int
    @Query("SELECT e.* FROM offline_review_outbox e JOIN offline_review_delivery d ON e.eventId=d.eventId WHERE d.state IN ('PENDING','RETRY') ORDER BY e.createdAt,e.eventId LIMIT :limit") fun queued(limit:Int):List<OfflineReviewEvent>
    @Query("UPDATE offline_review_delivery SET state='BLOCKED',errorCode=:code,updatedAt=:now WHERE eventId IN (SELECT eventId FROM offline_review_outbox WHERE serverInstanceId=:instance)") fun blockInstance(instance:String,code:String,now:Long)
    @Query("SELECT * FROM offline_review_outbox WHERE cardId=:card ORDER BY createdAt,eventId") fun cardEvents(card:Long):List<OfflineReviewEvent>
    @Query("SELECT * FROM offline_card_states WHERE cardId=:card") fun state(card:Long):OfflineCardState?
    @Insert(onConflict=OnConflictStrategy.REPLACE) fun state(value:OfflineCardState)
    @Query("DELETE FROM offline_card_states WHERE cardId NOT IN (SELECT sourceId FROM offline_rows WHERE kind='CARD' AND sourceId IS NOT NULL)") fun pruneStates()
    @Insert fun enqueue(value:OfflineReviewEvent)
    @Query("SELECT * FROM offline_review_outbox WHERE eventId=:id") fun event(id:String):OfflineReviewEvent?
    @Query("SELECT * FROM offline_review_outbox ORDER BY createdAt,eventId LIMIT :limit") fun events(limit:Int):List<OfflineReviewEvent>
    @Query("SELECT COUNT(*) FROM offline_review_outbox") fun eventCount():Int
    @Query("DELETE FROM offline_review_outbox WHERE eventId=:id") fun removeEvent(id:String)
    @Query("SELECT * FROM offline_revocations WHERE packageId=:id") fun revocation(id:Long):OfflineRevocation?
    @Insert(onConflict=OnConflictStrategy.REPLACE) fun revoke(value:OfflineRevocation)
}

@Database(entities=[OfflinePackageRow::class,OfflineResourceRow::class,OfflineResourceRef::class,OfflineContentRow::class,OfflineFts::class,OfflineCardState::class,OfflineReviewEvent::class,OfflineRevocation::class,OfflineBinding::class,OfflineReviewDelivery::class],version=2,exportSchema=true)
internal abstract class OfflineDatabase:RoomDatabase(){abstract fun data():OfflineDao}
