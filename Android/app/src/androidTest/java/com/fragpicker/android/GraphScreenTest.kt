package com.fragpicker.android

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.fragpicker.android.feature.graph.GraphScreen
import com.fragpicker.android.core.ui.VideoDestination
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

class GraphScreenTest {
    @get:Rule val ui = createComposeRule()
    @Test fun focusesAndOpensTimedRelationEvidence() {
        var played: VideoDestination? = null
        ui.setContent {
            GraphScreen({ path ->
                when {
                    path.startsWith("/api/v1/concepts") -> JSONObject("""{"items":[{"id":1,"name":"缓存","segments":2}]}""")
                    path.startsWith("/api/v1/graph/evidence") -> JSONObject("""{"items":[{"fragmentId":9,"ordinal":1,"text":"API 使用缓存","startMs":1200,"endMs":2200}],"truncated":false}""")
                    else -> JSONObject("""{"nodes":[{"id":1,"name":"缓存","segments":2},{"id":2,"name":"API","segments":1}],"edges":[{"sourceId":1,"targetId":2,"kind":"RELATED_TO","evidenceCount":1}],"truncated":false}""")
                }
            }, {}, { played = it })
        }
        ui.onNodeWithTag("graph_node_1").performClick()
        ui.onNodeWithTag("graph_canvas").assertExists()
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("graph_edge"))
        ui.onNodeWithTag("graph_edge").performClick()
        ui.onNodeWithTag("graph_play").performClick()
        assertEquals(VideoDestination(9,1200,2200,"API 使用缓存"),played)
    }
    @Test fun systemBackReturnsThroughEvidenceGraphAndSearchBeforeClosing() {
        var closed=false
        var requests=0
        ui.setContent { GraphScreen({ path ->
            requests++
            when {
                path.startsWith("/api/v1/concepts") -> JSONObject("""{"items":[{"id":1,"name":"缓存","segments":2}]}""")
                path.startsWith("/api/v1/graph/evidence") -> JSONObject("""{"items":[]}""")
                else -> JSONObject("""{"nodes":[{"id":1,"name":"缓存","segments":2},{"id":2,"name":"API","segments":1}],"edges":[{"sourceId":1,"targetId":2,"kind":"RELATED_TO","evidenceCount":1}]}""")
            }
        }, { closed=true }, {}) }
        fun back() {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            ui.waitForIdle()
        }
        ui.onNodeWithTag("graph_node_1").performClick()
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("graph_edge"))
        ui.onNodeWithTag("graph_edge").performClick()
        ui.onNodeWithText("依据已删除或暂不可用，请返回刷新。").assertExists()
        back()
        ui.onNodeWithTag("graph_canvas").assertExists()
        assertFalse(closed)
        back()
        ui.onNodeWithTag("graph_query").assertExists()
        assertFalse(closed)
        back()
        assertTrue(closed)
        assertTrue(requests>=5)
    }
    @Test fun canvasDragsPinchesResetsAndSelectsNeighbor() {
        var selected: Long? = null
        val nodes=listOf(
            JSONObject("""{"id":1,"name":"缓存","segments":2}"""),
            JSONObject("""{"id":2,"name":"API","segments":1}"""))
        ui.setContent {
            com.fragpicker.android.feature.graph.StarCanvas(nodes, emptyList(),1,{ selected=it })
        }
        val canvas=ui.onNodeWithTag("graph_canvas")
        fun state()=canvas.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription]
        val initial=state()
        canvas.performTouchInput { swipe(center, center + androidx.compose.ui.geometry.Offset(60f,30f),400) }
        assertNotEquals(initial,state())
        ui.onNodeWithTag("graph_reset").performClick()
        assertEquals(initial,state())
        canvas.performTouchInput {
            pinch(center + androidx.compose.ui.geometry.Offset(-25f,0f),
                center + androidx.compose.ui.geometry.Offset(25f,0f),
                center + androidx.compose.ui.geometry.Offset(-90f,0f),
                center + androidx.compose.ui.geometry.Offset(90f,0f),600)
        }
        assertNotEquals(initial,state())
        val percent=state().substringAfter("缩放 ").substringBefore("%").toInt()
        assertTrue(percent in 101..300)
        ui.onNodeWithTag("graph_reset").performClick()
        assertEquals(initial,state())
        canvas.performTouchInput {
            click(center + androidx.compose.ui.geometry.Offset(minOf(width,height)*.36f,0f))
        }
        ui.runOnIdle { assertEquals(2L,selected) }
    }

    @Test fun retriesThenShowsEmptyState() {
        var calls=0
        ui.setContent { GraphScreen({
            if (++calls==1) throw java.io.IOException("offline")
            JSONObject("""{"items":[]}""")
        }, {}, {}) }
        ui.onNodeWithTag("graph_retry").performClick()
        ui.onNodeWithText("还没有匹配的知识点。",substring=true).assertExists()
    }
}

class GraphDeviceIntegrationTest {
    @get:Rule val ui = androidx.compose.ui.test.junit4.createAndroidComposeRule<MainActivity>()
    @org.junit.After fun cleanup() = cleanupRealSession()
    @Test fun loadsOwnedGraphAndReturnsToTimedOriginal() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("realBackend") == "true" && args.getString("knowledgeFixture") == "true")
        org.junit.Assume.assumeTrue(args.getString("class") == javaClass.name)
        fun waitFor(matcher: SemanticsMatcher) = ui.waitUntil(45_000) {
            ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        }
        waitFor(hasTestTag("login_username") and isEnabled())
        ui.onNodeWithTag("login_username").performTextInput("android_fixture")
        ui.onNodeWithTag("login_password").performTextInput("Android-fixture-123!")
        ui.onNodeWithTag("login_submit").performScrollTo().performClick()
        waitFor(hasTestTag("home_graph"))
        ui.onNodeWithTag("home_graph").performScrollTo().performClick()
        waitFor(hasTestTag("graph_query"))
        waitFor(hasText("导数 ·", substring=true))
        ui.onNodeWithText("机密概念",substring=true).assertDoesNotExist()
        waitFor(hasText("技术独有概念 ·",substring=true))
        fun chooseDomain(code: String) {
            ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("graph_domain"))
            ui.onNodeWithTag("graph_domain").performClick()
            ui.onNodeWithTag("graph_domain_$code").performClick()
        }
        chooseDomain("TECHNOLOGY")
        waitFor(hasText("领域 · 科技"))
        waitFor(hasText("技术独有概念 ·",substring=true))
        ui.onNodeWithText("极限 ·",substring=true).assertDoesNotExist()
        ui.onNodeWithText("机密概念",substring=true).assertDoesNotExist()
        ui.onNodeWithText("导数 ·",substring=true).performClick()
        waitFor(hasTestTag("graph_canvas"))
        ui.onNodeWithText("极限 ·",substring=true).assertDoesNotExist()
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("graph_edge"))
        ui.onNodeWithTag("graph_edge").performClick()
        waitFor(hasTestTag("graph_play"))
        // The same text has independent transcript and OCR proofs, each with its own timestamp.
        ui.onAllNodesWithText("导数用于技术独有概念的变化分析。",substring=true).assertCountEquals(2)
        ui.onNodeWithText("回看 · 00:00").assertExists()
        ui.onNodeWithText("回看 · 00:02").assertExists()
        ui.onNodeWithText("导数描述函数的瞬时变化率。",substring=true).assertDoesNotExist()
        ui.onNodeWithText("返回").performClick()
        waitFor(hasTestTag("graph_canvas"))
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("concept_mentions"))
        ui.onNodeWithTag("concept_mentions").performClick()
        waitFor(hasTestTag("mentions_list"))
        waitFor(hasText("技术领域中的导数应用"))
        ui.onNodeWithText("导数与瞬时变化率课程").assertDoesNotExist()
        ui.onNodeWithText("机密概念",substring=true).assertDoesNotExist()
        ui.onNodeWithTag("mentions_close").performClick()
        ui.onNodeWithText("返回").performClick()
        waitFor(hasTestTag("graph_query"))
        chooseDomain("ALL")
        waitFor(hasText("极限 ·",substring=true))
        waitFor(hasText("技术独有概念 ·",substring=true))
        chooseDomain("LEARNING")
        waitFor(hasText("领域 · 学习"))
        waitFor(hasText("极限 ·",substring=true))
        ui.onNodeWithText("技术独有概念 ·",substring=true).assertDoesNotExist()
        ui.onNodeWithTag("graph_query").performTextInput("导数")
        ui.onNodeWithTag("graph_search").performClick()
        waitFor(hasText("导数 ·",substring=true))
        ui.onNodeWithText("导数 ·",substring=true).performClick()
        waitFor(hasTestTag("graph_canvas"))
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("concept_edit"))
        ui.onNodeWithTag("concept_edit").performClick()
        waitFor(hasTestTag("concept_name"))
        ui.onNodeWithTag("concept_name").performTextReplacement("瞬时变化率")
        ui.onNodeWithTag("concept_kind_METHOD").performClick()
        ui.onNodeWithTag("concept_save").performClick()
        waitFor(hasText("瞬时变化率 ·",substring=true))
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("concept_edit"))
        ui.onNodeWithTag("concept_edit").performClick()
        waitFor(hasTestTag("concept_alias_mode"))
        ui.onNodeWithTag("concept_kind_METHOD").assertIsSelected()
        ui.onNodeWithTag("concept_alias_mode").performClick()
        ui.onNodeWithTag("concept_name").performTextInput("derivative")
        ui.onNodeWithTag("concept_save").performClick()
        ui.waitUntil(45_000) { ui.onAllNodesWithTag("concept_save").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("返回").performClick()
        waitFor(hasTestTag("graph_query"))
        // Existing query is still 导数: the old name must resolve to the corrected label.
        waitFor(hasText("瞬时变化率 ·",substring=true))
        ui.onNodeWithTag("graph_query").performTextReplacement("not-in-fixture")
        ui.onNodeWithTag("graph_search").performClick()
        waitFor(hasText("还没有匹配的知识点。",substring=true))
        ui.onNodeWithTag("graph_query").performTextReplacement("derivative")
        ui.onNodeWithTag("graph_search").performClick()
        waitFor(hasText("瞬时变化率 ·",substring=true))
        ui.onNodeWithText("瞬时变化率 ·",substring=true).performClick()
        waitFor(hasTestTag("graph_canvas"))
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("concept_merge"))
        ui.onNodeWithTag("concept_merge").performClick()
        waitFor(hasTestTag("merge_query"))
        ui.onNodeWithTag("merge_query").performTextInput("极限")
        ui.onNodeWithTag("merge_search").performClick()
        val targetCandidate = hasText("极限") and hasClickAction() and !hasSetTextAction()
        waitFor(targetCandidate)
        ui.onNode(targetCandidate).performClick()
        ui.onNodeWithText("确认：瞬时变化率 → 极限").assertExists()
        ui.onNodeWithTag("merge_confirm").performClick()
        ui.waitUntil(45_000) { ui.onAllNodesWithTag("merge_confirm").fetchSemanticsNodes().isEmpty() }
        waitFor(hasText("极限 ·",substring=true))
        ui.onNodeWithText("瞬时变化率 ·",substring=true).assertDoesNotExist()
        ui.onNodeWithText("返回").performClick()
        waitFor(hasTestTag("graph_query"))
        ui.onNodeWithTag("graph_query").performTextReplacement("not-in-fixture")
        ui.onNodeWithTag("graph_search").performClick()
        waitFor(hasText("还没有匹配的知识点。",substring=true))
        ui.onNodeWithTag("graph_query").performTextReplacement("derivative")
        ui.onNodeWithTag("graph_search").performClick()
        waitFor(hasText("极限 ·",substring=true))
        ui.onNodeWithText("瞬时变化率 ·",substring=true).assertDoesNotExist()
        ui.onNodeWithText("极限 ·",substring=true).performClick()
        waitFor(hasTestTag("graph_canvas"))
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("relation_edit"))
        ui.onNodeWithTag("relation_edit").performClick()
        waitFor(hasTestTag("relation_hidden"))
        ui.onNodeWithTag("relation_kind_PART_OF").performClick()
        ui.onNodeWithTag("relation_reverse").performClick()
        ui.onNodeWithTag("relation_save").performClick()
        ui.waitUntil(45_000){ui.onAllNodesWithTag("relation_save").fetchSemanticsNodes().isEmpty()}
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("relation_edit"))
        ui.onNodeWithTag("relation_edit").performClick()
        waitFor(hasTestTag("relation_hidden"))
        ui.onNodeWithTag("relation_kind_PART_OF").assertIsSelected()
        ui.onNodeWithTag("relation_reverse").assertIsOn()
        ui.onNodeWithTag("relation_hidden").performClick()
        ui.onNodeWithTag("relation_save").performClick()
        ui.waitUntil(45_000){ui.onAllNodesWithTag("relation_save").fetchSemanticsNodes().isEmpty()}
        waitFor(hasText("此节点暂时没有关联关系。"))
        ui.onNodeWithTag("graph_edge").assertDoesNotExist()
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("hidden_relations"))
        ui.onNodeWithTag("hidden_relations").performClick()
        waitFor(hasTestTag("hidden_manage"))
        ui.onNodeWithTag("hidden_manage").performClick()
        waitFor(hasTestTag("relation_hidden"))
        ui.onNodeWithTag("relation_kind_PART_OF").assertIsSelected()
        ui.onNodeWithTag("relation_reverse").assertIsOn()
        ui.onNodeWithTag("relation_hidden").assertIsOn().performClick()
        ui.onNodeWithTag("relation_save").performClick()
        waitFor(hasText("这个概念没有已隐藏的关系。"))
        ui.onNodeWithTag("hidden_close").performClick()
        waitFor(hasTestTag("graph_canvas"))
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("graph_edge"))
        ui.onAllNodesWithTag("graph_edge")[0].performClick()
        try { waitFor(hasTestTag("graph_play")) } catch (failure: Throwable) {
            throw AssertionError(ui.onRoot().printToString(), failure)
        }
        ui.onNodeWithText("导数描述函数的瞬时变化率。",substring=true).assertExists()
        ui.onNodeWithText("返回").performClick()
        waitFor(hasTestTag("graph_canvas"))
        ui.onNodeWithTag("graph_list").performScrollToNode(hasTestTag("concept_mentions"))
        ui.onNodeWithTag("concept_mentions").performClick()
        waitFor(hasTestTag("mentions_list"))
        waitFor(hasText("视频转写"))
        ui.onNodeWithText("画面文字").assertExists()
        ui.onAllNodesWithText("导数与瞬时变化率课程").assertCountEquals(2)
        ui.onNodeWithText("回看 · 00:02").assertExists()
        ui.onNodeWithText("导数描述函数的瞬时变化率。",substring=true).assertExists()
        ui.onNodeWithText("技术领域中的导数应用").assertDoesNotExist()
        ui.onNodeWithText("机密概念",substring=true).assertDoesNotExist()
        ui.onNodeWithText("回看 · 00:00 — 00:03").performClick()
        waitFor(hasTestTag("detail_page"))
        ui.onNodeWithText("导数与瞬时变化率课程").assertExists()
        ui.onNodeWithText("命中片段 · 00:00").assertExists()
    }
}
class ConceptEditorTest {
    @get:Rule val ui = createComposeRule()
    private fun node()=JSONObject("""{"id":3,"name":"API","kind":"TERM"}""")
    @Test fun preservesDraftAfterFailureAndSendsExpectedNameOnRetry() {
        var count=0
        var saved=false
        ui.setContent {
            com.fragpicker.android.feature.graph.ConceptEditor(node(), { method,path,body ->
                assertEquals("PUT",method);assertEquals("/api/v1/concepts/3",path)
                assertEquals("API",body.getString("expectedName"))
                assertEquals("接口",body.getString("name"))
                assertEquals("METHOD",body.getString("kind"))
                if (++count==1) throw java.io.IOException("offline")
                JSONObject().put("id",3)
            }, {}, { saved=true })
        }
        ui.onNodeWithTag("concept_name").performTextReplacement("接口")
        ui.onNodeWithTag("concept_kind_METHOD").performClick()
        ui.onNodeWithTag("concept_save").performClick()
        ui.onNodeWithTag("concept_error").assertExists()
        ui.onNodeWithTag("concept_name").assertTextContains("接口")
        ui.onNodeWithTag("concept_save").performClick()
        ui.runOnIdle { assertTrue(saved);assertEquals(2,count) }
    }
    @Test fun addsAliasOnlyAfterConfirmationAndBlocksBlankInput() {
        var calls=0
        ui.setContent {
            com.fragpicker.android.feature.graph.ConceptEditor(node(), { method,path,body ->
                calls++
                assertEquals("POST",method);assertEquals("/api/v1/concepts/3/aliases",path)
                assertEquals(1,body.length());assertEquals("Application Interface",body.getString("name"))
                JSONObject().put("id",3)
            }, {}, {})
        }
        ui.onNodeWithTag("concept_alias_mode").performClick()
        ui.onNodeWithTag("concept_save").assertIsNotEnabled()
        ui.onNodeWithTag("concept_name").performTextInput("Application Interface")
        ui.runOnIdle { assertEquals(0,calls) }
        ui.onNodeWithTag("concept_save").performClick()
        ui.runOnIdle { assertEquals(1,calls) }
    }
}

class ConceptMergeDialogTest {
    @get:Rule val ui=createComposeRule()
    @Test fun excludesSelfAndRequiresExplicitConfirmationWithBothExpectedNames() {
        var writes=0
        var result:Long?=null
        ui.setContent {
            com.fragpicker.android.feature.graph.ConceptMergeDialog(
                JSONObject("""{"id":1,"name":"接口"}"""),
                { JSONObject("""{"items":[{"id":1,"name":"接口"},{"id":2,"name":"API"}]}""") },
                { method,path,body ->
                    writes++
                    assertEquals("POST",method);assertEquals("/api/v1/concepts/1/merge",path)
                    assertEquals(2,body.getLong("targetId"))
                    assertEquals("接口",body.getString("expectedSourceName"))
                    assertEquals("API",body.getString("expectedTargetName"))
                    JSONObject().put("id",2)
                }, {}, {result=it})
        }
        ui.onNodeWithTag("merge_confirm").assertIsNotEnabled()
        ui.onNodeWithTag("merge_query").performTextInput("API")
        ui.onNodeWithTag("merge_search").performClick()
        ui.onNodeWithTag("merge_target_1").assertDoesNotExist()
        ui.onNodeWithTag("merge_target_2").performClick()
        ui.runOnIdle {assertEquals(0,writes)}
        ui.onNodeWithText("确认：接口 → API").assertExists()
        ui.onNodeWithTag("merge_confirm").performClick()
        ui.runOnIdle {assertEquals(1,writes);assertEquals(2L,result)}
    }
    @Test fun failureKeepsSelectedTargetAndAllowsRetry() {
        var count=0
        ui.setContent {
            com.fragpicker.android.feature.graph.ConceptMergeDialog(JSONObject("""{"id":1,"name":"接口"}"""),
                {JSONObject("""{"items":[{"id":2,"name":"API"}]}""")},
                {_,_,_-> if(++count==1) throw java.io.IOException("offline") else JSONObject().put("id",2)}, {}, {})
        }
        ui.onNodeWithTag("merge_query").performTextInput("API")
        ui.onNodeWithTag("merge_search").performClick()
        ui.onNodeWithTag("merge_target_2").performClick()
        ui.onNodeWithTag("merge_confirm").performClick()
        ui.onNodeWithTag("merge_error").assertExists()
        ui.onNodeWithText("确认：接口 → API").assertExists()
        ui.onNodeWithTag("merge_confirm").performClick()
        ui.runOnIdle {assertEquals(2,count)}
    }
}

class RelationEditorTest {
    @get:Rule val ui=createComposeRule()
    private fun edge()=JSONObject("""{"sourceId":8,"targetId":2,"kind":"PART_OF","originalSourceId":2,"originalTargetId":8,"originalKind":"RELATED_TO"}""")
    @Test fun savesHiddenCorrectionWithOriginalIdentityAndServerRevision() {
        var writes=0
        var done=false
        ui.setContent {
            com.fragpicker.android.feature.graph.RelationEditor(edge(),
                {path->assertEquals("/api/v1/graph/preferences?source=2&target=8&kind=RELATED_TO",path)
                    JSONObject("""{"hidden":false,"correctedKind":null,"reversed":false,"revision":4}""")},
                {method,path,body->
                    writes++
                    assertEquals("PUT",method);assertTrue(path.contains("source=2"))
                    assertEquals(4,body.getLong("expectedRevision"))
                    assertTrue(body.getBoolean("hidden"));assertTrue(body.getBoolean("reversed"))
                    assertEquals("PART_OF",body.getString("correctedKind"))
                    JSONObject().put("revision",5)
                },{}, {done=true})
        }
        ui.onNodeWithTag("relation_hidden").performClick()
        ui.onNodeWithTag("relation_kind_PART_OF").performClick()
        ui.onNodeWithTag("relation_reverse").performClick()
        ui.runOnIdle{assertEquals(0,writes)}
        ui.onNodeWithTag("relation_save").performClick()
        ui.runOnIdle{assertEquals(1,writes);assertTrue(done)}
    }
    @Test fun conflictRequiresReloadBeforeSavingNewRevision() {
        var reads=0;var writes=0
        ui.setContent {
            com.fragpicker.android.feature.graph.RelationEditor(edge(),
                {JSONObject().put("hidden",false).put("correctedKind",JSONObject.NULL).put("reversed",false).put("revision",++reads)},
                {_,_,body->
                    if(++writes==1)throw com.fragpicker.android.core.auth.AuthApiFailure(409,"RELATION_CHANGED")
                    assertEquals(2,body.getLong("expectedRevision"));JSONObject().put("revision",3)
                }, {}, {})
        }
        ui.onNodeWithTag("relation_save").performClick()
        ui.onNodeWithTag("relation_error").assertExists()
        ui.onNodeWithTag("relation_save").assertIsNotEnabled()
        ui.onNodeWithTag("relation_reload").performClick()
        ui.onNodeWithTag("relation_save").assertIsEnabled().performClick()
        ui.runOnIdle{assertEquals(2,reads);assertEquals(2,writes)}
    }
    @Test fun retriesLoadFailureAndRetainsDraftOnWriteFailure() {
        var reads=0;var writes=0
        ui.setContent {
            com.fragpicker.android.feature.graph.RelationEditor(edge(),
                {if(++reads==1)throw java.io.IOException("offline")
                    JSONObject("""{"hidden":false,"correctedKind":null,"reversed":false,"revision":0}""")},
                {_,_,body->writes++;assertTrue(body.getBoolean("hidden"));if(writes==1)throw java.io.IOException("offline")
                    JSONObject().put("revision",1)}, {}, {})
        }
        ui.onNodeWithTag("relation_reload").performClick()
        ui.onNodeWithTag("relation_hidden").performClick()
        ui.onNodeWithTag("relation_save").performClick()
        ui.onNodeWithTag("relation_error").assertExists()
        ui.onNodeWithTag("relation_hidden").assertIsOn()
        ui.onNodeWithTag("relation_save").performClick()
        ui.runOnIdle{assertEquals(2,writes)}
    }
}

class HiddenRelationsTest {
    @get:Rule val ui=createComposeRule()
    @Test fun pagesThenRestoresThroughRevisionedEditor() {
        var restored=false
        var writes=0
        ui.setContent {
            com.fragpicker.android.feature.graph.HiddenRelations(1,{path->
                when {
                    path.contains("/hidden") && restored -> JSONObject("""{"items":[{"originalSourceId":1,"originalTargetId":3,"originalKind":"RELATED_TO","sourceName":"API","targetName":"SQL","revision":1}],"next":null}""")
                    path.contains("afterSource=1") -> JSONObject("""{"items":[{"originalSourceId":1,"originalTargetId":3,"originalKind":"RELATED_TO","sourceName":"API","targetName":"SQL","revision":1}],"next":null}""")
                    path.contains("/hidden") -> JSONObject("""{"items":[{"originalSourceId":1,"originalTargetId":2,"originalKind":"RELATED_TO","sourceName":"API","targetName":"HTTP","revision":1}],"next":{"source":1,"target":2,"kind":"RELATED_TO"}}""")
                    else -> JSONObject("""{"hidden":true,"correctedKind":null,"reversed":false,"revision":1}""")
                }
            },{method,path,body->
                assertEquals("PUT",method);assertTrue(path.contains("source=1"));assertEquals(1,body.getLong("expectedRevision"))
                assertFalse(body.getBoolean("hidden"));writes++;restored=true;JSONObject().put("revision",2)
            },{})
        }
        ui.onNodeWithTag("hidden_more").performClick()
        ui.onNodeWithText("API → SQL").assertExists()
        ui.onAllNodesWithTag("hidden_manage")[0].performClick()
        ui.onNodeWithTag("relation_hidden").assertIsOn().performClick()
        ui.runOnIdle{assertEquals(0,writes)}
        ui.onNodeWithTag("relation_save").performClick()
        ui.onNodeWithText("API → HTTP").assertDoesNotExist()
        ui.onNodeWithText("API → SQL").assertExists()
        ui.runOnIdle{assertEquals(1,writes)}
    }
    @Test fun failedReadIsNotShownAsEmptyAndCanRetry() {
        var calls=0
        ui.setContent {
            com.fragpicker.android.feature.graph.HiddenRelations(1,{
                if(++calls==1)throw java.io.IOException("offline")
                JSONObject("""{"items":[],"next":null}""")
            },{_,_,_->error("unexpected write")},{})
        }
        ui.onNodeWithText("这个概念没有已隐藏的关系。").assertDoesNotExist()
        ui.onNodeWithTag("hidden_retry").performClick()
        ui.onNodeWithText("这个概念没有已隐藏的关系。").assertExists()
    }
}

class ConceptMentionsTest {
    @get:Rule val ui=createComposeRule()
    @Test fun pagesTimedTextAndOcrAndRoutesBothVideos() {
        val played=mutableListOf<VideoDestination>()
        ui.setContent {
            com.fragpicker.android.feature.graph.ConceptMentions(3,{path->
                if(path.contains("afterFragment=9&afterOrdinal=0"))
                    JSONObject("""{"conceptId":3,"items":[{"fragmentId":10,"ordinal":1,"title":"画面课","sourceKind":"OCR","startMs":2000,"endMs":2000,"text":"API界面"}],"next":null}""")
                else JSONObject("""{"conceptId":3,"items":[{"fragmentId":9,"ordinal":0,"title":"讲解课","sourceKind":"TRANSCRIPT","startMs":0,"endMs":1200,"text":"API原文"}],"next":{"fragmentId":9,"ordinal":0}}""")
            },{}, {played.add(it)})
        }
        ui.onNodeWithTag("mention_play_9_0").performClick()
        ui.onNodeWithTag("mentions_more").performClick()
        ui.onNodeWithTag("mentions_list").performScrollToNode(hasTestTag("mention_play_10_1"))
        ui.onNodeWithTag("mention_play_10_1").performClick()
        ui.runOnIdle{assertEquals(listOf(VideoDestination(9,0,1200,"API原文"),VideoDestination(10,2000,null,"API界面")),played)}
    }
    @Test fun rejectsWrongConceptAndRetriesWithoutShowingFalseEmpty() {
        var reads=0
        ui.setContent{
            com.fragpicker.android.feature.graph.ConceptMentions(3,{
                JSONObject().put("conceptId",if(++reads==1)4 else 3).put("items",org.json.JSONArray()).put("next",JSONObject.NULL)
            },{}, {})
        }
        ui.onNodeWithText("暂时没有可用的原文片段",substring=true).assertDoesNotExist()
        ui.onNodeWithTag("mentions_retry").performClick()
        ui.onNodeWithText("暂时没有可用的原文片段",substring=true).assertExists()
    }
}

class GraphDomainTest {
    @get:Rule val ui=createComposeRule()
    @Test fun selectedDomainFlowsThroughConceptGraphAndSourceRequests() {
        val paths=mutableListOf<String>()
        var played:VideoDestination?=null
        ui.setContent {
            com.fragpicker.android.feature.graph.GraphScreen({path->
                paths.add(path)
                when {
                    path.contains("/segments") -> JSONObject("""{"conceptId":7,"items":[{"fragmentId":9,"ordinal":0,"title":"开发课","sourceKind":"TRANSCRIPT","startMs":0,"endMs":1000,"text":"API说明"}],"next":null}""")
                    path.startsWith("/api/v1/graph/") -> JSONObject("""{"nodes":[{"id":7,"name":"API","segments":1}],"edges":[],"truncated":false}""")
                    path.contains("domain=TECHNOLOGY") -> JSONObject("""{"items":[{"id":7,"name":"API","segments":1}]}""")
                    else -> JSONObject("""{"items":[]}""")
                }
            },{}, {played=it})
        }
        ui.onNodeWithTag("graph_domain").performClick()
        ui.onNodeWithTag("graph_domain_TECHNOLOGY").performClick()
        ui.onNodeWithTag("graph_node_7").performClick()
        ui.onNodeWithTag("concept_mentions").performClick()
        ui.onNodeWithTag("mention_play_9_0").performClick()
        ui.runOnIdle {
            assertTrue(paths.any{it.startsWith("/api/v1/concepts?") && it.contains("domain=TECHNOLOGY")})
            assertTrue(paths.any{it.startsWith("/api/v1/graph/7?") && it.contains("domain=TECHNOLOGY")})
            assertTrue(paths.contains("/api/v1/concepts/7/segments?domain=TECHNOLOGY"))
            assertEquals(VideoDestination(9,0,1000,"API说明"),played)
        }
        ui.onNodeWithText("返回").performClick()
        ui.onNodeWithTag("graph_domain").performClick()
        ui.onNodeWithTag("graph_domain_ALL").performClick()
        ui.onNodeWithTag("graph_node_7").assertDoesNotExist()
        ui.runOnIdle{assertTrue(paths.last().startsWith("/api/v1/concepts?"));assertFalse(paths.last().contains("domain="))}
    }
}
