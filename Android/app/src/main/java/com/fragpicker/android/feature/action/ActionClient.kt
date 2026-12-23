package com.fragpicker.android.feature.action

import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.topic.topicLong
import com.fragpicker.android.feature.topic.topicText
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal const val ACTIONS="/api/v1/actions"
internal const val LOCAL_ACTION_VERSION="ACTION_LOCAL_RULES_V1"
private fun JSONObject.n(k:String,min:Long=1)=topicLong(k,min)
private fun JSONObject.b(k:String)=get(k) as Boolean
private fun JSONObject.t(k:String,max:Int,required:Boolean=false)=(get(k) as String).also{topicText(it,max,required)}
private fun JSONObject.h(k:String)=getString(k).also{require(it.matches(Regex("[a-f0-9]{64}")))}
private fun JSONObject.optional(k:String)=if(isNull(k))null else n(k)
private fun JSONObject.rows(k:String,max:Int):List<JSONObject>{val a=getJSONArray(k);require(a.length()<=max);return (0 until a.length()).map{a.getJSONObject(it)}}
private fun day(s:String)=LocalDate.parse(s).also{require(it.year in 1000..9999)}
private fun nullable(v:Any?)=v?:JSONObject.NULL
internal data class ActionEvidence(val kind:String,val ordinal:Long,val start:Long,val end:Long,val text:String,val hash:String,val truncated:Boolean){override fun toString()="ActionEvidence[REDACTED]"}
internal data class ActionSource(val segment:Long,val video:Long,val revision:Long,val start:Long,val end:Long,val title:String,val hash:String,val evidence:List<ActionEvidence>){
    fun destination()=VideoDestination(video,start,end)
    override fun toString()="ActionSource[segment=$segment]"
    companion object{fun read(j:JSONObject):ActionSource{
        require(j.getString("version")=="ACTION_SOURCE_V1" && j.getString("scope")=="MAX_3_TRANSCRIPT_3_OCR_500_CHARS_NOT_EXHAUSTIVE" && j.b("confirmationRequired") && j.getString("semanticSupport")=="NOT_ASSESSED")
        j.n("invalidExcluded",0);val a=j.n("startMs",0);val z=j.n("endMs",0);require(z>a)
        val evidence=j.rows("sources",6).map{s->val k=s.getString("sourceKind");require(k in setOf("TRANSCRIPT","OCR"));val ordinal=s.n("sourceOrdinal",0);val start=s.n("startMs",0);val end=s.n("endMs",0);require(end>=start && (k!="OCR" || start==end && ordinal==start));ActionEvidence(k,ordinal,start,end,s.t("text",500).also{require(it.isNotBlank())},s.h("sourceHash"),s.b("truncated"))}
        require(evidence.groupingBy{it.kind}.eachCount().values.all{it<=3});require(j.getString("evidenceStatus")==if(evidence.isEmpty())"INSUFFICIENT" else "AVAILABLE")
        return ActionSource(j.n("segmentId"),j.n("fragmentId"),j.n("segmentRevision"),a,z,j.t("title",200),j.h("inputFingerprint"),evidence)
    }}
}
internal data class PracticeTask(val id:Long,val video:Long,val segment:Long,val sourceRevision:Long,val title:String,val description:String,val due:LocalDate?,val status:String,val result:String,val origin:String,val revision:Long,val overdue:Boolean){
    override fun toString()="PracticeTask[id=$id]"
    companion object{fun read(j:JSONObject):PracticeTask{
        val status=j.getString("status");require(status in setOf("OPEN","COMPLETED"));val completed=if(j.isNull("completedAt"))null else Instant.parse(j.getString("completedAt"));require((status=="COMPLETED")== (completed!=null))
        val created=Instant.parse(j.getString("createdAt"));require(Instant.parse(j.getString("updatedAt"))>=created)
        val origin=j.getString("origin");require(origin in setOf("USER_CREATED","USER_REVIEWED_LOCAL","USER_REVIEWED_MODEL"))
        if(origin!="USER_CREATED"){require(j.getString("suggestionVersion")==if(origin=="USER_REVIEWED_MODEL")"ACTION_MODEL_DRAFTS_V1" else LOCAL_ACTION_VERSION);require(j.n("suggestionIndex",0)<=4);j.h("suggestionFingerprint")}else require(listOf("suggestionVersion","suggestionIndex","suggestionFingerprint").all{j.isNull(it)})
        val due=if(j.isNull("dueDate"))null else day(j.getString("dueDate"));val overdue=j.b("overdue");require(!overdue || status=="OPEN" && due!=null)
        val result=j.t("resultNote",2000);if(status=="COMPLETED")topicText(result,2000,true)
        return PracticeTask(j.n("id"),j.n("fragmentId"),j.n("segmentId"),j.n("sourceRevision"),j.t("title",200,true),j.t("description",2000),due,status,result,origin,j.n("revision"),overdue)
    }}
}
internal data class PracticeDetail(val task:PracticeTask,val source:ActionSource?){
    override fun toString()="PracticeDetail[id=${task.id}]"
    companion object{fun read(j:JSONObject):PracticeDetail{
        require(j.getString("interpretation")=="USER_DEFINED_TASK;COMPLETION_AND_RESULTS_SELF_REPORTED;SOURCE_SEMANTIC_SUPPORT_NOT_ASSESSED;ORIGIN_REFERS_TO_CREATION_ONLY")
        val task=PracticeTask.read(j.getJSONObject("action"));val status=j.getString("basisStatus");require(status in setOf("CURRENT","STALE"));val source=if(j.isNull("source"))null else ActionSource.read(j.getJSONObject("source"));require((status=="CURRENT")== (source!=null));if(source!=null)require(source.segment==task.segment && source.video==task.video && source.revision==task.sourceRevision)
        return PracticeDetail(task,source)
    }}
}
internal data class ActionCandidate(val index:Int,val title:String,val description:String,val conditions:List<String>,val quote:String,val sourceIndex:Int,val editRequired:Boolean,val hash:String){override fun toString()="ActionCandidate[index=$index]"}
internal data class ActionDraft(val source:ActionSource,val status:String,val candidates:List<ActionCandidate>,val hasMore:Boolean){
    override fun toString()="ActionDraft[status=$status]"
    companion object{fun read(j:JSONObject):ActionDraft{
        require(j.getString("algorithmVersion")==LOCAL_ACTION_VERSION && j.getString("mode")=="LOCAL_LITERAL_RULES_NO_MODEL" && j.b("notExhaustive") && !j.b("persisted") && j.b("confirmationRequired") && j.getString("conditionsInterpretation")=="EXPLICIT_PREFIX_ONLY_MAY_BE_INCOMPLETE")
        val source=ActionSource.read(j.getJSONObject("source"));val candidates=j.rows("items",5).mapIndexed{i,c->
            require(c.n("index",0)==i.toLong() && c.getString("origin")=="LOCAL_RULE_CANDIDATE" && c.getString("semanticSupport")=="NOT_ASSESSED" && c.b("reviewRequired"))
            val e=c.getJSONObject("evidence");val index=e.n("sourceIndex",0).also{require(it<=5)}.toInt();require(index in source.evidence.indices);val s=source.evidence[index];val a=e.n("startUtf16",0).also{require(it<=s.text.length)}.toInt();val b=e.n("endUtf16",0).also{require(it<=s.text.length)}.toInt();require(a in 0 until b && b<=s.text.length);val quote=e.t("quote",500).also{require(it.isNotBlank())}
            require(s.text.substring(a,b)==quote && e.getString("sourceKind")==s.kind && e.n("sourceOrdinal",0)==s.ordinal && e.n("startMs",0)==s.start && e.n("endMs",0)==s.end && e.h("sourceHash")==s.hash && e.getString("timePrecision")=="SOURCE_SENTENCE_OR_FRAME_NOT_WORD_ALIGNMENT" && e.b("contextExtendsSegment")== (s.start<source.start || s.end>source.end))
            val arr=c.getJSONArray("conditions");require(arr.length()<=1);val conditions=(0 until arr.length()).map{n->(arr.get(n) as String).also{topicText(it,200,true)}}
            ActionCandidate(i,c.t("title",200,true),c.t("description",2000),conditions,quote,index,c.b("requiresTitleEdit"),c.h("candidateFingerprint"))
        }
        val status=j.getString("status");require(status==if(source.evidence.isEmpty())"INSUFFICIENT_EVIDENCE" else if(candidates.isEmpty())"NO_EXPLICIT_ACTION_FOUND" else "DRAFT_ONLY")
        val matched=j.n("matchedCandidates",0);require(matched<=3000 && matched>=candidates.size && candidates.size==minOf(5,matched.toInt()));j.n("duplicateQuotesExcluded",0);j.n("excludedWindows",0);require(j.b("hasMore")== (matched>5))
        return ActionDraft(source,status,candidates,j.b("hasMore"))
    }}
}
internal data class ActionCounts(val open:Long,val completed:Long,val overdue:Long,val transitions:Long,val reopens:Long,val date:LocalDate){companion object{fun read(j:JSONObject):ActionCounts{
    require(j.getString("businessZone")=="Asia/Shanghai" && j.getString("interpretation")=="USER_REPORTED_ACTIONS_NOT_WATCH_TIME_OR_MASTERY;CURRENT_STATE_SEPARATE_FROM_TRANSITION_HISTORY")
    val open=j.n("openActions",0);val overdue=j.n("overdueActions",0);require(overdue<=open);return ActionCounts(open,j.n("completedActions",0),overdue,j.n("recordedCompletions",0),j.n("recordedReopens",0),day(j.getString("businessDate")))
}}}
internal data class ActionPending(val key:String,val kind:String,val target:Long,val segment:Long,val payload:String){
    init{
        require(UUID.fromString(key).toString()==key && segment>0 && payload.length<=20000);val b=body()
        val common=when(kind){"CREATE"->setOf("requestKey","segmentId","sourceFingerprint","title","description","dueDate","confirmed");"APPROVE"->setOf("requestKey","segmentId","inputFingerprint","algorithmVersion","candidateIndex","candidateFingerprint","editedTitle","editedDescription","dueDate","confirmed");"EDIT"->setOf("eventId","revision","title","description","dueDate","resultNote","confirmed");"STATUS"->setOf("eventId","revision","completed","resultNote","confirmed");"SOURCE"->setOf("eventId","revision","sourceFingerprint","confirmed");"DELETE"->setOf("revision");else->error("Invalid action operation")}
        require(b.keys().asSequence().toSet()==common)
        if(kind in setOf("CREATE","APPROVE")){require(target==0L && b.getString("requestKey")==key && b.n("segmentId")==segment)}else{require(target>0);b.n("revision");if(kind!="DELETE")require(b.getString("eventId")==key)}
        if(kind!="DELETE")require(b.b("confirmed"))
        if(kind in setOf("CREATE","EDIT")){b.t("title",200,true);b.t("description",2000)}
        if(kind in setOf("EDIT","STATUS")){b.t("resultNote",2000);if(kind=="STATUS" && b.b("completed"))topicText(b.getString("resultNote"),2000,true)}
        if(kind in setOf("CREATE","SOURCE"))b.h("sourceFingerprint")
        if(kind in setOf("CREATE","APPROVE","EDIT") && !b.isNull("dueDate"))day(b.getString("dueDate"))
        if(kind=="APPROVE"){b.h("inputFingerprint");b.h("candidateFingerprint");require(b.getString("algorithmVersion")==LOCAL_ACTION_VERSION && b.n("candidateIndex",0)<=4);if(!b.isNull("editedTitle"))b.t("editedTitle",200,true);if(!b.isNull("editedDescription"))b.t("editedDescription",2000)}
    }
    fun body()=JSONObject(payload)
    fun json()=JSONObject().put("key",key).put("kind",kind).put("target",target).put("segment",segment).put("payload",payload).toString()
    override fun toString()="ActionPending[kind=$kind]"
    companion object{
        fun read(raw:String):ActionPending{require(raw.length<=40000);val j=JSONObject(raw);require(j.keys().asSequence().toSet()==setOf("key","kind","target","segment","payload"));return ActionPending(j.getString("key"),j.getString("kind"),j.n("target",0),j.n("segment"),j.getString("payload"))}
        fun create(s:ActionSource,title:String,description:String,due:LocalDate?,draft:ActionDraft?=null,candidate:ActionCandidate?=null):ActionPending{
            val key=UUID.randomUUID().toString();val b=JSONObject().put("requestKey",key).put("segmentId",s.segment).put("dueDate",nullable(due?.toString())).put("confirmed",true)
            if(candidate==null){require(draft==null);b.put("sourceFingerprint",s.hash).put("title",topicText(title,200,true)).put("description",topicText(description,2000,false))}
            else{require(draft?.source==s && candidate in draft.candidates);b.put("inputFingerprint",s.hash).put("algorithmVersion",LOCAL_ACTION_VERSION).put("candidateIndex",candidate.index).put("candidateFingerprint",candidate.hash).put("editedTitle",topicText(title,200,true)).put("editedDescription",topicText(description,2000,false))}
            return ActionPending(key,if(candidate==null)"CREATE" else "APPROVE",0,s.segment,b.toString())
        }
        fun edit(d:PracticeDetail,title:String,description:String,due:LocalDate?,result:String)=command(d,"EDIT"){it.put("title",topicText(title,200,true)).put("description",topicText(description,2000,false)).put("dueDate",nullable(due?.toString())).put("resultNote",topicText(result,2000,false))}
        fun status(d:PracticeDetail,result:String):ActionPending{require(d.source!=null);return command(d,"STATUS"){it.put("completed",d.task.status!="COMPLETED").put("resultNote",topicText(result,2000,d.task.status!="COMPLETED"))}}
        fun source(d:PracticeDetail,s:ActionSource):ActionPending{require(d.task.segment==s.segment && d.task.video==s.video);return command(d,"SOURCE"){it.put("sourceFingerprint",s.hash)}}
        fun delete(d:PracticeDetail)=ActionPending(UUID.randomUUID().toString(),"DELETE",d.task.id,d.task.segment,JSONObject().put("revision",d.task.revision).toString())
        private fun command(d:PracticeDetail,kind:String,fill:(JSONObject)->Unit):ActionPending{val key=UUID.randomUUID().toString();val b=JSONObject().put("eventId",key).put("revision",d.task.revision).put("confirmed",true);fill(b);return ActionPending(key,kind,d.task.id,d.task.segment,b.toString())}
    }
}
internal class ActionClient(private val call:suspend(String,String,JSONObject?)->JSONObject){
    suspend fun enabled():Boolean{val j=call("GET","$ACTIONS/suggestions/capabilities",null);require(j.getString("algorithmVersion")==LOCAL_ACTION_VERSION && j.getString("mode")=="LOCAL_LITERAL_RULES_NO_MODEL" && j.n("maxCandidates")==5L && !j.b("modelInvoked") && !j.b("cloudGenerationAvailable") && j.b("confirmationRequired") && j.b("reviewRequired"));return j.b("enabled")}
    suspend fun segments(before:Long?=null)=com.fragpicker.android.feature.review.ReviewGenerationClient{m,p,b,_->call(m,p,b)}.segments(before)
    suspend fun source(segment:Long)=ActionSource.read(call("POST","$ACTIONS/preview",JSONObject().put("segmentId",segment))).also{require(it.segment==segment)}
    suspend fun suggestions(segment:Long)=ActionDraft.read(call("POST","$ACTIONS/suggestions/preview",JSONObject().put("segmentId",segment))).also{require(it.source.segment==segment)}
    suspend fun counts()=ActionCounts.read(call("GET","$ACTIONS/progress",null))
    suspend fun list(status:String?,overdue:Boolean,segment:Long?,before:Long?=null):Pair<List<PracticeTask>,Long?>{
        require(status==null || status in setOf("OPEN","COMPLETED"));require(segment==null || segment>0);require(before==null || before>0)
        val path="$ACTIONS?limit=20"+(status?.let{"&status=$it"}?:"")+(if(overdue)"&overdue=true" else "")+(segment?.let{"&segmentId=$it"}?:"")+(before?.let{"&before=$it"}?:"")
        val j=call("GET",path,null);val rows=j.rows("items",20).map(PracticeTask::read);require(rows.all{(status==null || it.status==status) && (!overdue || it.overdue) && (segment==null || it.segment==segment) && (before==null || it.id<before)} && rows.zipWithNext().all{(a,b)->a.id>b.id})
        val next=j.optional("nextBefore");require(next==null || rows.isNotEmpty() && next==rows.last().id);return rows to next
    }
    suspend fun get(id:Long)=PracticeDetail.read(call("GET","$ACTIONS/$id",null)).also{require(it.task.id==id)}
    suspend fun send(p:ActionPending):PracticeDetail?{
        val b=p.body();if(p.kind=="DELETE"){require(call("DELETE","$ACTIONS/${p.target}?expectedRevision=${b.n("revision")}",null).length()==0);return null}
        val path=when(p.kind){"CREATE"->ACTIONS;"APPROVE"->"$ACTIONS/suggestions/approve";"EDIT"->"$ACTIONS/${p.target}";"STATUS"->"$ACTIONS/${p.target}/completion";else->"$ACTIONS/${p.target}/source"}
        val j=call(if(p.kind in setOf("CREATE","APPROVE"))"POST" else "PUT",path,b);val reused=j.b("reused");val d=PracticeDetail.read(j.getJSONObject("detail"));require(d.task.segment==p.segment)
        if(p.target>0){require(d.task.id==p.target);val applied=j.b("applied");val revision=j.n("receiptRevision");require(revision==Math.addExact(b.n("revision"),if(applied)1L else 0L) && d.task.revision>=revision);if(!reused){require(d.task.revision==revision);if(p.kind=="STATUS")require((d.task.status=="COMPLETED")==b.b("completed"));if(p.kind=="SOURCE")require(d.source?.hash==b.getString("sourceFingerprint"))}}
        else require(d.task.origin==if(p.kind=="APPROVE")"USER_REVIEWED_LOCAL" else "USER_CREATED")
        return d
    }
}
