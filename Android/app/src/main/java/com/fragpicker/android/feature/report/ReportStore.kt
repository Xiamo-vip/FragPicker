package com.fragpicker.android.feature.report

import android.content.Context

internal interface ReportJournal {fun read():ReportPending?;fun put(value:ReportPending);fun acknowledge(value:ReportPending);fun discard()}
internal class ReportStore(context:Context,owner:Long,base:String):ReportJournal {
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init{require(owner>0)}
    override fun read():ReportPending?=synchronized(lock){prefs.getString(key,null)?.let(ReportPending::read)}
    override fun put(value:ReportPending)=synchronized(lock){val old=read();check(old==null || old==value);check(prefs.edit().putString(key,value.json()).commit())}
    override fun acknowledge(value:ReportPending)=synchronized(lock){val old=read();check(old==null || old==value);discard()}
    override fun discard()=synchronized(lock){check(prefs.edit().remove(key).commit())}
    companion object{internal const val NAME="periodic_report_pending_v1";private val lock=Any();fun clearAll(context:Context)=synchronized(lock){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}}
}
