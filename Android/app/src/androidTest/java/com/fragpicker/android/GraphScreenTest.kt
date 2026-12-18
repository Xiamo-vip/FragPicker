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
