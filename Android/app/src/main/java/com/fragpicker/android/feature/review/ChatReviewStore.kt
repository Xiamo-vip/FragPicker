package com.fragpicker.android.feature.review

import android.content.Context

/** One unresolved approval per backend/account; never overwrite a different uncertain write. */
internal class ChatReviewStore(context:Context,owner:Long,base:String){
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init{require(owner>0)}
    fun read()=prefs.getString(key,null)?.let(ChatReviewPending::read)
    fun save(value:ChatReviewPending?){
        if(value!=null){val old=read();check(old==null || old==value){"Unresolved chat review request exists"}}
        check(prefs.edit().putString(key,value?.json()).commit()){"Chat review request could not be persisted"}
    }
    companion object{
        private const val NAME="chat_review_pending_v1"
        fun clearAll(context:Context){check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit())}
    }
}
