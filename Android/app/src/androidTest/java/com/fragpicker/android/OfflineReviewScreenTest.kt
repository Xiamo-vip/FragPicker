package com.fragpicker.android

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.*
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.offline.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class OfflineReviewScreenTest {
    @get:Rule val ui=createComposeRule()
    private val c=InstrumentationRegistry.getInstrumentation().targetContext
    private val instance="10000000-0000-4000-8000-000000000001"
    @Before fun clear(){runBlocking{(c.applicationContext as FragPickerApplication).authRepository.logout()};OfflineReviewsScheduling.clearAll(c);OfflineLibrary.clearAll(c);OfflineDownloads.clearAll(c)}
    @After fun clean(){OfflineReviewsScheduling.clearAll(c);OfflineIdentityStore(c).clear();OfflineLibrary.clearAll(c);OfflineDownloads.clearAll(c)}
    @Test fun revealPrecedesExplicitPersistentRatingAndRecompositionDoesNotGradeAgain(){val l=OfflineLibrary(c,1,"https://review.fixture");OfflineFixtures.bundle().let{it.copy(receipt=it.receipt.copy(serverInstanceId=instance)).install(l)};val row=l.rows(1,"CARD").single()
        ui.setContent{MaterialTheme{Column{OfflineCardStudy(l,row)}}};ui.onNodeWithTag("offline_card_answer").assertDoesNotExist();ui.onNodeWithTag("offline_card_rate_GOOD").assertDoesNotExist();assertTrue(l.pending().isEmpty())
        ui.onNodeWithTag("offline_card_reveal").performClick();ui.waitUntil(30000){runCatching{ui.onNodeWithTag("offline_card_rate_GOOD").assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag("offline_card_rate_GOOD").performClick();ui.waitUntil(30000){l.pending().size==1};val e=l.pending().single();assertEquals("GOOD",e.rating);ui.onNodeWithTag("offline_card_rate_GOOD").assertIsNotEnabled();ui.waitForIdle();assertEquals(e,l.pending().single())}
    @Test fun sameNumericAccountOnDifferentDatabaseCannotReadOldCardsOrQueue(){val l=OfflineLibrary(c,1,"https://review.fixture");OfflineFixtures.bundle().let{it.copy(receipt=it.receipt.copy(serverInstanceId=instance)).install(l)};l.enqueue(28,1,"HARD");OfflineIdentityStore(c).save(UserProfile(1,"new_reader","Asia/Shanghai","20000000-0000-4000-8000-000000000002"));val api=JsonApi((c.applicationContext as FragPickerApplication).authRepository,1,"https://review.fixture")
        ui.setContent{MaterialTheme{OfflineRoute(api,{},{},localOnly=true)}};ui.waitUntil(30000){ui.onAllNodesWithTag("offline_empty").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("offline_read_1").assertDoesNotExist();ui.onNodeWithTag("offline_open_outbox").assertDoesNotExist();ui.onNodeWithTag("offline_search").performTextInput("导数");ui.waitUntil(30000){ui.onAllNodesWithTag("offline_no_results").fetchSemanticsNodes().isNotEmpty()};assertEquals(1,l.packages().size);assertEquals(1,l.pending().size)}
}
