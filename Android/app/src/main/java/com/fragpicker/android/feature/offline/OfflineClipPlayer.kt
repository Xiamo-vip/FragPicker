package com.fragpicker.android.feature.offline

import android.widget.VideoView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

/** Private verified local file only. No network fallback and no autoplay/background audio. */
@Composable internal fun OfflineClipPlayer(library:OfflineLibrary,row:OfflineContentRow,initialSourceMs:Long?=null){
    key(library,row.id,initialSourceMs){OfflineClipPlayerContent(library,row,initialSourceMs)}
}
@Composable private fun OfflineClipPlayerContent(library:OfflineLibrary,row:OfflineContentRow,initialSourceMs:Long?){
    var local by remember(row.id){mutableStateOf<OfflineLocalClip?>(null)}
    var view by remember(row.id){mutableStateOf<VideoView?>(null)}
    var media by remember(row.id){mutableStateOf<android.media.MediaPlayer?>(null)}
    var ready by remember(row.id){mutableStateOf(false)};var playing by remember(row.id){mutableStateOf(false)}
    var position by remember(row.id){mutableLongStateOf(0)};var loop by remember(row.id){mutableStateOf(false)};var error by remember(row.id){mutableStateOf<String?>(null)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(library,row.id){
        try{local=withContext(Dispatchers.IO){library.clipFile(row)}
            while(isActive){delay(750);if(!withContext(Dispatchers.IO){library.clipAllowed(row)})throw OfflineFailure("OFFLINE_SOURCE_REVOKED")}
        }catch(e:CancellationException){throw e}catch(e:Exception){view?.stopPlayback();playing=false;ready=false;local=null;error=offlineMessage(e)}
    }
    DisposableEffect(lifecycle,row.id){val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_PAUSE || event==Lifecycle.Event.ON_STOP){view?.pause();playing=false}};lifecycle.addObserver(observer);onDispose{lifecycle.removeObserver(observer);view?.stopPlayback();view=null;media=null}}
    LaunchedEffect(view,row.id){while(isActive){position=(view?.currentPosition?.toLong()?:0).coerceAtLeast(0);playing=view?.isPlaying==true;delay(100)}}
    Column(Modifier.fillMaxWidth().testTag("offline_clip_player"),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("已下载视频片段 · 不使用网络",modifier=Modifier.testTag("offline_clip_local_notice"))
        error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("offline_clip_error"))}
        local?.let{file->
            AndroidView(factory={context->VideoView(context).also{video->view=video
                video.setOnPreparedListener{player->media=player;val offset=file.clip.localPosition(initialSourceMs?:file.clip.start);position=offset;player.seekTo(offset,android.media.MediaPlayer.SEEK_CLOSEST);ready=true}
                video.setOnErrorListener{_,_,_->error="本机片段未能解码，请重新下载。";ready=false;playing=false;true}
                video.setOnCompletionListener{if(loop && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){video.seekTo(0);video.start()}else{playing=false;position=file.clip.duration}}
                video.setVideoURI(file.uri)
            }},modifier=Modifier.fillMaxWidth().height(220.dp).testTag("offline_clip_surface"))
            Text("原视频 ${file.clip.sourcePosition(position)} 毫秒 · 本段 $position / ${file.clip.duration} 毫秒",modifier=Modifier.testTag("offline_clip_position"))
            Slider(value=position.coerceIn(0,file.clip.duration).toFloat(),onValueChange={position=it.toLong();media?.seekTo(position,android.media.MediaPlayer.SEEK_CLOSEST)},valueRange=0f..file.clip.duration.toFloat(),enabled=ready,modifier=Modifier.testTag("offline_clip_seek"))
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Button(onClick={if(view?.isPlaying==true){view?.pause();playing=false}else{if(position>=file.clip.duration)view?.seekTo(0);view?.start();playing=true}},enabled=ready,modifier=Modifier.testTag("offline_clip_play")){Text(if(playing)"暂停片段" else "播放片段")}
                Row{Checkbox(loop,{loop=it},modifier=Modifier.testTag("offline_clip_loop"));Text("循环本段")}
            }
        }
        if(local==null && error==null)Text("正在校验本机片段…")
    }
}
