package com.fragpicker.android.feature.offline

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal object OfflineMigrations {
    val V1_TO_V2=object:Migration(1,2){override fun migrate(db:SupportSQLiteDatabase){
        for(table in listOf("offline_packages","offline_card_states","offline_review_outbox","offline_revocations"))db.execSQL("ALTER TABLE $table ADD COLUMN serverInstanceId TEXT DEFAULT NULL")
        db.execSQL("CREATE TABLE IF NOT EXISTS offline_binding (id INTEGER NOT NULL,instanceId TEXT NOT NULL,lastSyncedAt INTEGER,lastCode TEXT,stateCursor INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(id))")
        db.execSQL("CREATE TABLE IF NOT EXISTS offline_review_delivery (eventId TEXT NOT NULL,state TEXT NOT NULL,errorCode TEXT,updatedAt INTEGER NOT NULL,PRIMARY KEY(eventId),FOREIGN KEY(eventId) REFERENCES offline_review_outbox(eventId) ON UPDATE NO ACTION ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_review_delivery_state_eventId ON offline_review_delivery(state,eventId)")
        db.execSQL("INSERT INTO offline_review_delivery(eventId,state,errorCode,updatedAt) SELECT eventId,'LEGACY','OFFLINE_INSTANCE_UNBOUND',createdAt FROM offline_review_outbox")
    }}
}
