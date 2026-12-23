package com.fragpicker.android

import android.app.Application
import com.fragpicker.android.core.auth.*

class FragPickerApplication : Application() {
    // One process-wide owner keeps retained ViewModels and recreated activities on the same session.
    val authRepository by lazy { AuthRepository(AuthApi(), SessionVault(applicationContext),
        identity = OfflineIdentityStore(applicationContext),
        canConnect = { getSystemService(android.net.ConnectivityManager::class.java).activeNetwork != null }) {
        val cleanups = listOf<() -> Unit>(
            { com.fragpicker.android.feature.offline.OfflineReviewsScheduling.clearAll(applicationContext) },
            { com.fragpicker.android.feature.offline.OfflineDownloads.clearAll(applicationContext) },
            { com.fragpicker.android.feature.offline.OfflineLibrary.clearAll(applicationContext) },
            { com.fragpicker.android.feature.claims.ComparisonPendingStore.clearAll(applicationContext) },
            { com.fragpicker.android.feature.review.ReviewPendingStore.clearAll(applicationContext) },
            { com.fragpicker.android.feature.topic.TopicStore.clearAll(applicationContext) },
            { com.fragpicker.android.feature.plan.PlanStore.clearAll(applicationContext) },
            { com.fragpicker.android.feature.action.ActionStore.clearAll(applicationContext) },
            { com.fragpicker.android.feature.action.ActionAiStore.clearAll(applicationContext) },
            { com.fragpicker.android.feature.report.ReportStore.clearAll(applicationContext) },
            { com.fragpicker.android.feature.report.ReportAnalysisStore.clearAll(applicationContext) },
            { com.fragpicker.android.feature.export.ExportStore.clearAll(applicationContext) }
        )
        // One failed cleanup must not leave another account-scoped store live after logout.
        var failed = false
        for (cleanup in cleanups) try { cleanup() } catch (_: Exception) { failed = true }
        check(!failed) { "Local cleanup incomplete" }
    } }
}
