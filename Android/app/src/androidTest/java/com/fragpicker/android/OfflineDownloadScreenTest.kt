package com.fragpicker.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.offline.*
import org.junit.*

class OfflineDownloadScreenTest {
    @get:Rule val ui=createComposeRule()
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun clear(){OfflineDownloads.clearAll(context);OfflineLibrary.clearAll(context)}
    @After fun clean(){com.fragpicker.android.core.auth.OfflineIdentityStore(context).clear();OfflineDownloads.clearAll(context);OfflineLibrary.clearAll(context)}
    private fun scroll(tag:String){ui.waitUntil(30000){runCatching{ui.onNodeWithTag("offline_screen").performScrollToNode(hasTestTag(tag));true}.getOrDefault(false)}}
    @Test fun downloadedKnowledgeCanBeFoundAndItsImageReadWithoutAnOnlineSession(){
        val local=OfflineLibrary(context,1,"https://download.fixture");OfflineFixtures.bundle().let{it.copy(receipt=it.receipt.copy(serverInstanceId="10000000-0000-4000-8000-000000000001")).install(local)}
        val identity=com.fragpicker.android.core.auth.OfflineIdentityStore(context);identity.save(com.fragpicker.android.core.auth.UserProfile(1,"offline_reader","Asia/Shanghai","10000000-0000-4000-8000-000000000001"));val api=JsonApi((context.applicationContext as FragPickerApplication).authRepository,1,"https://download.fixture")
        ui.setContent{MaterialTheme{OfflineRoute(api,{},{})}}
        scroll("offline_read_1");ui.onNodeWithTag("offline_read_1").performClick()
        ui.onNodeWithTag("offline_search").performTextReplacement("中文代码")
        ui.waitUntil(30000){ui.onAllNodes(hasTestTag("offline_no_results")).fetchSemanticsNodes().isEmpty() && ui.onAllNodes(hasText("画面文字与描述",substring=true)).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("画面文字与描述",substring=true).performClick()
        ui.waitUntil(30000){ui.onAllNodesWithTag("offline_frame_image").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("offline_reader_body").assertTextContains("离线画面中的中文代码",substring=true)
        ui.onNodeWithTag("offline_reader_close").performClick();ui.onNodeWithTag("offline_back").performClick();scroll("offline_read_1")
    }
}
