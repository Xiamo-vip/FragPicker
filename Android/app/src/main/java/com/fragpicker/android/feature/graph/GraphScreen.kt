package com.fragpicker.android.feature.graph

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.core.ui.LocalNavigationInset
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.math.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GraphScreen(request: suspend (String) -> JSONObject, close: () -> Unit, play: (VideoDestination) -> Unit,
    write: (suspend (String,String,JSONObject) -> JSONObject)? = null) {
    var domain by rememberSaveable { mutableStateOf<String?>(null) }
    var domainMenu by remember { mutableStateOf(false) }
    suspend fun read(path:String):JSONObject {
        val scoped=path.startsWith("/api/v1/concepts") ||
            path.startsWith("/api/v1/graph/") && !path.startsWith("/api/v1/graph/preferences")
        val suffix=domain?.takeIf{scoped}?.let{(if(path.contains('?'))"&" else "?")+"domain=$it"} ?: ""
        return request(path+suffix)
    }
    var showingHidden by remember { mutableStateOf(false) }
    var showingMentions by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf<JSONObject?>(null) }
    var relationEditing by remember { mutableStateOf<JSONObject?>(null) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var focus by rememberSaveable { mutableStateOf<Long?>(null) }
    var edge by remember { mutableStateOf<JSONObject?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var data by remember(domain, focus, edge, submitted, retry) { mutableStateOf<JSONObject?>(null) }
    var error by remember(domain, focus, edge, submitted, retry) { mutableStateOf<String?>(null) }
    var simple by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(domain, focus, edge, submitted, retry) {
        data = null
        error = null
        try {
            val relation = edge
            val path = when {
                relation != null -> "/api/v1/graph/evidence?source=${relation.getLong("sourceId")}&target=${relation.getLong("targetId")}&kind=${relation.getString("kind")}"
                focus != null -> "/api/v1/graph/$focus?limit=30"
                else -> "/api/v1/concepts?query=" + URLEncoder.encode(submitted, "UTF-8")
            }
            data = read(path)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = failureMessage(failure) }
    }
    editing?.let { node ->
        if (write != null) ConceptEditor(node, write, { editing = null }, { editing = null; retry++ })
    }
    merging?.let { source ->
        if (write != null) ConceptMergeDialog(source, {path->read(path)}, write, { merging=null }, { target ->
            merging=null; focus=target; edge=null; retry++
        })
    }
    relationEditing?.let { relation ->
        if (write != null) RelationEditor(relation, {path->read(path)}, write, { relationEditing=null }, {
            relationEditing=null; edge=null; retry++
        })
    }
    if (showingHidden && focus != null && write != null) {
        HiddenRelations(focus!!,{path->read(path)},write,{showingHidden=false;retry++})
    }
    if (showingMentions && focus != null) {
        ConceptMentions(focus!!,{path->read(path)},{showingMentions=false},{target->showingMentions=false;play(target)})
    }
    val navigateBack: () -> Unit = { if (edge != null) edge = null else if (focus != null) focus = null else close() }
    BackHandler(onBack = navigateBack)
    val listState = key(domain, focus, edge, submitted, retry) { rememberLazyListState() }
    val displayedFocus = focus
    val displayedEdge = edge
    Scaffold(topBar = { TopAppBar(title = { Text("知识星图") }, navigationIcon = {
        TextButton(onClick = navigateBack) { Text("返回") }
    }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(bottom = LocalNavigationInset.current).testTag("graph_list"), state = listState,
            contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (displayedFocus == null) item {
                Box {
                    TextButton(onClick={domainMenu=true},modifier=Modifier.testTag("graph_domain")) {
                        Text("领域 · "+(domain?.let{categoryLabel(it)} ?: "全部"))
                    }
                    DropdownMenu(expanded=domainMenu,onDismissRequest={domainMenu=false}) {
                        listOf<String?>(null,"LEARNING","TECHNOLOGY","LIFESTYLE","HEALTH","FINANCE","ART","ENTERTAINMENT","OTHER").forEach{code->
                            DropdownMenuItem(text={Text(code?.let{categoryLabel(it)} ?: "全部")},
                                onClick={domainMenu=false;domain=code},
                                modifier=Modifier.testTag("graph_domain_${code ?: "ALL"}"))
                        }
                    }
                }
                OutlinedTextField(query, { query = it.take(128) }, label = { Text("搜索知识点") },
                    modifier = Modifier.fillMaxWidth().testTag("graph_query"), singleLine = true)
                Button(onClick = { submitted = query; retry++ }, modifier = Modifier.testTag("graph_search")) { Text("查找") }
            }
            if (data == null && error == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            error?.let { message -> item {
                Text(message, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { retry++ }, modifier = Modifier.testTag("graph_retry")) { Text("重试") }
            } }
            data?.let { page ->
                if (displayedFocus == null) {
                    val nodes = page.getJSONArray("items").objects()
                    if (nodes.isEmpty()) item { Text("还没有匹配的知识点。新视频整理完成后会关联有原文依据的概念。") }
                    items(nodes, key = { it.getLong("id") }) { node ->
                        TextButton(onClick = { focus = node.getLong("id") }, modifier = Modifier.testTag("graph_node_${node.getLong("id")}")) {
                            Text("${node.getString("name")} · ${node.getLong("segments")} 段")
                        }
                    }
                    if (page.optionalLong("nextAfter") != null) item { Text("当前展示前 20 个，请搜索缩小范围") }
                } else if (displayedEdge != null) {
                    val evidence = page.getJSONArray("items").objects()
                    item { Text("关系依据 · " + displayedEdge!!.getString("kind")); Text("同段出现只表示相关，不代表观点一致或前置关系。") }
                    if (evidence.isEmpty()) item { Text("依据已删除或暂不可用，请返回刷新。") }
                    items(evidence) { proof ->
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(proof.getString("text"))
                                TextButton(onClick = {
                                    val start = proof.getLong("startMs")
                                    play(VideoDestination(proof.getLong("fragmentId"), start,
                                        proof.getLong("endMs").takeIf { it > start }, proof.getString("text")))
                                }, modifier = Modifier.testTag("graph_play")) { Text("回看 · " + timestamp(proof.getLong("startMs"))) }
                            }
                        }
                    }
                    if (page.optBoolean("truncated")) item { Text("仅展示部分依据。") }
                } else {
                    val nodes = page.getJSONArray("nodes").objects()
                    val edges = page.getJSONArray("edges").objects()
                    item {
                        OutlinedButton(onClick={showingMentions=true},modifier=Modifier.testTag("concept_mentions")){Text("关联片段")}
                        if (write != null) {
                            val current = nodes.first { it.getLong("id") == displayedFocus }
                            OutlinedButton(onClick = { editing = current }, modifier = Modifier.testTag("concept_edit")) { Text("纠正此概念") }
                            OutlinedButton(onClick = { merging = current }, modifier = Modifier.testTag("concept_merge")) { Text("合并此概念") }
                            OutlinedButton(onClick={showingHidden=true},modifier=Modifier.testTag("hidden_relations")){Text("已隐藏关系")}
                        }
                        Row { Text("简化视图", Modifier.weight(1f)); Switch(simple, { simple = it }) }
                        if (!simple) StarCanvas(nodes, edges, displayedFocus!!, { focus = it })
                    }
                    if (page.optBoolean("truncated")) item { Text("当前为局部星图，可聚焦相邻节点继续探索。") }
                    items(nodes) { node ->
                        TextButton(onClick = { focus = node.getLong("id") }, modifier = Modifier.testTag("graph_node_${node.getLong("id")}")) {
                            Text("${node.getString("name")} · ${node.getLong("segments")} 段")
                        }
                    }
                    if (edges.isEmpty()) item { Text("此节点暂时没有关联关系。") }
                    items(edges) { relation ->
                        val names = nodes.associate { it.getLong("id") to it.getString("name") }
                        OutlinedButton(onClick = { edge = relation }, modifier = Modifier.testTag("graph_edge")) {
                            Text("${names[relation.getLong("sourceId")]} → ${names[relation.getLong("targetId")]} · ${relation.getLong("evidenceCount")} 条依据")
                        }
                        if (write != null) TextButton(onClick={relationEditing=relation},
                            modifier=Modifier.testTag("relation_edit")) { Text("管理关系") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun StarCanvas(nodes: List<JSONObject>, edges: List<JSONObject>, focus: Long, select: (Long) -> Unit) {
    var zoom by remember(focus) { mutableFloatStateOf(1f) }
    var pan by remember(focus) { mutableStateOf(Offset.Zero) }
    var bounds by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val positions = remember(nodes, focus, bounds, zoom, pan) {
        val center = Offset(bounds.width / 2f, bounds.height / 2f) + pan
        val others = nodes.filter { it.getLong("id") != focus }
        buildMap {
            put(focus, center)
            others.forEachIndexed { index, node ->
                val angle = 2 * PI * index / maxOf(1, others.size)
                val radius = minOf(bounds.width, bounds.height) * .36f * zoom
                put(node.getLong("id"), center + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * radius)
            }
        }
    }
    val ink = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outline
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("缩放 ${(zoom * 100).roundToInt()}%", Modifier.weight(1f))
            TextButton(onClick = { zoom = 1f; pan = Offset.Zero }, modifier = Modifier.testTag("graph_reset")) {
                Text("重置视图")
            }
        }
        Canvas(Modifier.fillMaxWidth().height(280.dp).testTag("graph_canvas")
            .onSizeChanged { bounds = it }
            .semantics {
                contentDescription = "可拖动缩放的知识星图，节点名称和关系可在下方列表访问"
                stateDescription = "缩放 ${(zoom * 100).roundToInt()}%，偏移 ${pan.x.roundToInt()},${pan.y.roundToInt()}"
            }
            .pointerInput(focus) { detectTransformGestures { _, delta, scale, _ ->
                zoom = (zoom * scale).coerceIn(.5f, 3f)
                pan = Offset((pan.x + delta.x).coerceIn(-size.width.toFloat(), size.width.toFloat()),
                    (pan.y + delta.y).coerceIn(-size.height.toFloat(), size.height.toFloat()))
            } }
            .pointerInput(positions) { detectTapGestures { tap ->
                positions.minByOrNull { (_, point) -> (point - tap).getDistance() }
                    ?.takeIf { (_, point) -> (point - tap).getDistance() < 36.dp.toPx() }
                    ?.let { select(it.key) }
            } }) {
            edges.forEach { edge ->
                val a = positions[edge.getLong("sourceId")]
                val b = positions[edge.getLong("targetId")]
                if (a != null && b != null) drawLine(line.copy(alpha = .45f), a, b,
                    (1 + ln(1 + edge.getDouble("evidenceCount"))).toFloat())
            }
            nodes.forEach { node -> positions[node.getLong("id")]?.let { point ->
                drawCircle(ink.copy(alpha = .12f), 24.dp.toPx(), point)
                drawCircle(ink, (6 + ln(1 + node.getDouble("segments"))).toFloat().dp.toPx(), point)
            } }
        }
    }
}
