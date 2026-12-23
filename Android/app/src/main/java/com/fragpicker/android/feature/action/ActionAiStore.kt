package com.fragpicker.android.feature.action

import android.content.Context

internal interface ActionAiJournal {
    fun read():ActionAiPending?
    fun put(value:ActionAiPending)
    fun acknowledge(value:ActionAiPending)
    fun discard()
}
internal class ActionAiStore(context:Context,owner:Long,base:String):ActionAiJournal {
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init{require(owner>0)}
    override fun read():ActionAiPending?=synchronized(lock){prefs.getString(key,null)?.let(ActionAiPending::read)}
    override fun put(value:ActionAiPending)=synchronized(lock){val previous=read();check(previous==null || previous==value){"Another action operation is pending"};check(prefs.edit().putString(key,value.json()).commit())}
    override fun acknowledge(value:ActionAiPending)=synchronized(lock){val previous=read();check(previous==null || previous==value){"Action journal changed"};discard()}
    override fun discard()=synchronized(lock){check(prefs.edit().remove(key).commit())}
    companion object{
        internal const val NAME="model_action_pending_v1"
        private val lock=Any()
        fun clearAll(context:Context)=synchronized(lock){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}
    }
}
