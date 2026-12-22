package com.fragpicker.android.feature.review

import android.content.Context

internal class ReviewGenerationStore(context:Context,owner:Long,base:String){
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init{require(owner>0)}
    fun read()=prefs.getString(key,null)?.let(GenerationPending::read)
    fun save(value:GenerationPending?){check(prefs.edit().putString(key,value?.json()).commit()){"Review generation request could not be saved"}}
    companion object{
        private const val NAME="review_generation_pending_v1"
        fun clearAll(context:Context){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}
    }
}
