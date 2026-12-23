package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.action.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class ActionAiStoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun pending()=ActionAiPending.submit(ActionAiPreview.read(ActionAiFixtures.preview(),""))
    @After fun clean(){ActionAiStore.clearAll(context)}
    @Test fun accountBackendAndRecreationKeepExactlyTheOriginalIntent(){val p=pending();ActionAiStore(context,1,"https://a.example").put(p);assertEquals(p,ActionAiStore(context,1,"https://a.example/").read());assertNull(ActionAiStore(context,2,"https://a.example").read());assertNull(ActionAiStore(context,1,"https://b.example").read())}
    @Test fun aSecondOperationCannotOverwriteOrAcknowledgeTheFirst(){val s=ActionAiStore(context,1,"https://a.example");val p=pending();s.put(p);assertTrue(runCatching{s.put(pending())}.isFailure);assertTrue(runCatching{s.acknowledge(pending())}.isFailure);assertEquals(p,s.read());s.acknowledge(p);assertNull(s.read())}
    @Test fun corruptRecordBlocksReplacementUntilExplicitDiscard(){val prefs=context.getSharedPreferences(ActionAiStore.NAME,0);prefs.edit().putString("https://a.example:1","broken").commit();val s=ActionAiStore(context,1,"https://a.example");assertTrue(runCatching{s.read()}.isFailure);assertTrue(runCatching{s.put(pending())}.isFailure);s.discard();assertNull(s.read())}
    @Test fun actualLogoutCallbackClearsAllActionAiPendingRecords()=runBlocking{val s=ActionAiStore(context,1,"https://a.example");s.put(pending());(context.applicationContext as FragPickerApplication).authRepository.logout();assertNull(s.read())}
}
