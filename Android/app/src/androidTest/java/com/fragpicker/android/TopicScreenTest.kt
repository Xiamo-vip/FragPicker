package com.fragpicker.android

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.topic.*
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

class TopicScreenTest {
    @get:Rule val ui=createComposeRule()
    private val journal=TopicMemoryJournal()
    private var exists=true;private var name="Redis 学习";private var description="已有资料的学习专题";private var revision=1L;private var hasVideo=true
    private val writes=mutableListOf<TopicPending>()
    private var afterWrite:suspend(TopicPending)->Unit={}
    private fun row()=TopicFixtures.row(name=name,revision=revision,videos=if(hasVideo)1 else 0,segments=if(hasVideo)1 else 0).put("description",description)
    private val client=TopicClient{m,p,b->
        when {
            p=="/api/v1/fragments/search"->TopicFixtures.page(JSONObject().put("fragmentId",4).put("title","原视频导数课程"))
            m=="GET" && p.substringBefore('?')==TOPICS->if(exists)TopicFixtures.page(row()) else TopicFixtures.page()
            m=="GET" && p.contains("/fragments")->if(hasVideo)TopicFixtures.page(TopicFixtures.video()) else TopicFixtures.page()
            m=="GET" && p.contains("/segments")->if(hasVideo)TopicFixtures.page(TopicFixtures.segment()) else TopicFixtures.page()
            m=="GET"->row()
            else->{val op=journal.read()!!;writes+=op;assertEquals(op.body().toString(),if(m=="DELETE")op.body().toString() else b!!.toString());revision++
                when(op.kind){"CREATE","EDIT"->{exists=true;name=op.body().getString("name");description=op.body().getString("description")};"ADD"->hasVideo=true;"REMOVE"->hasVideo=false;"DELETE"->exists=false}
                val result=if(op.kind=="DELETE")JSONObject() else row();afterWrite(op);result}
        }
    }
    private fun scroll(tag:String){ui.onNodeWithTag("topics_list").performScrollToNode(hasTestTag(tag))}
    private fun click(tag:String){scroll(tag);dialogClick(tag)}
    private fun dialogClick(tag:String){ui.onNodeWithTag(tag).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick){it()}}
    private fun fill(tag:String,value:String){ui.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetText){it(AnnotatedString(value))}}
    private fun show(video:Long?=null,play:(VideoDestination)->Unit={}){ui.setContent{MaterialTheme{TopicScreen(client,journal,video,{},play)}};click("topics_refresh")}
    private fun open(){click("topics_open_7");scroll("topics_title");ui.onNodeWithTag("topics_title").assertTextEquals(name)}
    @Test fun createsEditsAndDeletesOnlyAfterExplicitConfirmationAndDurableJournal(){
        exists=false;show();click("topics_create");fill("topics_name","Java 后端");fill("topics_description","项目资料");assertEquals(0,writes.size);dialogClick("topics_save");scroll("topics_title");ui.onNodeWithTag("topics_title").assertTextEquals("Java 后端");assertNull(journal.value)
        click("topics_edit");fill("topics_name","毕业设计");dialogClick("topics_save");scroll("topics_title");ui.onNodeWithTag("topics_title").assertTextEquals("毕业设计")
        click("topics_delete");assertEquals(2,writes.size);dialogClick("topics_confirm");scroll("topics_empty");assertEquals(listOf("CREATE","EDIT","DELETE"),writes.map{it.kind});assertNull(journal.value)
    }
    @Test fun videoMembershipUsesItsOwnConfirmationAndNeverDeletesSource(){
        show(4);open();click("topics_add_current");assertEquals(0,writes.size);dialogClick("topics_confirm");assertEquals("ADD",writes.single().kind);assertEquals(4L,writes.single().video)
        click("topics_remove_video_4");assertEquals(1,writes.size);dialogClick("topics_confirm");scroll("topics_no_videos");assertEquals(listOf("ADD","REMOVE"),writes.map{it.kind});assertTrue(writes.all{it.video==4L})
    }
    @Test fun sharedSegmentPlaybackUsesOriginalIdAndExactTimeInsteadOfCopiedKnowledge(){
        var target:VideoDestination?=null;show(play={target=it});open();click("topics_tab_segments");click("topics_play_segment_5");assertEquals(VideoDestination(4,1234,3456),target);assertTrue(writes.isEmpty())
    }
    @Test fun candidateSearchIsReadOnlyAndSelectionStillNeedsAddConfirmation(){
        show();open();click("topics_pick_video");fill("topics_candidate_query","导数");dialogClick("topics_candidate_search");dialogClick("topics_candidate_4");assertTrue(writes.isEmpty());dialogClick("topics_confirm");assertEquals("ADD",writes.single().kind)
    }
    @Test fun lostResponseSurvivesRecreationWithoutAutomaticRetryOrNewUuid(){
        exists=false;var epoch by mutableIntStateOf(0);afterWrite={if(writes.size==1)throw java.io.IOException("fixture lost acknowledgement")}
        ui.setContent{MaterialTheme{key(epoch){TopicScreen(client,journal,null,{},{})}}};click("topics_create");fill("topics_name","中文专题");dialogClick("topics_save");val saved=journal.value!!
        // Dismiss the editor, which is disabled while the original write is unresolved.
        ui.onNodeWithText("取消").performSemanticsAction(SemanticsActions.OnClick){it()}
        ui.runOnIdle{epoch++};scroll("topics_pending");assertEquals(1,writes.size);assertEquals(saved,journal.value);click("topics_retry");scroll("topics_title");assertEquals(2,writes.size);assertEquals(writes[0],writes[1]);assertNull(journal.value)
    }
    @Test fun restoredPendingNeverSendsUntilUserRetriesAndConflictNeverRebasesIt(){
        journal.value=TopicPending.member(TopicFixtures.current(),4,true);val original=journal.value;afterWrite={throw AuthApiFailure(409,"TOPIC_CHANGED")};show();scroll("topics_pending");assertTrue(writes.isEmpty());click("topics_retry");scroll("topics_error");assertEquals(original,journal.value);assertEquals(1,writes.size)
        click("topics_refresh");assertEquals(1,writes.size);assertEquals(original,journal.value);click("topics_discard");assertNotNull(journal.value);dialogClick("topics_discard_confirm");assertNull(journal.value);assertEquals(1,writes.size)
    }
    @Test fun corruptJournalBlocksWritesUntilExplicitLocalClearWithNoServerMutation(){
        journal.broken=true;show();scroll("topics_create");ui.onNodeWithTag("topics_create").assertIsNotEnabled();click("topics_discard");assertTrue(journal.broken);dialogClick("topics_discard_confirm");click("topics_create");ui.onNodeWithTag("topics_name").assertExists();assertTrue(writes.isEmpty())
    }
    @Test fun journalWriteFailureStopsBeforeHttpAndDoesNotPretendTheRequestWasSaved(){
        exists=false;journal.failPut=true;show();click("topics_create");fill("topics_name","待保存专题");dialogClick("topics_save")
        ui.waitUntil(30_000){ui.onAllNodesWithText("操作未完成，请重试。").fetchSemanticsNodes().isNotEmpty()};assertTrue(writes.isEmpty());assertNull(journal.value)
    }
    @Test fun accountChangeCancelsSuspendedOldWriteAndDoesNotExposeOldFormOrJournal(){
        var owner by mutableLongStateOf(1);val journals=mapOf(1L to journal,2L to TopicMemoryJournal());var cancelled=false;afterWrite={try{awaitCancellation()}finally{cancelled=true}}
        ui.setContent{val current=owner;val scoped=remember(current){if(current==1L)client else TopicClient{_,_,_->TopicFixtures.page()}};MaterialTheme{key(current){TopicScreen(scoped,journals.getValue(current),null,{},{})}}};click("topics_create");fill("topics_name","旧账号私密专题");dialogClick("topics_save");ui.waitUntil(30_000){writes.size==1};ui.runOnIdle{owner=2};ui.waitUntil(30_000){cancelled};click("topics_create")
        assertEquals("",ui.onNodeWithTag("topics_name").fetchSemanticsNode().config[SemanticsProperties.EditableText].text);assertNotNull(journals.getValue(1).value);assertNull(journals.getValue(2).value);assertEquals(1,writes.size)
    }
    @Test fun editorRecreationKeepsEditIdentityAndOriginalRevisionInsteadOfCreatingAnotherTopic(){
        val restoration=StateRestorationTester(ui);restoration.setContent{MaterialTheme{TopicScreen(client,journal,null,{},{})}};open();click("topics_edit");fill("topics_name","改名后专题");restoration.emulateSavedInstanceStateRestore();dialogClick("topics_save");scroll("topics_title");assertEquals("EDIT",writes.single().kind);assertEquals(7L,writes.single().topic);assertEquals(1L,writes.single().body().getLong("revision"))
    }
    @Test fun darkLargeTextPaginationFilteringAndFailureStatesRemainUsable(){
        var fail=false;val paths=mutableListOf<String>();val pages=TopicClient{_,p,_->paths+=p;if(fail)throw java.io.IOException("fixture offline");if(p.contains("before=7"))TopicFixtures.page(TopicFixtures.row(6,"较早专题")) else TopicFixtures.page(TopicFixtures.row(),before=7)}
        ui.setContent{MaterialTheme(colorScheme=darkColorScheme()){val d=LocalDensity.current;CompositionLocalProvider(LocalDensity provides Density(d.density,1.6f)){TopicScreen(pages,journal,null,{},{})}}}
        click("topics_more");scroll("topics_open_6");ui.onNodeWithTag("topics_open_6").assertExists();scroll("topics_query");ui.onNodeWithTag("topics_query").performSemanticsAction(SemanticsActions.RequestFocus){it()};fill("topics_query","_%");click("topics_filter");ui.waitUntil(30_000){android.net.Uri.parse(paths.last()).getQueryParameter("keyword")=="_%"};ui.onNodeWithTag("topics_query").assertIsNotFocused();ui.runOnIdle{fail=true};click("topics_refresh");scroll("topics_error");ui.onNodeWithTag("topics_open_7").assertDoesNotExist();assertTrue(writes.isEmpty())
    }
}
