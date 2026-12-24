package com.fragpicker.android
import android.view.*
import android.widget.VideoView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.fragpicker.android.feature.offline.*
import org.junit.*
import org.junit.Assert.*
class OfflineClipSeekTest {
 @get:Rule val ui=createComposeRule()
 private val c=InstrumentationRegistry.getInstrumentation().targetContext
 @Before fun clear(){OfflineLibrary.clearAll(c)}
 @After fun clean(){OfflineLibrary.clearAll(c)}
 private fun find(v:View):VideoView?{if(v is VideoView)return v;if(v is ViewGroup)for(i in 0 until v.childCount)find(v.getChildAt(i))?.let{return it};return null}
 private fun video():VideoView?{var result:VideoView?=null;ui.runOnUiThread{result=find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).first().window.decorView)};return result}
 @Test fun sourceTimeSeeksActualDecoderAndChangingHitReplacesPlayerWithoutAutoplay(){
  val l=OfflineLibrary(c,1,"https://seek.fixture");OfflineClipFixtures.bundle().install(l);val row=l.rows(1,"VIDEO_CLIP").single();var anchor by mutableLongStateOf(2500)
  ui.setContent{MaterialTheme{OfflineClipPlayer(l,row,initialSourceMs=anchor)}}
  ui.waitUntil(30000){val v=video();var pos=0;ui.runOnUiThread{pos=v?.currentPosition?:0};pos in 1350..1700}
  val first=video()!!;ui.runOnUiThread{assertFalse(first.isPlaying)};ui.onNodeWithTag("offline_clip_play").performClick();ui.waitUntil(10000){var pos=0;ui.runOnUiThread{pos=first.currentPosition};pos>1900}
  ui.runOnUiThread{anchor=3000};ui.waitUntil(30000){val v=video();var pos=0;ui.runOnUiThread{pos=v?.currentPosition?:0};v!==first && pos in 1850..2200}
  val last=video();ui.runOnUiThread{assertFalse(first.isPlaying);assertFalse(last?.isPlaying==true)}
 }
}
