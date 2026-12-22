package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.topic.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class TopicStoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @After fun clean(){TopicStore.clearAll(context)}
    @Test fun scopesOwnerBackendAndPreservesExactOperationAfterRecreation(){
        val store=TopicStore(context,1,"https://a.example");val p=TopicPending.create("中文专题","说明");store.put(p)
        assertEquals(p,TopicStore(context,1,"https://a.example/").read());assertNull(TopicStore(context,2,"https://a.example").read());assertNull(TopicStore(context,1,"https://b.example").read())
    }
    @Test fun refusesOverwriteOrWrongAcknowledgementAndRetainsOriginalBody(){
        val store=TopicStore(context,1,"https://a.example");val p=TopicPending.create("专题","说明");val other=TopicPending.create("另一专题","");store.put(p)
        assertTrue(runCatching{store.put(other)}.isFailure);assertTrue(runCatching{store.acknowledge(other)}.isFailure);assertEquals(p,store.read());store.acknowledge(p);assertNull(store.read())
    }
    @Test fun corruptJournalRequiresExplicitDiscardInsteadOfSilentReplacement(){
        val prefs=context.getSharedPreferences(TopicStore.NAME,0);assertTrue(prefs.edit().putString("https://a.example:1","corrupt-private-record").commit())
        val store=TopicStore(context,1,"https://a.example");assertTrue(runCatching{store.read()}.isFailure);assertTrue(runCatching{store.put(TopicPending.create("专题",""))}.isFailure)
        assertEquals("corrupt-private-record",prefs.getString("https://a.example:1",null));store.discard();assertNull(store.read())
    }
    @Test fun actualApplicationLogoutCallbackClearsTopicJournal()=runBlocking {
        val store=TopicStore(context,1,"https://a.example");store.put(TopicPending.create("专题",""));(context.applicationContext as FragPickerApplication).authRepository.logout();assertNull(store.read())
    }
}
