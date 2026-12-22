package com.fragpicker.android.feature.review

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.network.failureMessage
import com.fragpicker.android.core.ui.LocalNavigationInset
import com.fragpicker.android.core.ui.VideoDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.*

internal data class RecapTarget(val video:Long,val segment:Long?,val start:Long?,val end:Long?){
    fun destination()=VideoDestination(video,start,end)
    companion object{fun read(j:JSONObject):RecapTarget{
        val segment=if(j.isNull("segmentId"))null else j.reviewLong("segmentId")
        val start=if(j.isNull("startMs"))null else j.reviewLong("startMs",0);val end=if(j.isNull("endMs"))null else j.reviewLong("endMs",0)
        require((start==null)==(end==null) && (segment==null)==(start==null));require(start==null || end!!>start)
        return RecapTarget(j.reviewLong("fragmentId"),segment,start,end)
    }}
}
internal data class RecapPoint(val text:String,val sources:List<RecapTarget>)
internal data class RecapSaved(val target:RecapTarget,val text:String,val collected:LocalDate){
    companion object{fun read(j:JSONObject)=RecapSaved(RecapTarget.read(j),j.reviewText("text",200),LocalDate.parse(j.getString("collectedOn")))}
}
internal data class RecapForgotten(val card:StudyCard,val again:Long,val attempts:Long)
internal data class DailyRecap(val date:LocalDate,val asOf:Instant,val digestStatus:String,val outdated:Boolean,val selection:String,
    val points:List<RecapPoint>,val dueTotal:Long,val due:List<StudyCard>,val events:Long,val reviewedCards:Long,
    val history:RecapSaved?,val anniversaries:List<RecapSaved>,val forgotten:List<RecapForgotten>){
    override fun toString()="DailyRecap[date=$date]"
    companion object{fun read(j:JSONObject):DailyRecap{
        require(j.getString("version")=="DAILY_RECAP_V1" && j.getString("businessZone")=="Asia/Shanghai" && j.reviewLong("suggestedSeconds")==180L)
        require(j.getString("interpretation")=="GUIDANCE_NOT_TRACKED_TIME_OR_MASTERY" && !j.reviewBoolean("learningGoalsAvailable"))
        require(j.getString("historicalSelection")=="DAILY_SEEDED_PICK_FROM_LATEST_200_OLDER_SAVED_SEGMENTS")
        val date=LocalDate.parse(j.getString("date"));val asOf=Instant.parse(j.getString("asOf"));require(asOf.atZone(ZoneId.of("Asia/Shanghai")).toLocalDate()==date)
        require(LocalDate.parse(j.getString("forgettingWindowStart"))==date.minusDays(29))
        val selection=j.getString("highlightSelection");require(selection in setOf("EXISTING_DIGEST_ORDER","TODAY_SAVED_SEGMENTS_NOT_IMPORTANCE_RANKED"))
        val pa=j.getJSONArray("highlights");require(pa.length()<=3);val points=(0 until pa.length()).map{val p=pa.getJSONObject(it);val refs=p.getJSONArray("sources");require(refs.length() in 1..3);RecapPoint(p.reviewText("text",200),(0 until refs.length()).map{n->RecapTarget.read(refs.getJSONObject(n))})}
        val da=j.getJSONArray("due");require(da.length()<=3);val due=(0 until da.length()).map{val d=da.getJSONObject(it);require(!Instant.parse(d.getString("dueAt")).isAfter(asOf));StudyCard.read(d.getJSONObject("card"))};require(due.map{it.id}.distinct().size==due.size)
        val total=j.reviewLong("dueTotal",0);require(total>=due.size)
        val events=j.reviewLong("todayReviewEvents",0);val reviewed=j.reviewLong("todayReviewedCards",0);require(reviewed<=events)
        val aa=j.getJSONArray("anniversaries");require(aa.length()<=3);val anniversaries=(0 until aa.length()).map{RecapSaved.read(aa.getJSONObject(it)).also{s->require(s.collected<date && s.collected.month==date.month && s.collected.dayOfMonth==date.dayOfMonth)}}
        val fa=j.getJSONArray("frequentForgetting");require(fa.length()<=3);val forgotten=(0 until fa.length()).map{val f=fa.getJSONObject(it);val count=f.reviewLong("againCount",2);val attempts=f.reviewLong("attempts",2);require(count<=attempts);require(!Instant.parse(f.getString("lastAgainAt")).isAfter(asOf));RecapForgotten(StudyCard.read(f.getJSONObject("card")),count,attempts)}
        return DailyRecap(date,asOf,j.reviewText("digestStatus",32),j.reviewBoolean("digestOutdated"),selection,points,total,due,events,reviewed,
            if(j.isNull("historical"))null else RecapSaved.read(j.getJSONObject("historical")),anniversaries,forgotten)
    }}
}
@Composable
internal fun DailyRecapRoute(api:JsonApi,close:()->Unit,play:(VideoDestination)->Unit){
    key(api.userId,api.baseUrl){
        var reviewing by rememberSaveable{mutableStateOf(false)}
        if(reviewing)ReviewRoute(api,{reviewing=false},play)
        else DailyRecapScreen({DailyRecap.read(api.request("GET","/api/v1/reviews/recap"))},close,play,{reviewing=true})
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DailyRecapScreen(load:suspend()->DailyRecap,close:()->Unit,play:(VideoDestination)->Unit,review:()->Unit){
    val scope=rememberCoroutineScope();val lifecycle=LocalLifecycleOwner.current.lifecycle
    var data by remember{mutableStateOf<DailyRecap?>(null)};var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    suspend fun refresh(){
        if(busy){return};busy=true;error=null;data=null
        try{data=load()}catch(e:CancellationException){throw e}catch(e:Exception){error=failureMessage(e)}finally{busy=false}
    }
    LaunchedEffect(lifecycle){lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){while(isActive){
        refresh()
        val now=Instant.now();val date=now.atZone(ZoneId.of("Asia/Shanghai")).toLocalDate()
        delay(minOf(60_000,Duration.between(now,date.plusDays(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant()).toMillis().coerceAtLeast(1000)))
    }}}
    BackHandler{close()}
    Scaffold(topBar={TopAppBar(title={Text("每日三分钟回顾")},navigationIcon={TextButton(onClick=close){Text("返回")}})}){padding->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("建议用三分钟回忆、复习和回看；本页不计学习时长，不把模型估计当作真实掌握。")
            OutlinedButton(onClick={scope.launch{refresh()}},enabled=!busy,modifier=Modifier.testTag("recap_refresh")){Text("刷新回顾")}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=MaterialTheme.colorScheme.error,modifier=Modifier.testTag("recap_error"))}
            data?.let{d->
                Text("${d.date} · 北京时间",Modifier.testTag("recap_date"))
                Text("今日知识回忆",style=MaterialTheme.typography.titleLarge)
                Text(if(d.selection=="EXISTING_DIGEST_ORDER")"取已有日总结的前三点，不触发新的模型调用。" else "今天新标记的最多三个片段，并非重要性排名。")
                if(d.outdated)Text("日总结有待补齐内容，以下使用最近有效版本。")
                if(d.digestStatus=="UNAVAILABLE")Text("日总结暂不可用，仍可回顾已保存笔记与复习任务。")
                if(d.points.isEmpty())Text("今天还没有可展示的小结或片段笔记。",Modifier.testTag("recap_points_empty"))
                d.points.forEachIndexed{i,p->OutlinedCard(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp)){
                        Text(p.text,Modifier.testTag("recap_point_$i"))
                        p.sources.forEachIndexed{n,t->TextButton(onClick={play(t.destination())},modifier=Modifier.testTag("recap_point_${i}_source_$n")){Text(if(t.segment==null)"查看原视频" else "回看原片段")}}
                    }
                }}
                Text("今日复习",style=MaterialTheme.typography.titleLarge)
                Text("待复习 ${d.dueTotal} 张 · 今日评分 ${d.events} 次 / ${d.reviewedCards} 张卡片",Modifier.testTag("recap_counts"))
                Text("评分按北京时间的复习时间归属，重复事件不重复计数；评分次数不是观看时长或掌握率。")
                d.due.forEach{c->Text(c.question,Modifier.testTag("recap_due_${c.id}"))}
                Button(onClick=review,modifier=Modifier.testTag("recap_start_review")){Text(if(d.dueTotal>0)"开始今日复习" else "查看复习与卡片")}
                Text("历史回忆",style=MaterialTheme.typography.titleLarge)
                Text("从最近两百个更早保存的片段中，每日固定抽取一条；不是全库均匀随机。")
                if(d.history==null)Text("暂无更早保存的知识片段。") else RecapSavedCard(d.history,"recap_history",play)
                Text("往年今日收藏",style=MaterialTheme.typography.titleLarge)
                if(d.anniversaries.isEmpty())Text("往年这一天没有可展示的收藏片段。")
                d.anniversaries.forEachIndexed{i,s->RecapSavedCard(s,"recap_anniversary_$i",play)}
                Text("经常选择“忘记了”的知识",style=MaterialTheme.typography.titleLarge)
                Text("近三十个北京时间日内、当前题目版本至少两次 AGAIN；这是自评记录，不是客观遗忘率。")
                if(d.forgotten.isEmpty())Text("暂无达到条件的卡片，不推断已经全部掌握。")
                d.forgotten.forEach{f->OutlinedCard(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp)){
                    Text(f.card.question);Text("${f.again} 次忘记 / ${f.attempts} 次评分",Modifier.testTag("recap_forgotten_${f.card.id}"))
                    TextButton(onClick={play(VideoDestination(f.card.videoId,f.card.startMs,f.card.endMs))}){Text("回看依据")}
                }}}
                Text("专题学习目标尚未接入，本页不展示虚构的目标完成量。",Modifier.testTag("recap_goals_unavailable"))
            }
            Spacer(Modifier.height(LocalNavigationInset.current+24.dp))
        }
    }
}
@Composable
private fun RecapSavedCard(saved:RecapSaved,tag:String,play:(VideoDestination)->Unit){
    OutlinedCard(Modifier.fillMaxWidth()) {Column(Modifier.padding(12.dp)){
        Text(saved.text,Modifier.testTag(tag));Text("收藏日期 ${saved.collected}")
        TextButton(onClick={play(saved.target.destination())},modifier=Modifier.testTag("${tag}_play")){Text("回看这一片段")}
    }}
}
