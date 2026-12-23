package com.fragpicker.android.feature.report

import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.topic.topicLong
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.*
import java.time.temporal.TemporalAdjusters
import java.util.UUID

internal const val REPORTS="/api/v1/reports"
internal const val REPORT_VERSION="PERIODIC_REPORT_FACTS_V1"
internal val REPORT_ZONE:ZoneId=ZoneId.of("Asia/Shanghai")
internal val REPORT_KINDS=setOf("WEEK","MONTH","YEAR")
private fun JSONObject.n(k:String,min:Long=0)=topicLong(k,min)
private fun JSONObject.b(k:String)=get(k) as Boolean
private fun JSONObject.s(k:String)=get(k) as String
private fun JSONObject.time(k:String)=if(isNull(k))null else Instant.parse(s(k))
private fun JSONObject.rows(k:String,max:Int):List<JSONObject>{val a=getJSONArray(k);require(a.length()<=max);return (0 until a.length()).map{a.getJSONObject(it)}}
internal fun reportWindow(kind:String,date:LocalDate):Pair<LocalDate,LocalDate>{require(kind in REPORT_KINDS);val a=when(kind){"WEEK"->date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));"MONTH"->date.withDayOfMonth(1);else->date.withDayOfYear(1)};return a to when(kind){"WEEK"->a.plusWeeks(1);"MONTH"->a.plusMonths(1);else->a.plusYears(1)}}
internal fun reportDate(raw:String)=LocalDate.parse(raw).also{require(it.year in 1970..9998 && it.toString()==raw)}
internal fun reportLabel(kind:String)=when(kind){"WEEK"->"周报";"MONTH"->"月报";else->"年报"}
internal data class ReportMeta(val id:Long,val kind:String,val start:LocalDate,val end:LocalDate,val origin:String,val version:String,val state:String,val revision:Long,val attempts:Long,val due:Instant,val observed:Instant?,val built:Instant?,val error:String?){
    val active get()=state in setOf("PENDING","RUNNING")
    override fun toString()="ReportMeta[id=$id,state=$state]"
    companion object{fun read(j:JSONObject):ReportMeta{
        val kind=j.s("period");require(kind in REPORT_KINDS);val a=LocalDate.parse(j.s("startDate"));val z=LocalDate.parse(j.s("endExclusive"));require(a.year>=1969 && z>a && z<=a.plusDays(366))
        val state=j.s("state");require(state in setOf("PENDING","RUNNING","SUCCEEDED","FAILED","CANCELLED"));val origin=j.s("creationOrigin");require(origin in setOf("USER","SCHEDULE"));val version=j.s("version");require(version.length in 1..40)
        val attempts=j.n("attempts");require(attempts<=3);val created=j.time("createdAt")!!;require(j.time("updatedAt")!!>=created)
        val observed=j.time("observedAt");val built=j.time("builtAt");require(built==null || observed!=null && built>=observed)
        val error=if(j.isNull("errorCode"))null else j.s("errorCode").also{require(it.matches(Regex("[A-Z0-9_]{1,64}")))}
        return ReportMeta(j.n("id",1),kind,a,z,origin,version,state,j.n("revision",1),attempts,j.time("dueAt")!!,observed,built,error)
    }}
}
internal data class ReportLookup(val kind:String,val start:LocalDate,val end:LocalDate,val revision:Long,val report:ReportMeta?){companion object{fun read(j:JSONObject,kind:String,date:LocalDate):ReportLookup{
    val w=reportWindow(kind,date);require(j.s("period")==kind && LocalDate.parse(j.s("startDate"))==w.first && LocalDate.parse(j.s("endExclusive"))==w.second)
    val row=if(j.isNull("report"))null else ReportMeta.read(j.getJSONObject("report"));val revision=j.n("expectedRevision");require(if(row==null)revision==0L else row.kind==kind && row.start==w.first && row.end==w.second && revision==row.revision)
    return ReportLookup(kind,w.first,w.second,revision,row)
}}}
internal data class ReportRatio(val numerator:Long,val denominator:Long,val percent:BigDecimal?){fun display()=percent?.stripTrailingZeros()?.toPlainString()?.plus("%")?:"暂无分母";companion object{fun read(j:JSONObject,meaning:String):ReportRatio{
    require(j.s("interpretation")==meaning);val n=j.n("numerator");val d=j.n("denominator");require(n<=d);val raw=j.get("percent");val percent=if(raw===JSONObject.NULL)null else {require(raw is Number);BigDecimal(raw.toString())}
    val expected=if(d==0L)null else BigDecimal.valueOf(n).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(d),4,RoundingMode.HALF_UP)
    require(if(expected==null)percent==null else percent!=null && percent.compareTo(expected)==0);return ReportRatio(n,d,percent)
}}}
internal data class ReportDay(val date:LocalDate,val collections:Long,val segments:Long,val reviews:Long,val completions:Long,val reopens:Long,val active:Boolean)
internal data class ReportVideo(val id:Long,val events:Long,val cards:Long,val last:Instant){fun destination()=VideoDestination(id)}
internal data class ReportFacts(val kind:String,val start:LocalDate,val end:LocalDate,val observed:Instant,val provisional:Boolean,val counts:Map<String,Long>,val ratings:Map<String,Long>,val cohort:ReportRatio,val duplicates:ReportRatio,val days:List<ReportDay>,val videos:List<ReportVideo>,val unavailable:List<String>){
    override fun toString()="ReportFacts[REDACTED]"
    companion object{fun read(j:JSONObject):ReportFacts{
        require(j.s("version")=="GROWTH_FACTS_V1" && j.s("businessZone")=="Asia/Shanghai" && j.s("scope")=="RETAINED_RECORDS_AT_READ_TIME_NOT_LIFETIME_TOTALS")
        val kind=j.s("period");val a=LocalDate.parse(j.s("startDate"));val z=LocalDate.parse(j.s("endExclusive"));require(a.year>=1969 && reportWindow(kind,a)==a to z)
        val observed=Instant.parse(j.s("observedAt"));val today=observed.atZone(REPORT_ZONE).toLocalDate();require(today>=a);val provisional=j.b("provisional");require(provisional==(today<z))
        val names=listOf("collectedVideos","savedSegments","submissionRequests","duplicateResourceRequests","reviewEvents","reviewedCards","reviewedVideos","practiceCompletions","practiceReopens","practicedActions","activeLearningDays","longestLearningStreakDays")
        val c=j.getJSONObject("counts");val counts=names.associateWith{c.n(it)};val ratings=listOf("again","hard","good","easy").associateWith{c.getJSONObject("ratings").n(it)}
        fun count(k:String)=counts.getValue(k)
        require(ratings.values.fold(0L,Math::addExact)==count("reviewEvents") && count("reviewedCards")<=count("reviewEvents") && count("reviewedVideos")<=count("reviewedCards") && count("practicedActions")<=count("practiceCompletions") && count("duplicateResourceRequests")<=count("submissionRequests"))
        val days=j.rows("days",366).map{d->ReportDay(LocalDate.parse(d.s("date")),d.n("collections"),d.n("savedSegments"),d.n("reviewEvents"),d.n("practiceCompletions"),d.n("practiceReopens"),d.b("learningActivity"))}
        val expectedEnd=minOf(today.plusDays(1),z);require(days.size.toLong()==java.time.temporal.ChronoUnit.DAYS.between(a,expectedEnd))
        days.forEachIndexed{i,d->require(d.date==a.plusDays(i.toLong()) && d.active==(d.reviews>0 || d.completions>0))}
        fun sum(f:(ReportDay)->Long)=days.fold(0L){s,d->Math.addExact(s,f(d))}
        require(sum{it.collections}==count("collectedVideos") && sum{it.segments}==count("savedSegments") && sum{it.reviews}==count("reviewEvents") && sum{it.completions}==count("practiceCompletions") && sum{it.reopens}==count("practiceReopens") && days.count{it.active}.toLong()==count("activeLearningDays"))
        var streak=0;var best=0;for(d in days){streak=if(d.active)streak+1 else 0;best=maxOf(best,streak)};require(best.toLong()==count("longestLearningStreakDays"))
        val cohort=ReportRatio.read(j.getJSONObject("collectedReviewCohort"),"PERIOD_COLLECTIONS_WITH_FSRS_REVIEW_IN_SAME_PERIOD_NOT_VIEWS");require(cohort.denominator==count("collectedVideos"))
        val duplicates=ReportRatio.read(j.getJSONObject("duplicateResourceSubmissions"),"DUPLICATE_RESOURCE_SUBMISSIONS_NOT_SEMANTIC_KNOWLEDGE_DUPLICATION");require(duplicates.numerator==count("duplicateResourceRequests") && duplicates.denominator==count("submissionRequests"))
        val videos=j.rows("mostReviewedVideos",10).map{v->ReportVideo(v.n("fragmentId",1),v.n("reviewEvents",1),v.n("reviewedCards",1),Instant.parse(v.s("lastReviewedAt"))).also{require(it.cards<=it.events && it.events<=count("reviewEvents") && it.cards<=count("reviewedCards") && it.last<=observed && it.last>=a.atStartOfDay(REPORT_ZONE).toInstant() && it.last<z.atStartOfDay(REPORT_ZONE).toInstant())}}
        require(videos.map{it.id}.distinct().size==videos.size && videos.zipWithNext().all{(x,y)->x.events>=y.events} && videos.size.toLong()<=count("reviewedVideos"))
        val unavailable=j.rows("unavailable",20).map{v->v.s("metric").also{require(it.matches(Regex("[A-Z0-9_]{1,64}")) && v.s("reason").matches(Regex("[A-Z0-9_]{1,100}")))}};require(unavailable.distinct().size==unavailable.size)
        return ReportFacts(kind,a,z,observed,provisional,counts,ratings,cohort,duplicates,days,videos,unavailable)
    }}
}
internal data class ReportDetail(val report:ReportMeta,val status:String,val verified:Instant?,val facts:ReportFacts?){companion object{fun read(j:JSONObject,id:Long):ReportDetail{
    require(j.s("interpretation")=="FACTS_ONLY_NO_MODEL;CLIENT_REVIEW_TIME_AND_SELF_REPORTED_PRACTICE_NOT_WATCH_TIME_OR_MASTERY;VERIFIED_AGAINST_CURRENT_RETAINED_RECORDS")
    val row=ReportMeta.read(j.getJSONObject("report"));require(row.id==id);val status=j.s("evidenceStatus");require(status in setOf("NOT_READY","CURRENT","STALE","INVALID_WINDOW","INVALID_SNAPSHOT"));require((row.state=="SUCCEEDED")== (status!="NOT_READY"))
    val facts=if(j.isNull("facts"))null else ReportFacts.read(j.getJSONObject("facts"));val verified=j.time("verifiedAt");require((status=="CURRENT")== (facts!=null))
    if(facts!=null)require(row.version==REPORT_VERSION && row.kind==facts.kind && row.start==facts.start && row.end==facts.end && verified==facts.observed && row.built!=null && row.observed!=null)
    return ReportDetail(row,status,verified,facts)
}}}
internal data class ReportCapabilities(val enabled:Boolean){companion object{fun read(j:JSONObject):ReportCapabilities{require(j.s("version")==REPORT_VERSION && j.s("mode")=="FACTS_ONLY_NO_MODEL" && !j.b("modelInvoked") && j.b("confirmationRequired") && j.n("maxPending")==12L && j.s("businessZone")=="Asia/Shanghai");return ReportCapabilities(j.b("workerEnabled"))}}}
internal data class ReportPending(val key:String,val kind:String,val target:Long,val period:String,val start:LocalDate,val end:LocalDate,val payload:String){
    init{
        require(UUID.fromString(key).toString()==key && target>=0 && period in REPORT_KINDS && reportWindow(period,start)==start to end && payload.length<=2000)
        val b=body();val fields=if(kind=="BUILD")setOf("requestKey","period","date","expectedRevision","confirmed") else setOf("requestKey","expectedRevision","confirmed")
        require(kind in setOf("BUILD","CANCEL") && (kind!="CANCEL" || target>0) && b.keys().asSequence().toSet()==fields && b.s("requestKey")==key && b.b("confirmed"));val rev=b.n("expectedRevision");require(kind!="CANCEL" || rev>0)
        if(kind=="BUILD"){require(b.s("period")==period && reportWindow(period,reportDate(b.s("date")))==start to end && (target!=0L || rev==0L))}
    }
    fun body()=JSONObject(payload)
    fun json()=JSONObject().put("key",key).put("kind",kind).put("target",target).put("period",period).put("start",start.toString()).put("end",end.toString()).put("payload",payload).toString()
    override fun toString()="ReportPending[kind=$kind]"
    companion object{
        fun read(raw:String):ReportPending{require(raw.length<=5000);val j=JSONObject(raw);require(j.keys().asSequence().toSet()==setOf("key","kind","target","period","start","end","payload"));return ReportPending(j.s("key"),j.s("kind"),j.n("target"),j.s("period"),LocalDate.parse(j.s("start")),LocalDate.parse(j.s("end")),j.s("payload"))}
        fun build(lookup:ReportLookup):ReportPending{val key=UUID.randomUUID().toString();return ReportPending(key,"BUILD",lookup.report?.id?:0,lookup.kind,lookup.start,lookup.end,JSONObject().put("requestKey",key).put("period",lookup.kind).put("date",maxOf(lookup.start,LocalDate.of(1970,1,1)).toString()).put("expectedRevision",lookup.revision).put("confirmed",true).toString())}
        fun cancel(row:ReportMeta):ReportPending{require(row.active);val key=UUID.randomUUID().toString();return ReportPending(key,"CANCEL",row.id,row.kind,row.start,row.end,JSONObject().put("requestKey",key).put("expectedRevision",row.revision).put("confirmed",true).toString())}
    }
}
internal class ReportClient(private val call:suspend(String,String,JSONObject?)->JSONObject){
    suspend fun capabilities()=ReportCapabilities.read(call("GET","$REPORTS/capabilities",null))
    suspend fun lookup(kind:String,date:LocalDate):ReportLookup{reportDate(date.toString());return ReportLookup.read(call("GET","$REPORTS/lookup?period=$kind&date=$date",null),kind,date)}
    suspend fun get(id:Long):ReportDetail{require(id>0);return ReportDetail.read(call("GET","$REPORTS/$id",null),id)}
    suspend fun list(kind:String,before:Long?=null):Pair<List<ReportMeta>,Long?>{
        require(kind in REPORT_KINDS && (before==null || before>0));val j=call("GET","$REPORTS?period=$kind&limit=20"+(before?.let{"&before=$it"}?:""),null);val rows=j.rows("items",20).map(ReportMeta::read);val next=if(j.isNull("nextBefore"))null else j.n("nextBefore",1)
        require(rows.all{it.kind==kind && (before==null || it.id<before)} && rows.zipWithNext().all{(a,b)->a.id>b.id} && (next==null || rows.size==20 && next==rows.last().id));return rows to next
    }
    suspend fun send(p:ReportPending):ReportMeta{
        val j=call("POST",if(p.kind=="BUILD")REPORTS else "$REPORTS/${p.target}/cancel",p.body());val row=ReportMeta.read(j.getJSONObject("report"));val receipt=j.n("receiptRevision",1);val reused=j.b("reused");val expected=p.body().n("expectedRevision")
        require(row.kind==p.period && row.start==p.start && row.end==p.end && (p.target==0L || row.id==p.target) && receipt==Math.addExact(expected,1) && row.revision>=receipt)
        if(!reused)require(row.revision==receipt && row.state==if(p.kind=="BUILD")"PENDING" else "CANCELLED")
        return row
    }
}
