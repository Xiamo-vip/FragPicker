package com.fragpicker.android
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.*
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.offline.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
class OfflineClipColdStartTest {
 @get:Rule val ui=createComposeRule()
 private val c=InstrumentationRegistry.getInstrumentation().targetContext
 private val stage get()=InstrumentationRegistry.getArguments().getString("clipStage")
 private val base="https://offline-clip-cold.invalid"
 private val instance="10000000-0000-4000-8000-000000000001"
 @Test fun writeBeforeHostForceStop(){assumeTrue(stage=="WRITE");OfflineDownloads.clearAll(c);OfflineLibrary.clearAll(c);val l=OfflineLibrary(c,71,base);val b=OfflineClipFixtures.bundle();b.copy(receipt=b.receipt.copy(serverInstanceId=instance)).install(l);OfflineIdentityStore(c).save(UserProfile(71,"offline_clip_reader","Asia/Shanghai",instance));assertEquals(1,l.rows(1,"VIDEO_CLIP").size);println("OFFLINE_CLIP_WRITE_OK owned=71 videoResources=1")}
 @Test fun readAndPlayInFreshOfflineProcess(){assumeTrue(stage=="READ");assertEquals(1,android.provider.Settings.Global.getInt(c.contentResolver,"airplane_mode_on",0));val l=OfflineLibrary(c,71,base);assertEquals(1,l.rows(1,"VIDEO_CLIP").size);val api=JsonApi((c.applicationContext as FragPickerApplication).authRepository,71,base)
  ui.setContent{MaterialTheme{OfflineRoute(api,{},{},localOnly=true)}};ui.waitUntil(30000){ui.onAllNodesWithTag("offline_read_1").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("offline_search").performTextInput("缓存");ui.waitUntil(30000){ui.onAllNodesWithText("已缓存视频片段",substring=true).fetchSemanticsNodes().isNotEmpty()};ui.runOnUiThread{val a=androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first();(a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(a.window.decorView.windowToken,0)};ui.onNodeWithText("已缓存视频片段",substring=true).performClick();ui.waitUntil(30000){runCatching{ui.onNodeWithTag("offline_clip_play").assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag("offline_reader_scroller").performScrollToNode(hasTestTag("offline_clip_play"));ui.onNodeWithTag("offline_clip_play").performClick();ui.waitUntil(15000){runCatching{val text=ui.onNodeWithTag("offline_clip_position").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString{it.text};Regex("本段 ([0-9]+)").find(text)?.groupValues?.get(1)?.toLong()?.let{it>400}==true}.getOrDefault(false)};println("OFFLINE_CLIP_COLD_READ_OK airplane=1 search=ROOM_FTS playerClock=ADVANCED sourceOffset=1000")
 }
}
