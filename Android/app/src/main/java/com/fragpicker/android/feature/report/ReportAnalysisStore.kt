package com.fragpicker.android.feature.report

import android.content.Context
import org.json.JSONObject

internal data class AnalysisLast(val request:AnalysisPending,val state:String){
    init{require(request.session!=null && request.turn!=null && state in setOf("COMPLETED","FAILED"))}
    fun json()=JSONObject().put("request",request.json()).put("state",state).toString()
    override fun toString()="AnalysisLast[REDACTED]"
    companion object{fun read(raw:String):AnalysisLast{require(raw.length<=6000);val j=JSONObject(raw);require(j.keys().asSequence().toSet()==setOf("request","state"));return AnalysisLast(AnalysisPending.read(j.getString("request")),j.get("state") as String)}}
}
internal interface AnalysisJournal{fun pending():AnalysisPending?;fun last(report:Long):AnalysisLast?;fun put(p:AnalysisPending);fun finish(p:AnalysisPending,state:String);fun discard(report:Long)}
internal class ReportAnalysisStore(context:Context,owner:Long,base:String):AnalysisJournal {
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE);private val scope="${base.trimEnd('/')}:$owner";private val pendingKey="$scope:pending"
    init{require(owner>0)}
    override fun pending()=synchronized(lock){prefs.getString(pendingKey,null)?.let(AnalysisPending::read)}
    override fun last(report:Long)=synchronized(lock){prefs.getString("$scope:last:$report",null)?.let(AnalysisLast::read).also{require(it==null || it.request.report==report)}}
    override fun put(p:AnalysisPending)=synchronized(lock){val old=pending();check(old==null || old.sameIntent(p) && (old.session==null || old.session==p.session) && (old.turn==null || old.turn==p.turn));check(prefs.edit().putString(pendingKey,p.json()).commit())}
    override fun finish(p:AnalysisPending,state:String)=synchronized(lock){val value=AnalysisLast(p,state);val old=pending();check(old==p || old==null && last(p.report)==value);check(prefs.edit().putString("$scope:last:${p.report}",value.json()).remove(pendingKey).commit())}
    override fun discard(report:Long)=synchronized(lock){check(prefs.edit().remove(pendingKey).remove("$scope:last:$report").commit())}
    companion object{internal const val NAME="report_analysis_receipts_v1";private val lock=Any();fun clearAll(context:Context)=synchronized(lock){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}}
}
