package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.plan.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class PlanStoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun pending()=PlanPending.create(PlanDraft.read(PlanFixtures.draft()))
    @After fun clean(){PlanStore.clearAll(context)}
    @Test fun accountBackendAndRecreationKeepExactlyTheOriginalIntent(){val p=pending();PlanStore(context,1,"https://a.example").put(p);assertEquals(p,PlanStore(context,1,"https://a.example/").read());assertNull(PlanStore(context,2,"https://a.example").read());assertNull(PlanStore(context,1,"https://b.example").read())}
    @Test fun aSecondOperationCannotOverwriteOrAcknowledgeTheFirst(){val s=PlanStore(context,1,"https://a.example");val p=pending();s.put(p);assertTrue(runCatching{s.put(pending())}.isFailure);assertTrue(runCatching{s.acknowledge(pending())}.isFailure);assertEquals(p,s.read());s.acknowledge(p);assertNull(s.read())}
    @Test fun corruptRecordBlocksReplacementUntilExplicitDiscard(){val prefs=context.getSharedPreferences(PlanStore.NAME,0);prefs.edit().putString("https://a.example:1","broken").commit();val s=PlanStore(context,1,"https://a.example");assertTrue(runCatching{s.read()}.isFailure);assertTrue(runCatching{s.put(pending())}.isFailure);s.discard();assertNull(s.read())}
    @Test fun actualLogoutCallbackClearsAllPlanPendingRecords()=runBlocking{val s=PlanStore(context,1,"https://a.example");s.put(pending());(context.applicationContext as FragPickerApplication).authRepository.logout();assertNull(s.read())}
}
