package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.review.*
import org.junit.*
import org.junit.Assert.*

class FeynmanStoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @After fun clean(){FeynmanStore.clearAll(context)}
    @Test fun ownerAndBackendAreIsolatedAndExactBodySurvivesRecreation(){
        val a=FeynmanStore(context,1,"https://a.example");val b=FeynmanStore(context,2,"https://a.example");val c=FeynmanStore(context,1,"https://b.example");val p=FeynmanPending.submit(FeynmanPreview.read(FeynmanFixtures.preview(),FeynmanFixtures.learner));a.save(p)
        assertNull(b.read());assertNull(c.read());assertEquals(p,FeynmanStore(context,1,"https://a.example/").read())
    }
    @Test fun logoutCleanupCascadesToFeynmanPrivateJournal(){
        val a=FeynmanStore(context,3,"https://a.example");a.save(FeynmanPending.submit(FeynmanPreview.read(FeynmanFixtures.preview(),FeynmanFixtures.learner)));ReviewPendingStore.clearAll(context);assertNull(a.read())
    }
    @Test fun corruptDataIsNotSilentlyReplacedOrAutomaticallyMadeIntoANewRequest(){
        val prefs=context.getSharedPreferences(FeynmanStore.NAME,0);assertTrue(prefs.edit().putString("https://a.example:1","broken-private-record").commit());val a=FeynmanStore(context,1,"https://a.example");assertTrue(runCatching{a.read()}.isFailure);assertEquals("broken-private-record",prefs.getString("https://a.example:1",null));a.save(null);assertNull(a.read())
    }
    @Test fun savedSnapshotCannotBeAlteredByMutatingAReturnedJsonObject(){
        val a=FeynmanStore(context,4,"https://a.example");val p=FeynmanPending.submit(FeynmanPreview.read(FeynmanFixtures.preview(),FeynmanFixtures.learner));a.save(p);p.body().put("learnerText","changed");assertEquals(FeynmanFixtures.learner,a.read()!!.body().getString("learnerText"))
    }
}
