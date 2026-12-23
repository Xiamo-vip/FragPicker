package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.report.*
import org.junit.*
import org.junit.Assert.*

class ReportAnalysisStoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun store(owner:Long=1,base:String="https://fixture.invalid")=ReportAnalysisStore(context,owner,base)
    @Before fun clear(){ReportAnalysisStore.clearAll(context)}
    @After fun clean(){ReportAnalysisStore.clearAll(context)}
    private fun rejects(block:()->Unit){assertTrue(runCatching(block).isFailure)}
    @Test fun recreationOwnerAndBackendIsolation(){val p=AnalysisFixtures.pending();store().put(p);assertEquals(p,store(base="https://fixture.invalid/").pending());assertNull(store(2).pending());assertNull(store(base="https://other.invalid").pending())}
    @Test fun monotonicReceiptCannotRegressOrChangeIntent(){val p=AnalysisFixtures.pending();store().put(p);val q=p.copy(session=3,turn=4);store().put(q);rejects{store().put(p)};rejects{store().put(q.copy(turn=5))};rejects{store().put(AnalysisFixtures.pending())};assertEquals(q,store().pending())}
    @Test fun atomicFinishStoresLocatorNotAnswerAndIsIdempotent(){val p=AnalysisFixtures.pending().copy(session=3,turn=4);store().put(p);store().finish(p,"COMPLETED");assertNull(store().pending());assertEquals(AnalysisLast(p,"COMPLETED"),store().last(9));store().finish(p,"COMPLETED");val raw=context.getSharedPreferences(ReportAnalysisStore.NAME,0).all.values.joinToString();assertFalse(raw.contains("answer"));assertFalse(raw.contains(ANALYSIS_QUESTION));rejects{store().finish(p,"FAILED")}}
    @Test fun corruptRecordBlocksReplacementAndExplicitClearRestores(){val prefs=context.getSharedPreferences(ReportAnalysisStore.NAME,0);prefs.edit().putString("https://fixture.invalid:1:pending","{broken").commit();rejects{store().pending()};rejects{store().put(AnalysisFixtures.pending())};store().discard(9);store().put(AnalysisFixtures.pending());assertNotNull(store().pending());ReportAnalysisStore.clearAll(context);assertTrue(prefs.all.isEmpty())}
}
