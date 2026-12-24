package com.fragpicker.android
import android.view.*
import android.widget.VideoView
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.fragpicker.android.feature.offline.*
import org.junit.*
import org.junit.Assert.*
class OfflineClipPlayerTest {
 @get:Rule val ui=createComposeRule()
 private val c=InstrumentationRegistry.getInstrumentation().targetContext
 @Before fun clear(){OfflineLibrary.clearAll(c)}
 @After fun clean(){OfflineLibrary.clearAll(c)}
 @Test fun actualVideoClockAndSurfaceWorkWithoutNetworkThenRevocationStopsPlayer(){
  val l=OfflineLibrary(c,1,"https://no-network.invalid");OfflineClipFixtures.bundle().install(l);val row=l.rows(1,"VIDEO_CLIP").single()
  ui.setContent{MaterialTheme{OfflineClipPlayer(l,row)}};ui.waitUntil(30000){runCatching{ui.onNodeWithTag("offline_clip_play").assertIsEnabled();true}.getOrDefault(false)}
  ui.onNodeWithTag("offline_clip_local_notice").assertTextContains("不使用网络",substring=true);ui.onNodeWithTag("offline_clip_play").performClick()
  fun find(v:View):VideoView? {if(v is VideoView)return v;if(v is ViewGroup)for(i in 0 until v.childCount)find(v.getChildAt(i))?.let{return it};return null}
  var video:VideoView?=null;ui.runOnUiThread{val activity=ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).first();video=find(activity.window.decorView)}
  ui.waitUntil(20000){var current=0;ui.runOnUiThread{current=video?.currentPosition?:0};current>400}
  val frame=android.graphics.Bitmap.createBitmap(128,128,android.graphics.Bitmap.Config.ARGB_8888);val latch=java.util.concurrent.CountDownLatch(1);var copied=-1
  ui.runOnUiThread{PixelCopy.request(video!!,frame,{copied=it;latch.countDown()},android.os.Handler(android.os.Looper.getMainLooper()))};assertTrue(latch.await(3,java.util.concurrent.TimeUnit.SECONDS));assertEquals(PixelCopy.SUCCESS,copied);assertTrue((0 until 128 step 4).any{x->(0 until 128 step 4).any{y->android.graphics.Color.red(frame.getPixel(x,y))>30 || android.graphics.Color.blue(frame.getPixel(x,y))>30 || android.graphics.Color.green(frame.getPixel(x,y))>30}});frame.recycle()
  l.remove(1);ui.waitUntil(10000){ui.onAllNodesWithTag("offline_clip_error").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("offline_clip_play").assertDoesNotExist();var stopped=false;ui.runOnUiThread{stopped=video?.isPlaying!=true};assertTrue(stopped)
 }
}
