package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.report.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.time.LocalDate

class ReportStoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun pending()=ReportPending.build(ReportLookup.read(ReportFixtures.lookup(),"WEEK",LocalDate.of(2024,1,1)))
    @After fun clean(){ReportStore.clearAll(context)}
    @Test fun backendAccountAndRecreationPreserveOriginalRequest(){val p=pending();ReportStore(context,1,"https://a.example").put(p);assertEquals(p,ReportStore(context,1,"https://a.example/").read());assertNull(ReportStore(context,2,"https://a.example").read());assertNull(ReportStore(context,1,"https://b.example").read())}
    @Test fun pendingCannotBeOverwrittenOrAcknowledgedByDifferentCommand(){val s=ReportStore(context,1,"https://a.example");val p=pending();s.put(p);assertTrue(runCatching{s.put(pending())}.isFailure);assertTrue(runCatching{s.acknowledge(pending())}.isFailure);assertEquals(p,s.read());s.acknowledge(p);assertNull(s.read())}
    @Test fun corruptedRecordBlocksReplacementUntilConfirmedDiscard(){val prefs=context.getSharedPreferences(ReportStore.NAME,0);prefs.edit().putString("https://a.example:1","broken").commit();val s=ReportStore(context,1,"https://a.example");assertTrue(runCatching{s.read()}.isFailure);assertTrue(runCatching{s.put(pending())}.isFailure);s.discard();assertNull(s.read())}
    @Test fun actualLogoutClearsAllReportJournals()=runBlocking{val s=ReportStore(context,1,"https://a.example");s.put(pending());ReportStore(context,2,"https://b.example").put(pending());(context.applicationContext as FragPickerApplication).authRepository.logout();assertNull(s.read());assertNull(ReportStore(context,2,"https://b.example").read())}
}
