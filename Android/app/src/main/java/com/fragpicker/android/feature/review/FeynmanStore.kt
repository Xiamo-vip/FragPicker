package com.fragpicker.android.feature.review

import android.content.Context

internal class FeynmanStore(context:Context,owner:Long,base:String){
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init{require(owner>0)}
    fun read()=prefs.getString(key,null)?.let(FeynmanPending::read)
    fun save(value:FeynmanPending?){check(prefs.edit().putString(key,value?.json()).commit()){"Feynman request could not be saved"}}
    companion object{
        internal const val NAME="feynman_pending_v1"
        fun clearAll(context:Context){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}
    }
}
