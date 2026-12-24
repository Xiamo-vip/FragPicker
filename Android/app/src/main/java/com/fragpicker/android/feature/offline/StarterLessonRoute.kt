package com.fragpicker.android.feature.offline

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal fun lessonTime(ms: Long) = "%02d:%02d".format(java.util.Locale.ROOT, ms / 60000, ms / 1000 % 60)

private data class Challenge(val name: String, val question: String, val options: List<String>,
                             val correct: Int, val why: String)

private val challenges = listOf(
    Challenge("一次意外的加法", "Python 的 0.1 + 0.2 == 0.3 会返回什么？",
        listOf("True", "False", "抛出异常"), 1, "相加后的浮点数略大于 0.3，直接判断相等会得到 False。"),
    Challenge("舍入从哪里来", "为什么 0.1 的浮点表示会有误差？",
        listOf("二进制小数无限循环，存储位数有限", "加法总会向上取整", "只和屏幕显示位数有关"), 0,
        "有限位的二进制浮点数无法精确表示十分之一。用 17 位小数显示就能观察到差异。"),
    Challenge("在误差范围内比较", "传感器读数有微小误差。比较两个浮点数，哪种方法可以指定容差？",
        listOf("直接使用 ==", "math.isclose(a, b)", "把两数都转成字符串"), 1,
        "isclose 可设置相对和绝对容差。接近零时，尤其要根据测量精度设置 abs_tol。"),
    Challenge("精确计算金额", "从文本读取 0.1 元，哪种写法能保留原始十进制值？",
        listOf("Decimal(0.1)", "float('0.1')", "Decimal('0.1')"), 2,
        "字符串直接构造十进制数。先转换成 float 再传给 Decimal，会把近似误差带进来。")
)

private data class Anchor(val index: Int, val text: String, val link: OfflineClipLink)
private data class Lesson(val library: OfflineLibrary, val anchors: List<Anchor>)

private fun loadLesson(context: Context): Lesson {
    val library = StarterLesson.open(context)
    val anchors = library.rows(1L, "TRANSCRIPT").sortedBy { it.startMs }.mapIndexed { index, row ->
        val link = library.clipsFor(row).single()
        check(link.coverage == "FULL" && link.seekSourceMs == index * 8000L &&
            link.coveredEndMs == (index + 1) * 8000L)
        Anchor(index, JSONObject(row.payload).getString("content"), link)
    }
    check(anchors.size == challenges.size)
    return Lesson(library, anchors)
}

@Composable
internal fun StarterLessonRoute(onExit: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var loadAttempt by remember { mutableIntStateOf(0) }
    var lesson by remember { mutableStateOf<Lesson?>(null) }
    var failed by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableIntStateOf(-1) }
    var query by rememberSaveable { mutableStateOf("") }
    var quiz by rememberSaveable { mutableStateOf(false) }
    // Guest exercises stay local. They are not server review events or mastery predictions.
    val prefs = remember { context.getSharedPreferences("starter_float_v1", Context.MODE_PRIVATE) }
    var marks by remember { mutableStateOf(prefs.getString("marks", "----")?.takeIf { it.length == 4 } ?: "----") }
    val back = { if (selected >= 0) { selected = -1; quiz = false } else onExit() }
    BackHandler(onBack = back)
    LaunchedEffect(loadAttempt) {
        failed = false
        try { lesson = withContext(Dispatchers.IO) { loadLesson(context) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back, modifier = Modifier.testTag("lesson_back")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, if (selected < 0) "返回登录" else "返回课程")
            }
            Text(if (selected < 0) "离线微课" else if (quiz) "随堂自测" else "原片回看",
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("最近答对 ${marks.count { it == '+' }} / 4", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 12.dp).testTag("lesson_score"))
        }
        val data = lesson
        when {
            failed -> Column(Modifier.padding(24.dp)) {
                Text("微课加载失败，请检查本机剩余空间后重试。")
                Button(onClick = { loadAttempt++ }) { Text("重新加载") }
            }
            data == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            selected !in data.anchors.indices -> LessonIndex(data, query, marks, { query = it }) { index ->
                selected = index
                quiz = false
            }
            else -> key(selected, quiz) {
                val anchor = data.anchors[selected]
                val challenge = challenges[selected]
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("0${selected + 1}   /   ${lessonTime(anchor.link.seekSourceMs)} – ${lessonTime(anchor.link.coveredEndMs)}",
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    Text(challenge.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    if (quiz) {
                        Quiz(challenge, onGrade = { correct ->
                            marks = marks.replaceRange(selected, selected + 1, if (correct) "+" else "x")
                            prefs.edit().putString("marks", marks).apply()
                        }, onReplay = { quiz = false }, onNext = {
                            val next = (1..4).map { (selected + it) % 4 }.firstOrNull { marks[it] != '+' }
                            quiz = false
                            selected = next ?: -1
                            if (next == null) query = ""
                        }, complete = marks.all { it == '+' })
                    } else {
                        OfflineClipPlayer(data.library, anchor.link.row, anchor.link.seekSourceMs, anchor.link.coveredEndMs)
                        Button({ quiz = true }, Modifier.fillMaxWidth().testTag("lesson_quiz")) { Text("试试我记住了吗？") }
                        Text("原片代码", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                            Text(anchor.text.substringBefore('\n'), Modifier.fillMaxWidth().padding(14.dp), fontFamily = FontFamily.Monospace)
                        }
                        Text(anchor.text.substringAfter('\n'))
                    }
                }
            }
        }
    }
}

@Composable
private fun LessonIndex(lesson: Lesson, query: String, marks: String, onQuery: (String) -> Unit, choose: (Int) -> Unit) {
    val focus = LocalFocusManager.current
    var matches by remember(query) { mutableStateOf<List<Anchor>?>(null) }
    var error by remember(query) { mutableStateOf<String?>(null) }
    LaunchedEffect(query) {
        try {
            matches = if (query.isBlank()) lesson.anchors else withContext(Dispatchers.IO) {
                val times = lesson.library.search(query.trim(), 1L).filter { it.kind == "TRANSCRIPT" }.map { it.startMs }
                lesson.anchors.filter { it.link.seekSourceMs in times }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            error = if ((e as? OfflineFailure)?.code in listOf("OFFLINE_QUERY_INVALID", "OFFLINE_QUERY_TOO_LONG"))
                "请输入 1 到 8 个简短关键词。" else "本地检索未完成，请返回重新打开微课。"
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LessonHeader(marks)
        OutlinedTextField(query, { if (it.length <= 100) onQuery(it) }, Modifier.fillMaxWidth().testTag("lesson_search"),
            label = { Text("搜索这节课的原文") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ onQuery("") }) { Icon(Icons.Rounded.Close, "清空") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }), singleLine = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("二进制", "isclose", "金额").forEach { word ->
                FilterChip(query == word, { focus.clearFocus(); onQuery(if (query == word) "" else word) },
                    label = { Text(word) }, modifier = Modifier.weight(1f).testTag("lesson_chip_$word"))
            }
        }
        val hits = matches
        when {
            error != null -> Text(error!!, color = MaterialTheme.colorScheme.error)
            hits == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            hits.isEmpty() -> Text("没有找到对应片段，试试「金额」或「二进制」。", modifier = Modifier.testTag("lesson_empty"))
            else -> {
                Text(if (query.isBlank()) "选择片段开始学习" else "命中 ${hits.size} 个片段 · 点击定位原片",
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                hits.forEach { anchor ->
                    val i = anchor.index
                    Surface(onClick = { focus.clearFocus(); choose(i) }, modifier = Modifier.fillMaxWidth().testTag("lesson_hit_$i"),
                        color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large, tonalElevation = 2.dp) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(lessonTime(anchor.link.seekSourceMs), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(12.dp))
                                Text(challenges[i].name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                when (marks[i]) {
                                    '+' -> Icon(Icons.Rounded.CheckCircle, "已答对", tint = MaterialTheme.colorScheme.primary)
                                    'x' -> Text("再试试", color = MaterialTheme.colorScheme.error)
                                    else -> Icon(Icons.Rounded.PlayCircle, "查看原片", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                            Text(if (query.isBlank()) anchor.text.substringAfter('\n') else anchor.text,
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        Text("内置原创静音课程 · 手工标注。检索与回放均在本机完成，自测只保留每题最近一次结果，不计入账号。", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun LessonHeader(marks: String) {
    Surface(shape = RoundedCornerShape(24.dp), contentColor = Color.White) {
        Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xFF1A183A), Color(0xFF503795)))).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("PYTHON    /    32 秒    ·    4 个片段", style = MaterialTheme.typography.labelLarge, color = Color(0xFFE2D8FF))
            Text("为什么 0.1 + 0.2 不等于 0.3？", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Canvas(Modifier.fillMaxWidth().height(28.dp)) {
                val stars = listOf(.65f, .25f, .7f, .35f).mapIndexed { i, y ->
                    Offset(size.width * (.06f + .29f * i), size.height * y)
                }
                stars.zipWithNext().forEach { (a,b) -> drawLine(Color(0xFFAA93FF), a, b, 1.dp.toPx()) }
                stars.forEachIndexed { i, point ->
                    val color = when (marks[i]) {
                        '+' -> Color(0xFF80F5D4)
                        'x' -> Color(0xFFFFBE86)
                        else -> Color(0xFFE5DFFF)
                    }
                    drawCircle(color.copy(alpha = .18f), 8.dp.toPx(), point)
                    drawCircle(color, 4.dp.toPx(), point)
                }
            }
        }
    }
}

@Composable
private fun Quiz(challenge: Challenge, onGrade: (Boolean) -> Unit, onReplay: () -> Unit, onNext: () -> Unit, complete: Boolean) {
    var answer by rememberSaveable { mutableIntStateOf(-1) }
    Text(challenge.question, style = MaterialTheme.typography.titleMedium)
    challenge.options.forEachIndexed { i, option ->
        val label = when {
            answer < 0 -> ""
            i == challenge.correct -> "正确 · "
            i == answer -> "所选 · "
            else -> ""
        }
        OutlinedButton(onClick = {
            if (answer == -1) { answer = i; onGrade(i == challenge.correct) }
        }, modifier = Modifier.fillMaxWidth().testTag("lesson_choice_$i"),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = if (answer >= 0 && i == challenge.correct)
                MaterialTheme.colorScheme.primaryContainer else Color.Transparent)) { Text(label + option) }
    }
    if (answer >= 0) {
        val correct = answer == challenge.correct
        Text(if (correct) "答对了！" else "再核对一下原片", Modifier.testTag(if (correct) "lesson_correct" else "lesson_retry"),
            fontWeight = FontWeight.Bold, color = if (correct) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        Text(challenge.why)
        if (complete) Text("四题全部答对！", fontWeight = FontWeight.Bold)
        Button(onNext, Modifier.fillMaxWidth()) { Text(if (complete) "回到课程" else "继续复习") }
    }
    TextButton(onReplay, Modifier.fillMaxWidth().testTag("lesson_replay")) { Text("回看这一段") }
}
