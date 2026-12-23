package com.fragpicker.android

import android.app.Application
import com.fragpicker.android.core.auth.*

class FragPickerApplication : Application() {
    // One process-wide owner keeps retained ViewModels and recreated activities on the same session.
    val authRepository by lazy { AuthRepository(AuthApi(), SessionVault(applicationContext)) {
        com.fragpicker.android.feature.claims.ComparisonPendingStore.clearAll(applicationContext)
        com.fragpicker.android.feature.review.ReviewPendingStore.clearAll(applicationContext)
        com.fragpicker.android.feature.topic.TopicStore.clearAll(applicationContext)
        com.fragpicker.android.feature.plan.PlanStore.clearAll(applicationContext)
        com.fragpicker.android.feature.action.ActionStore.clearAll(applicationContext)
        com.fragpicker.android.feature.action.ActionAiStore.clearAll(applicationContext)
        com.fragpicker.android.feature.report.ReportStore.clearAll(applicationContext)
        com.fragpicker.android.feature.report.ReportAnalysisStore.clearAll(applicationContext)
        com.fragpicker.android.feature.export.ExportStore.clearAll(applicationContext)
    } }
}
