package com.fragpicker.android.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.ui.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.time.LocalDate

private val categories = listOf("LEARNING", "TECHNOLOGY", "LIFESTYLE", "HEALTH", "FINANCE", "ART", "ENTERTAINMENT", "OTHER")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    onBack: () -> Unit,
    search: suspend (JSONObject) -> List<JSONObject>,
    result: @Composable (JSONObject) -> Unit
) {
    BackHandler(onBack = onBack)
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    var author by rememberSaveable { mutableStateOf("") }
    var keyword by rememberSaveable { mutableStateOf("") }
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var submitted by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var hits by remember { mutableStateOf<List<JSONObject>?>(null) }
    val request = JSONObject().put("query", query.trim()).put("limit", 20)
        .put("author", author.trim().ifEmpty { null }).put("keyword", keyword.trim().ifEmpty { null })
        .put("fromDate", from.trim().ifEmpty { null }).put("toDate", to.trim().ifEmpty { null })
        .put("category", category).toString()

    fun submit() {
        keyboard?.hide()
        val dates = listOf(from, to).map { it.trim() }
        val invalid = dates.any { it.isNotEmpty() && runCatching { LocalDate.parse(it).year in 1000..9999 }.getOrDefault(false).not() }
        error = when {
            query.isBlank() -> "请输入想找的知识。"
            invalid -> "日期格式为 YYYY-MM-DD，请检查日期。"
            dates.all { it.isNotEmpty() } && dates.first() > dates.last() -> "开始日期应早于或等于结束日期。"
            else -> null
        }
        if (error != null) { submitted = null; hits = null; return }
        submitted = request
        expanded = false
        revision++
    }

    // Reissue only the last submitted query on return, never persist account results in a Bundle.
    LaunchedEffect(submitted, revision) {
        val body = submitted ?: return@LaunchedEffect
        loading = true
        hits = null
        error = null
        try {
            hits = search(JSONObject(body))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failureMessage(failure)
        } finally { loading = false }
    }
    Scaffold(containerColor = Color.Transparent, topBar = {
        TopAppBar(title = { Text("搜索知识库") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回首页") }
        }, colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent))
    }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding().testTag("search_list"),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = LocalNavigationInset.current + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                OutlinedTextField(query, { query = it.take(256) }, singleLine = true,
                    label = { Text("还记得哪些细节？") }, placeholder = { Text("比如：讲变化率的数学视频") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    modifier = Modifier.fillMaxWidth().testTag("search_query"))
            }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val n = listOf(author, keyword, from, to, category.orEmpty()).count { it.isNotBlank() }
                    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("search_filters")) {
                        Text(if (expanded) "收起筛选" else if (n == 0) "筛选" else "筛选 · $n")
                    }
                    Button(onClick = ::submit, enabled = !loading || request != submitted,
                        modifier = Modifier.testTag("search_submit")) { Text("搜索") }
                }
            }
            if (expanded) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(keyword, { keyword = it.take(64) }, singleLine = true, label = { Text("必须包含的关键词") },
                        modifier = Modifier.fillMaxWidth().testTag("search_keyword"))
                    OutlinedTextField(author, { author = it.take(100) }, singleLine = true, label = { Text("作者") },
                        modifier = Modifier.fillMaxWidth().testTag("search_author"))
                    OutlinedTextField(from, { from = it.take(10) }, singleLine = true, label = { Text("收藏开始日期 YYYY-MM-DD") },
                        modifier = Modifier.fillMaxWidth().testTag("search_from"))
                    OutlinedTextField(to, { to = it.take(10) }, singleLine = true, label = { Text("收藏结束日期 YYYY-MM-DD") },
                        modifier = Modifier.fillMaxWidth().testTag("search_to"))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        categories.forEach { code ->
                            FilterChip(selected = category == code, onClick = { category = if (category == code) null else code },
                                label = { Text(categoryLabel(code)) })
                        }
                    }
                    TextButton(onClick = { author = ""; keyword = ""; from = ""; to = ""; category = null }) { Text("清空筛选") }
                    Button(onClick = ::submit, modifier = Modifier.fillMaxWidth()) { Text("应用筛选并搜索") }
                }
            }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
            if (submitted == null && error == null) item { Text("用自己的话描述视频，或添加原文关键词。不需要开启 AI 对话。") }
            if (submitted != null && request != submitted) item { Text("条件已变更，重新搜索后更新结果。") }
            hits?.let { rows ->
                item { Text(if (rows.isEmpty()) "未找到相关视频，试试缩短描述或放宽筛选。" else "最相关的 ${rows.size} 条视频 · 最多 20 条") }
                items(rows, key = { it.getLong("fragmentId") }) { row -> result(row) }
            }
        }
    }
}
