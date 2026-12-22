package com.fragpicker.android.feature.claims

import android.content.Context
import java.io.IOException

internal class ComparisonJournalFailure : IOException("Comparison journal could not be committed")
/** Tiny non-secret intent journal. commit must succeed before any write request is sent. */
internal class ComparisonPendingStore(context: Context, private val owner: Long, baseUrl: String = com.fragpicker.android.BuildConfig.API_BASE_URL) {
    init { require(owner > 0) }
    private val preferences=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val prefix="${baseUrl.trimEnd('/')}:$owner"
    fun read(): String?=preferences.getString("pending_$prefix",null)
    fun save(value: String?) {
        if(value != null) {
            require(value.length <= 4096)
            val candidate=runCatching { ComparisonCommand.read(value).owner }.getOrElse { ComparisonControl.read(value).owner }
            require(candidate == owner)
        }
        if(!preferences.edit().putString("pending_$prefix",value).commit()) throw ComparisonJournalFailure()
    }
    fun selected(): Long?=preferences.getLong("selected_$prefix",0).takeIf { it > 0 }
    fun receipt(task: ComparisonTask) { if(!preferences.edit().putLong("selected_$prefix",task.id).commit()) throw ComparisonJournalFailure() }
    companion object {
        private const val NAME="comparison_intents_v1"
        fun clearAll(context: Context) { if(!context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit()) throw ComparisonJournalFailure() }
    }
}
