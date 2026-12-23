package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.action.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class ActionStoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun pending()=ActionPending.create(ActionSource.read(ActionFixtures.source()),"实践任务","说明",null)
    @After fun clean(){ActionStore.clearAll(context)}
    @Test fun accountBackendAndRecreationKeepExactlyTheOriginalIntent(){val p=pending();ActionStore(context,1,"https://a.example").put(p);assertEquals(p,ActionStore(context,1,"https://a.example/").read());assertNull(ActionStore(context,2,"https://a.example").read());assertNull(ActionStore(context,1,"https://b.example").read())}
    @Test fun aSecondOperationCannotOverwriteOrAcknowledgeTheFirst(){val s=ActionStore(context,1,"https://a.example");val p=pending();s.put(p);assertTrue(runCatching{s.put(pending())}.isFailure);assertTrue(runCatching{s.acknowledge(pending())}.isFailure);assertEquals(p,s.read());s.acknowledge(p);assertNull(s.read())}
    @Test fun corruptRecordBlocksReplacementUntilExplicitDiscard(){val prefs=context.getSharedPreferences(ActionStore.NAME,0);prefs.edit().putString("https://a.example:1","broken").commit();val s=ActionStore(context,1,"https://a.example");assertTrue(runCatching{s.read()}.isFailure);assertTrue(runCatching{s.put(pending())}.isFailure);s.discard();assertNull(s.read())}
    @Test fun actualLogoutCallbackClearsAllActionPendingRecords()=runBlocking{val s=ActionStore(context,1,"https://a.example");s.put(pending());(context.applicationContext as FragPickerApplication).authRepository.logout();assertNull(s.read())}
}
