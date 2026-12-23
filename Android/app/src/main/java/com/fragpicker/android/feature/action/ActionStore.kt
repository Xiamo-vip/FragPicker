package com.fragpicker.android.feature.action

import android.content.Context

internal interface ActionJournal {
    fun read():ActionPending?
    fun put(value:ActionPending)
    fun acknowledge(value:ActionPending)
    fun discard()
}
internal class ActionStore(context:Context,owner:Long,base:String):ActionJournal {
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init{require(owner>0)}
    override fun read():ActionPending?=synchronized(lock){prefs.getString(key,null)?.let(ActionPending::read)}
    override fun put(value:ActionPending)=synchronized(lock){val previous=read();check(previous==null || previous==value){"Another action operation is pending"};check(prefs.edit().putString(key,value.json()).commit())}
    override fun acknowledge(value:ActionPending)=synchronized(lock){val previous=read();check(previous==null || previous==value){"Action journal changed"};discard()}
    override fun discard()=synchronized(lock){check(prefs.edit().remove(key).commit())}
    companion object{
        internal const val NAME="practice_action_pending_v1"
        private val lock=Any()
        fun clearAll(context:Context)=synchronized(lock){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}
    }
}
