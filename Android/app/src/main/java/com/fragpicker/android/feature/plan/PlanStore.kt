package com.fragpicker.android.feature.plan

import android.content.Context

internal interface PlanJournal {
    fun read():PlanPending?
    fun put(value:PlanPending)
    fun acknowledge(value:PlanPending)
    fun discard()
}
internal class PlanStore(context:Context,owner:Long,base:String):PlanJournal {
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init{require(owner>0)}
    override fun read():PlanPending?=synchronized(lock){prefs.getString(key,null)?.let(PlanPending::read)}
    override fun put(value:PlanPending)=synchronized(lock){val previous=read();check(previous==null || previous==value){"Another plan operation is pending"};check(prefs.edit().putString(key,value.json()).commit())}
    override fun acknowledge(value:PlanPending)=synchronized(lock){val previous=read();check(previous==null || previous==value){"Plan journal changed"};discard()}
    override fun discard()=synchronized(lock){check(prefs.edit().remove(key).commit())}
    companion object{
        internal const val NAME="learning_plan_pending_v1"
        private val lock=Any()
        fun clearAll(context:Context)=synchronized(lock){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}
    }
}
