package com.fragpicker.android

import android.net.ConnectivityManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.*
import com.fragpicker.android.feature.offline.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

/** Host WRITE -> actual force-stop -> airplane/Wi-Fi/data off -> READ in a new process. Static identity is a fixture, not server login. */
class OfflineColdStartDeviceTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val phase get()=InstrumentationRegistry.getArguments().getString("offlineEntryPhase")
    @After fun clean(){if(phase=="READ")runBlocking{(ui.activity.application as FragPickerApplication).authRepository.logout()}}
    @Test fun downloadedImageKnowledgeCanBeReadAfterOfflineColdStartWithoutConsumingRefresh(){
        assumeTrue(phase in setOf("WRITE","READ"))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val app=context.applicationContext as FragPickerApplication
        val profile=UserProfile(771188,"offline_reader","Asia/Shanghai","10000000-0000-4000-8000-000000000001")
        val token="offline_entry_fixture_not_a_server_credential"
        if(phase=="WRITE"){
            runBlocking{app.authRepository.logout()}
            val l=OfflineLibrary(context,profile.id,BuildConfig.API_BASE_URL)
            OfflineFixtures.bundle(812,812).let{it.copy(receipt=it.receipt.copy(serverInstanceId=profile.serverInstanceId)).install(l)}
            OfflineIdentityStore(context).save(profile);SessionVault(context).save(token)
            assertEquals(profile,OfflineIdentityStore(context).read());assertEquals(1,l.packages().size)
            return
        }
        assertNull(context.getSystemService(ConnectivityManager::class.java).activeNetwork)
        ui.waitUntil(30000){ui.onAllNodes(hasTestTag("login_offline") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_offline").performScrollTo().performClick()
        ui.onNodeWithTag("offline_mode_notice").assertTextContains("本机离线模式",substring=true)
        ui.onNodeWithTag("offline_choose_topic").assertDoesNotExist();ui.onNodeWithTag("home_actions").assertDoesNotExist()
        ui.onNodeWithTag("offline_search").performTextReplacement("中文代码")
        ui.waitUntil(30000){ui.onAllNodes(hasText("画面文字与描述",substring=true)).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("画面文字与描述",substring=true).performClick()
        ui.waitUntil(30000){ui.onAllNodesWithTag("offline_frame_image").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("offline_reader_body").assertTextContains("离线画面中的中文代码",substring=true)
        ui.onNodeWithText("联网打开原视频").assertDoesNotExist();ui.onNodeWithTag("offline_reader_close").performClick()
        ui.activityRule.scenario.recreate();ui.onNodeWithTag("offline_mode_notice").assertTextContains("本机离线模式",substring=true)
        assertEquals(token,SessionVault(context).consume())
        val e=runCatching{runBlocking{app.authRepository.authorized(profile.id){error("No bearer permitted")}}}.exceptionOrNull()
        assertTrue(e is AuthApiFailure)
        ui.onNodeWithTag("offline_search").performTextReplacement("")
        ui.onNodeWithTag("offline_screen").performScrollToNode(hasTestTag("offline_clear_device"))
        ui.onNodeWithTag("offline_clear_device").performClick();ui.onNodeWithTag("offline_clear_confirm").performClick()
        ui.waitUntil(30000){ui.onAllNodes(hasTestTag("login_username") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("login_offline").assertDoesNotExist();assertNull(OfflineIdentityStore(context).read())
        assertTrue(OfflineLibrary(context,profile.id,BuildConfig.API_BASE_URL).packages().isEmpty())
    }
}
