package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.offline.*
import org.junit.Test
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.time.Clock
import java.time.ZoneOffset

/** Two separate instrumentation processes; host must force-stop the target between WRITE and READ. */
class OfflinePersistenceDeviceTest {
    @Test fun committedKnowledgeAndReviewOutboxSurviveActualProcessDeath(){
        val phase=InstrumentationRegistry.getArguments().getString("offlineStoragePhase")
        assumeTrue(phase=="WRITE" || phase=="READ")
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val eventId="00000000-0000-0000-0000-000000000712"
        if(phase=="WRITE")OfflineLibrary.clearAll(context)
        val library=OfflineLibrary(context,771188,"https://process.fixture",Clock.fixed(OfflineFixtures.now,ZoneOffset.UTC))
        if(phase=="WRITE"){
            val bundle=OfflineFixtures.bundle(812,812);bundle.install(library)
            library.enqueue(OfflineFixtures.card(bundle),1,"GOOD",eventId=eventId)
            assertEquals(1,library.packages().size);assertEquals(eventId,library.pending().single().eventId)
            // Deliberately do not close the library. The host kills the process with its WAL still open.
        }else try{
            assertEquals(812,library.packages().single().id)
            assertTrue(library.search("瞬时变化率").isNotEmpty())
            assertEquals(eventId,library.pending().single().eventId)
            val meta=library.packages().single();val manifest=org.json.JSONObject(meta.manifest)
            for(i in 0 until manifest.getJSONArray("resources").length()){
                val r=manifest.getJSONArray("resources").getJSONObject(i);val bytes=library.resource(meta.id,r.getString("sha256"))
                assertEquals(r.getInt("sizeBytes"),bytes.size);assertEquals(r.getString("sha256"),offHash(bytes))
            }
        }finally{OfflineLibrary.clearAll(context)}
    }
}
