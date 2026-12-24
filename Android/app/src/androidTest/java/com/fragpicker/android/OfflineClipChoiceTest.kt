package com.fragpicker.android
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.feature.offline.*
import com.fragpicker.android.feature.topic.*
import org.json.*
import org.junit.*
import org.junit.Assert.*
class OfflineClipChoiceTest {
 @get:Rule val ui=createComposeRule()
 @Test fun noDefaultVideoSelectionAndPreviewRequiresExplicitChoices(){
  var previewCalls=0;var result:OfflinePreview?=null
  val client=TopicClient{method,path,body->assertEquals("GET",method);assertTrue(path.startsWith("/api/v1/topics/7/segments?"));val rows=JSONArray();for(id in 3L downTo 1L)rows.put(JSONObject().put("id",id).put("fragmentId",10).put("startMs",1000).put("endMs",2000).put("revision",1).put("sourceOrigin","USER").put("note","知识要点$id").put("title","教学视频$id"));JSONObject().put("items",rows).put("nextBefore",JSONObject.NULL)}
  ui.setContent{MaterialTheme{OfflineClipChoice(TopicRow(7,"教学专题","",1,1,3),client,{ids->previewCalls++;OfflinePreview(7,"教学专题",false,"a".repeat(64),1,0,0,100,ids)},{result=it},{})}}
  ui.waitUntil(30000){ui.onAllNodesWithTag("offline_clip_choose_1").fetchSemanticsNodes().isNotEmpty()};ui.onNodeWithTag("offline_clip_preview").assertIsNotEnabled();assertEquals(0,previewCalls);ui.onNodeWithTag("offline_clip_choose_1").performClick();ui.onNodeWithTag("offline_clip_selected_count").assertTextEquals("已选 1 / 8");ui.onNodeWithTag("offline_clip_preview").performClick();ui.waitUntil(30000){result!=null};assertEquals(listOf(1L),result!!.clips);assertEquals(1,previewCalls)
 }
}
