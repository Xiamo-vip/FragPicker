package com.fragpicker.android
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.*
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.offline.*
import org.junit.*
class OfflineClipLinkScreenTest {
 @get:Rule val ui=createComposeRule()
 private val c=InstrumentationRegistry.getInstrumentation().targetContext
 @Before fun clear(){OfflineDownloads.clearAll(c);OfflineLibrary.clearAll(c)}
 @After fun clean(){OfflineIdentityStore(c).clear();OfflineDownloads.clearAll(c);OfflineLibrary.clearAll(c)}
 private fun openHit(start:Long,end:Long){
  val l=OfflineLibrary(c,81,"https://offline-link.invalid");val b=OfflineClipFixtures.bundle{doc->val v=doc.getJSONObject("knowledge").getJSONArray("videos").getJSONObject(0);v.put("durationMs",10000);v.getJSONArray("transcript").getJSONObject(0).put("content","离线定位专属词").put("start_ms",start).put("end_ms",end)};val instance="10000000-0000-4000-8000-000000000001";b.copy(receipt=b.receipt.copy(serverInstanceId=instance)).install(l);OfflineIdentityStore(c).save(UserProfile(81,"offline_link","Asia/Shanghai",instance));val api=JsonApi((c.applicationContext as FragPickerApplication).authRepository,81,"https://offline-link.invalid")
  ui.setContent{MaterialTheme{OfflineRoute(api,{},{},localOnly=true)}};ui.waitUntil(30000){ui.onAllNodesWithTag("offline_read_1").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("offline_search").performTextInput("离线定位专属词");ui.waitUntil(30000){ui.onAllNodesWithText("原始转写",substring=true).fetchSemanticsNodes().isNotEmpty()}
  ui.runOnUiThread{val a=androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first();(a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(a.window.decorView.windowToken,0)};ui.onNodeWithText("原始转写",substring=true).performClick();ui.waitUntil(5000){ui.onAllNodesWithTag("offline_cached_clip_link").fetchSemanticsNodes().isNotEmpty()}
 }
 @Test fun transcriptSearchHitOffersCachedClipAtSourceTime(){openHit(2500,2700);ui.onNodeWithTag("offline_clip_coverage").assertTextContains("完整缓存",substring=true);ui.onNodeWithTag("offline_cached_clip_link").assertTextContains("2500",substring=true);ui.onNodeWithTag("offline_reader_scroller").performScrollToNode(hasTestTag("offline_cached_clip_link"));ui.onNodeWithTag("offline_cached_clip_link").performClick();ui.waitUntil(30000){runCatching{ui.onNodeWithTag("offline_clip_play").assertIsEnabled();true}.getOrDefault(false)};ui.onNodeWithTag("offline_clip_local_notice").assertTextContains("不使用网络",substring=true)}
 @Test fun partiallyCachedSentenceIsLabeledAndOnlySeeksCoveredBeginning(){openHit(500,5500);ui.onNodeWithTag("offline_clip_coverage").assertTextContains("不在这个缓存片段",substring=true);ui.onNodeWithTag("offline_cached_clip_link").assertTextContains("1000",substring=true)}
}
