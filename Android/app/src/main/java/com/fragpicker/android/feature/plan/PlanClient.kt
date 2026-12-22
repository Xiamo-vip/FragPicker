package com.fragpicker.android.feature.plan

import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.review.StudyCard
import com.fragpicker.android.feature.topic.topicLong
import com.fragpicker.android.feature.topic.topicText
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

internal const val PLANS="/api/v1/learning-plans"
private const val VERSION="EVIDENCE_TIMEBOX_V1"
private val KINDS=setOf("LEARN","RECALL","QUIZ","REVIEW")
private fun JSONObject.number(k:String,min:Long=1,max:Long=Long.MAX_VALUE)=topicLong(k,min).also{require(it<=max)}
private fun JSONObject.bool(k:String)=get(k) as Boolean
private fun JSONObject.text(k:String,max:Int,required:Boolean=true)=(get(k) as String).also{topicText(it,max,required)}
private fun JSONObject.nullId(k:String)=if(isNull(k))null else number(k)
private fun JSONObject.array(k:String,max:Int):List<JSONObject>{val a=getJSONArray(k);require(a.length()<=max);return (0 until a.length()).map{a.getJSONObject(it)}}
private fun ids(a:JSONArray,max:Int):List<Long>{require(a.length()<=max);return (0 until a.length()).map{JSONObject().put("id",a.get(it)).number("id")}.also{require(it.distinct().size==it.size)}}
private fun date(s:String)=LocalDate.parse(s).also{require(it.year in 1000..9999)}
internal data class PlanRequest(val topic:Long,val goal:String,val days:Int,val minutes:Int,val start:LocalDate,val videos:List<Long> = emptyList(),val concepts:List<Long> = emptyList()) {
    init{require(topic>0 && days in 1..28 && minutes in 1..240 && start.year in 1000..9999 && start.plusDays(days-1L).year<=9999);require(topicText(goal,500,true)==goal);require(videos.size<=50 && concepts.size<=32);for(v in listOf(videos,concepts))require(v.all{it>0} && v.distinct().size==v.size && v==v.sorted())}
    fun json()=JSONObject().put("topicId",topic).put("goal",goal).put("days",days).put("dailyMinutes",minutes).put("startDate",start.toString()).put("videoIds",JSONArray(videos)).put("requiredConceptIds",JSONArray(concepts))
    override fun toString()="PlanRequest[REDACTED]"
    companion object{fun read(j:JSONObject):PlanRequest{require(j.keys().asSequence().toSet()==setOf("topicId","goal","days","dailyMinutes","startDate","videoIds","requiredConceptIds"));return PlanRequest(j.number("topicId"),j.text("goal",500),j.number("days",1,28).toInt(),j.number("dailyMinutes",1,240).toInt(),date(j.getString("startDate")),ids(j.getJSONArray("videoIds"),50),ids(j.getJSONArray("requiredConceptIds"),32))}}
}
internal data class PlanEvidence(val kind:String,val start:Long,val end:Long,val text:String)
internal data class PlanQuiz(val id:Long,val revision:Long,val question:String)
internal data class PlanMaterial(val key:String,val video:Long,val segment:Long?,val start:Long,val end:Long,val title:String,val evidence:List<PlanEvidence>,val quiz:PlanQuiz?) {
    fun destination()=VideoDestination(video,start,end.takeIf{it>start})
    override fun toString()="PlanMaterial[key=$key]"
}
internal data class PlanSpec(val ordinal:Int,val day:Int,val kind:String,val key:String,val seconds:Int,val card:Long?)
internal data class PlanDay(val number:Int,val date:LocalDate,val budget:Int,val seconds:Int,val objectives:List<String>,val steps:List<PlanSpec>)
internal data class PlanDraft(val request:PlanRequest,val fingerprint:String,val topicName:String,val status:String,val relationReview:Boolean,val materials:List<PlanMaterial>,val days:List<PlanDay>,val issues:List<String>) {
    val specs get()=days.flatMap{it.steps}
    fun material(key:String)=materials.first{it.key==key}
    override fun toString()="PlanDraft[status=$status]"
    companion object{fun read(j:JSONObject):PlanDraft{
        require(j.toString().length<=800000 && j.getString("version")==VERSION && !j.bool("fsrsChanged"));j.number("topicRevision")
        val request=PlanRequest.read(j.getJSONObject("request"));val hash=j.getString("inputFingerprint");require(hash.matches(Regex("[a-f0-9]{64}")))
        require(j.getString("scope")=="SAVED_FIRST_INDEX_FALLBACK_MAX_3_TRANSCRIPT_3_OCR_500_CHARS_NOT_EXHAUSTIVE")
        require(j.getString("interpretation")=="ESTIMATED_TIME_NOT_WATCHED_TIME;GOAL_LABEL_NOT_SEMANTIC_COVERAGE;COMPLETION_NOT_MASTERY")
        val status=j.getString("status");require(status in setOf("READY","READY_WITH_GAPS","INSUFFICIENT"))
        val materials=j.array("materials",120).map{m->
            val key=m.getString("key");val video=m.number("fragmentId");val segment=m.nullId("segmentId");val start=m.number("startMs",0);val end=m.number("endMs",0);require(end>=start)
            require(if(segment!=null)key=="S:$segment" && end>start else key.matches(Regex("I:$video:[0-9]+")))
            m.text("sourceVersion",768);m.array("concepts",256).forEach{c->c.number("id");c.text("name",200)}
            val sources=m.array("evidence",6).map{s->val kind=s.getString("sourceKind");require(kind in setOf("TRANSCRIPT","OCR"));s.number("sourceOrdinal",0);val a=s.number("startMs",0);val b=s.number("endMs",0);require(b>=a && (kind!="OCR" || a==b));require(s.getString("sourceHash").matches(Regex("[a-f0-9]{64}")));s.bool("truncated");PlanEvidence(kind,a,b,s.text("text",500,false).also{require(it.isNotBlank())})};require(sources.isNotEmpty())
            val quiz=if(m.isNull("quiz"))null else m.getJSONObject("quiz").let{q->require(q.getString("kind") in setOf("QUESTION_ANSWER","MULTIPLE_CHOICE","TRUE_FALSE","CLOZE","IMAGE_QUESTION","CODE_UNDERSTANDING"));PlanQuiz(q.number("cardId"),q.number("revision"),q.text("question",500,false).also{require(it.isNotBlank())})}
            require(quiz==null || segment!=null);PlanMaterial(key,video,segment,start,end,m.text("title",200,false),sources,quiz)
        };require(materials.map{it.key}.distinct().size==materials.size)
        val days=j.array("days",28).mapIndexed{i,d->val number=d.number("number",1,28).toInt();require(number==i+1 && date(d.getString("date"))==request.start.plusDays(i.toLong()))
            val budget=d.number("budgetSeconds",60,14400).toInt();require(budget==request.minutes*60);val used=d.number("estimatedSeconds",0,budget.toLong()).toInt()
            val objectives=d.getJSONArray("objectives");require(objectives.length()<=512);val labels=(0 until objectives.length()).map{n->(objectives.get(n) as String).also{topicText(it,256,true)}}
            val steps=d.array("steps",600).map{s->val kind=s.getString("kind");require(kind in KINDS);val spec=PlanSpec(s.number("ordinal",0,599).toInt(),s.number("day",1,28).toInt(),kind,s.getString("materialKey"),s.number("estimatedSeconds",1,14400).toInt(),s.nullId("cardId"));val m=materials.first{it.key==spec.key};require(spec.day==number && if(kind=="QUIZ")spec.card!=null && spec.card==m.quiz?.id else spec.card==null);spec}
            require(steps.sumOf{it.seconds}==used);PlanDay(number,request.start.plusDays(i.toLong()),budget,used,labels,steps)
        };require(days.size==request.days);val steps=days.flatMap{it.steps};require(steps.size<=600 && steps.map{it.ordinal}==steps.indices.toList());require((status=="INSUFFICIENT")==steps.none{it.kind=="LEARN"})
        val relations=j.array("prerequisites",256);relations.forEach{r->r.number("prerequisite");r.number("target");r.number("fragmentId");require(r.getString("sourceKind") in setOf("OCR","TRANSCRIPT"));r.number("sourceOrdinal",0);require(r.number("endMs",0)>=r.number("startMs",0));r.text("quote",500,false).also{require(it.isNotBlank())};r.number("revision");require(r.getString("sourceHash").matches(Regex("[a-f0-9]{64}")))}
        val relationReview=j.bool("relationReviewRequired");require(relationReview==relations.isNotEmpty())
        val issues=j.array("issues",32000).map{it.text("code",80)+"："+it.text("detail",1000)}
        return PlanDraft(request,hash,j.text("topicName",80),status,relationReview,materials,days,issues)
    }}
}
internal data class PlanSummary(val id:Long,val topic:Long,val goal:String,val start:LocalDate,val days:Int,val budget:Int,val original:Int,val current:Int,val completed:Int,val revision:Long) {
    override fun toString()="PlanSummary[id=$id]"
    companion object{fun read(j:JSONObject):PlanSummary{
        val created=LocalDateTime.parse(j.getString("createdAt"));require(LocalDateTime.parse(j.getString("updatedAt"))>=created)
        require(j.getString("interpretation")=="SELF_REPORTED_STEPS_NOT_MASTERY_OR_WATCHED_TIME")
        val original=j.number("originalSteps",1,600).toInt();val current=j.number("currentSteps",0,original.toLong()).toInt()
        return PlanSummary(j.number("id"),j.number("topicId"),j.text("goal",500),date(j.getString("startDate")),j.number("days",1,28).toInt(),j.number("dailySeconds",60,14400).toInt(),original,current,j.number("completedSteps",0,current.toLong()).toInt(),j.number("revision"))
    }}
}
internal data class PlanStep(val id:Long,val spec:PlanSpec,val video:Long,val segment:Long?,val completed:Boolean)
internal data class PlanDetail(val summary:PlanSummary,val request:PlanRequest,val status:String,val draft:PlanDraft?,val steps:List<PlanStep>) {
    override fun toString()="PlanDetail[id=${summary.id}]"
    companion object{fun read(j:JSONObject):PlanDetail{
        val p=PlanSummary.read(j.getJSONObject("plan"));val r=PlanRequest.read(j.getJSONObject("request"));require(p.topic==r.topic && p.goal==r.goal && p.start==r.start && p.days==r.days && p.budget==r.minutes*60)
        val status=j.getString("evidenceStatus");require(status in setOf("CURRENT","STALE","UNSUPPORTED_VERSION"));val draft=if(j.isNull("draft"))null else PlanDraft.read(j.getJSONObject("draft"));require((status=="CURRENT")== (draft!=null));require(draft==null || draft.request==r)
        val steps=j.array("steps",600).map{s->val kind=s.getString("stepKind");require(kind in KINDS);val spec=PlanSpec(s.number("ordinal",0,599).toInt(),s.number("dayNo",1,r.days.toLong()).toInt(),kind,s.getString("materialKey"),s.number("estimatedSeconds",1,14400).toInt(),s.nullId("cardId"));val completed=s.bool("completed");if(completed)LocalDateTime.parse(s.getString("completedAt")) else require(s.isNull("completedAt"));PlanStep(s.number("id"),spec,s.number("fragmentId"),s.nullId("segmentId"),completed)}
        require(steps.size==p.current && steps.count{it.completed}==p.completed && steps.map{it.id}.distinct().size==steps.size && steps.zipWithNext().all{(a,b)->a.spec.ordinal<b.spec.ordinal})
        if(draft!=null){require(p.original==p.current && steps.map{it.spec}==draft.specs);for(s in steps){val m=draft.material(s.spec.key);require(s.video==m.video && s.segment==m.segment)}}
        return PlanDetail(p,r,status,draft,steps)
    }}
}
internal data class PlanPending(val key:String,val kind:String,val topic:Long,val plan:Long,val step:Long,val payload:String) {
    init{require(UUID.fromString(key).toString()==key && topic>0 && payload.length<=20000);val j=body();when(kind){
        "CREATE"->{require(plan==0L && step==0L && j.keys().asSequence().toSet()==setOf("requestKey","request","inputFingerprint","confirmed") && j.getString("requestKey")==key && j.bool("confirmed"));require(PlanRequest.read(j.getJSONObject("request")).topic==topic && j.getString("inputFingerprint").matches(Regex("[a-f0-9]{64}")))}
        "COMPLETE"->{require(plan>0 && step>0 && j.keys().asSequence().toSet()==setOf("eventId","revision","completed") && j.getString("eventId")==key);j.number("revision");j.bool("completed")}
        "DELETE"->{require(plan>0 && step==0L && j.keys().asSequence().toSet()==setOf("revision"));j.number("revision")}
        else->error("Invalid plan operation")}}
    fun body()=JSONObject(payload)
    fun json()=JSONObject().put("key",key).put("kind",kind).put("topic",topic).put("plan",plan).put("step",step).put("payload",payload).toString()
    override fun toString()="PlanPending[kind=$kind]"
    companion object{
        fun read(raw:String):PlanPending{require(raw.length<=40000);val j=JSONObject(raw);require(j.keys().asSequence().toSet()==setOf("key","kind","topic","plan","step","payload"));return PlanPending(j.getString("key"),j.getString("kind"),j.number("topic"),j.number("plan",0),j.number("step",0),j.getString("payload"))}
        fun create(d:PlanDraft):PlanPending{require(d.status!="INSUFFICIENT");val key=UUID.randomUUID().toString();return PlanPending(key,"CREATE",d.request.topic,0,0,JSONObject().put("requestKey",key).put("request",d.request.json()).put("inputFingerprint",d.fingerprint).put("confirmed",true).toString())}
        fun complete(d:PlanDetail,s:PlanStep):PlanPending{require(d.status=="CURRENT" && s in d.steps);val key=UUID.randomUUID().toString();return PlanPending(key,"COMPLETE",d.summary.topic,d.summary.id,s.id,JSONObject().put("eventId",key).put("revision",d.summary.revision).put("completed",!s.completed).toString())}
        fun delete(p:PlanSummary)=PlanPending(UUID.randomUUID().toString(),"DELETE",p.topic,p.id,0,JSONObject().put("revision",p.revision).toString())
    }
}
internal class PlanClient(private val call:suspend(String,String,JSONObject?)->JSONObject) {
    suspend fun videos(topic:Long,before:Long?=null)=com.fragpicker.android.feature.topic.TopicClient(call).videos(topic,before)
    suspend fun preview(request:PlanRequest)=PlanDraft.read(call("POST","$PLANS/preview",request.json())).also{require(it.request==request)}
    suspend fun list(topic:Long,before:Long?=null):Pair<List<PlanSummary>,Long?>{
        require(topic>0 && (before==null || before>0));val j=call("GET","$PLANS?topicId=$topic&limit=20"+(before?.let{"&before=$it"}?:""),null)
        val rows=j.array("items",20).map(PlanSummary::read);require(rows.all{it.topic==topic && (before==null || it.id<before)} && rows.zipWithNext().all{(a,b)->a.id>b.id})
        val next=j.nullId("nextBefore");require(next==null || rows.isNotEmpty() && next==rows.last().id);return rows to next
    }
    suspend fun get(id:Long)=run{require(id>0);PlanDetail.read(call("GET","$PLANS/$id",null)).also{require(it.summary.id==id)}}
    suspend fun quiz(m:PlanMaterial):StudyCard{val q=requireNotNull(m.quiz);val j=call("GET","/api/v1/reviews/cards/${q.id}",null);require(j.getString("evidenceStatus")=="CURRENT");return StudyCard.read(j.getJSONObject("card")).also{require(it.id==q.id && it.revision==q.revision && it.videoId==m.video && it.segmentId==m.segment && it.question==q.question)}}
    suspend fun send(p:PlanPending):PlanDetail?{
        val b=p.body();if(p.kind=="DELETE"){require(call("DELETE","$PLANS/${p.plan}?expectedRevision=${b.number("revision")}",null).length()==0);return null}
        val j=call(if(p.kind=="CREATE")"POST" else "PUT",if(p.kind=="CREATE")PLANS else "$PLANS/${p.plan}/steps/${p.step}/completion",b)
        val reused=j.bool("reused");val d=PlanDetail.read(j.getJSONObject("detail"));require(d.summary.topic==p.topic)
        if(p.kind=="CREATE"){require(d.request==PlanRequest.read(b.getJSONObject("request")));if(d.draft!=null)require(d.draft.fingerprint==b.getString("inputFingerprint"))}
        else{val applied=j.bool("applied");require(d.summary.id==p.plan && d.summary.revision>=b.number("revision"));val s=d.steps.first{it.id==p.step};if(!reused)require(s.completed==b.bool("completed") && d.summary.revision==Math.addExact(b.number("revision"),if(applied)1L else 0L))}
        return d
    }
}
