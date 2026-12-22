package com.fragpicker.android.feature.topic

import android.content.Context

internal interface TopicJournal {
    fun read():TopicPending?
    fun put(value:TopicPending)
    fun acknowledge(value:TopicPending)
    fun discard()
}
internal class TopicStore(context:Context,owner:Long,base:String):TopicJournal {
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init{require(owner>0)}
    override fun read():TopicPending?=synchronized(lock){prefs.getString(key,null)?.let(TopicPending::read)}
    override fun put(value:TopicPending)=synchronized(lock){val previous=read();check(previous==null || previous==value){"Another topic operation is pending"};check(prefs.edit().putString(key,value.json()).commit()){"Topic journal write failed"}}
    override fun acknowledge(value:TopicPending)=synchronized(lock){val previous=read();check(previous==null || previous==value){"Topic journal changed"};discard()}
    override fun discard()=synchronized(lock){check(prefs.edit().remove(key).commit()){"Topic journal clear failed"}}
    companion object {
        internal const val NAME="topic_pending_v1"
        private val lock=Any()
        fun clearAll(context:Context)=synchronized(lock){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}
    }
}
