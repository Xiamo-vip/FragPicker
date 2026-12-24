package com.fragpicker.android.feature.review

import android.content.Context
import org.json.JSONObject
import java.time.Instant

internal class ReviewPendingStore(context: Context, owner: Long, base: String) {
    private val prefs=context.applicationContext.getSharedPreferences(NAME,Context.MODE_PRIVATE)
    private val key="${base.trimEnd('/')}:$owner"
    init { require(owner>0) }
    fun read(): StudySubmission? = prefs.getString(key,null)?.let { raw ->
        val j=JSONObject(raw)
        StudySubmission(j.getLong("cardId"),j.getLong("cardRevision"),j.getString("eventId"),StudyRating.valueOf(j.getString("rating")),
            if(j.isNull("reviewedAt")) null else Instant.parse(j.getString("reviewedAt")))
    }
    fun save(value: StudySubmission?) {
        val body=value?.body()?.put("cardId",value.cardId)?.toString()
        check(prefs.edit().putString(key,body).commit()) { "Review request could not be saved" }
    }
    companion object {
        private const val NAME="review_pending_v1"
        fun clearAll(context: Context) { check(context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit().clear().commit());CardDraftStore.clearAll(context);ReviewGenerationStore.clearAll(context);ChatReviewStore.clearAll(context);FeynmanStore.clearAll(context) }
    }
}
