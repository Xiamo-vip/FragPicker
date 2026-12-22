package com.fragpicker.android.feature.claims

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.feature.detail.VideoPlayer
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.URI

/** URL/queue consent are intentionally ephemeral: rotation/account change never restarts playback. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClaimPairPlayback(row: ClaimRelation, request: suspend (String,String,JSONObject?) -> JSONObject, close: () -> Unit) {
    var index by remember(row.id) { mutableIntStateOf(0) }
    var finished by remember(row.id) { mutableStateOf(false) }
    var armed by remember(row.id) { mutableStateOf(true) }
    var epoch by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    BackHandler(onBack = close)
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if(event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) armed = false }
        lifecycle.addObserver(observer); onDispose { lifecycle.removeObserver(observer) }
    }
    Scaffold(topBar = { TopAppBar(title = { Text("连续回看 · ${if(finished) "完成" else "${index+1}/2"}") },navigationIcon = {
        TextButton(onClick = close,modifier = Modifier.testTag("claims_playback_close")) { Text("返回对比") }
    }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).testTag("claims_playback_list"),contentPadding=PaddingValues(start=20.dp,end=20.dp,top=12.dp,bottom=LocalNavigationInset.current+24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            item { Text("按比较时的原文位置回看；不会循环或后台自动播放。OCR 时间点附带最多五秒播放语境，不表示原画面持续时长。") }
            if(finished) item { Text("已完成两侧回看",modifier=Modifier.testTag("claims_sequence_done"))
                TextButton(onClick = { index=0; finished=false; armed=true; epoch++ }) { Text("重新回看") } }
            else if(!armed) item { Text("已暂停；继续前会重新核对来源与播放地址。")
                TextButton(onClick = { armed=true; epoch++ },modifier=Modifier.testTag("claims_sequence_resume")) { Text("继续当前片段") } }
            else item { key(index,epoch) {
                val side = if(index==0) row.a else row.b
                var url by remember { mutableStateOf<String?>(null) }
                var error by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(row.id,index,epoch) {
                    if(!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { armed=false; return@LaunchedEffect }
                    try {
                        val current = ClaimRelation.read(request("GET","$CLAIM_PATH/relations/${row.id}",null))
                        require(current == row && current.playable)
                        val address = request("GET","/api/v1/fragments/${side.videoId}/media?kind=VIDEO",null).getString("url")
                        val uri = URI(address); require(address.length<=8192 && uri.scheme in setOf("https","http") && uri.host!=null && uri.userInfo==null && uri.fragment==null)
                        currentCoroutineContext().ensureActive(); url=address
                    } catch(e: CancellationException) { throw e } catch(e: Exception) { error=failureMessage(e) }
                }
                error?.let { Text("播放前核对未通过：$it。请返回刷新对比，不会自动跳过此片段。",modifier=Modifier.testTag("claims_sequence_error")) }
                if(url==null && error==null) LinearProgressIndicator(Modifier.fillMaxWidth())
                url?.let { address ->
                    val end = if(side.end>side.start) side.end else (side.start+5000).coerceAtMost(Int.MAX_VALUE.toLong())
                    VideoPlayer(address,side.start,1,{},clipStartMs=side.start,clipEndMs=end,playOnSeek=true,onClipFinished={
                        if(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { if(index==0) index=1 else finished=true }
                    })
                }
                ClaimSideCard(side,index)
            } }
        }
    }
}
