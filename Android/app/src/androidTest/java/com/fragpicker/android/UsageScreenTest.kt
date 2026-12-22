package com.fragpicker.android

import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.preserveJsonDecimals
import com.fragpicker.android.feature.usage.*
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

private val DAY = LocalDate.of(2026,12,22)
private val COVER = JSONArray(listOf("ENRICHMENT","DIGEST","CHAT"))
private fun ub(revision: Long = 0, enabled: Boolean = false, calls: Int = 0, cost: String? = null,
    priced: Boolean = false, blocked: Boolean = false, fingerprint: String = "a".repeat(64)): JSONObject {
    val policy = JSONObject().put("enabled",enabled).put("dailyCallLimit",calls).put("dailyCostLimit",cost ?: JSONObject.NULL)
        .put("currency","CNY").put("pricingFingerprint",fingerprint).put("blocked",blocked).put("revision",revision)
    val quote = JSONObject().put("model","usage-model").put("providerEnabled",false).put("currency","CNY")
        .put("inputPerMillion",if(priced) "1.00000001" else JSONObject.NULL).put("outputPerMillion",if(priced) "2" else JSONObject.NULL)
        .put("perRequestReserve",if(priced) "0.13926401" else JSONObject.NULL).put("fingerprint",fingerprint).put("priced",priced)
        .put("inputTokenCeiling",131072).put("outputTokenCeiling",4096)
    return JSONObject().put("policy",policy).put("currentQuote",quote).put("businessDate",DAY).put("coveredPurposes",COVER)
        .put("today",JSONObject().put("admitted",0).put("unpriced",0).put("currencies",0).put("currency",JSONObject.NULL).put("committed","0.00000000"))
}
private fun us(path: String, days: JSONArray = JSONArray()): JSONObject {
    val n = if(path.contains("fromDate=2026-11-23")) 30 else 7
    return JSONObject().put("fromDate",DAY.minusDays(n-1L)).put("toDate",DAY).put("newRequestsOnly",true).put("coveredPurposes",COVER).put("days",days)
}
private fun ur(id: Long = 1, owner: Long = 1): JSONObject = JSONObject().put("id",id).put("userId",owner).put("purpose","CHAT")
    .put("model","usage-model").put("state","UNKNOWN").put("businessDate",DAY).put("currency","CNY")
    .put("inputTokens",JSONObject.NULL).put("outputTokens",JSONObject.NULL).put("reservedCost","0.13926401").put("estimatedCost",JSONObject.NULL)
    .put("elapsedMs",100).put("reason","STREAM_CLOSED").put("createdAt","2026-12-21T16:00:00")
private fun up(vararg rows: JSONObject, next: Long? = null): JSONObject = JSONObject().put("items",JSONArray(rows.toList())).put("nextAfter",next ?: JSONObject.NULL)
private fun ud(currency: String, reported: Boolean) = JSONObject().put("businessDate",DAY).put("currency",currency).put("admittedCalls",1)
    .put("reportedCalls",if(reported) 1 else 0).put("unresolvedCalls",if(reported) 0 else 1).put("unpricedCalls",if(reported) 0 else 1)
    .put("reportedInputTokens",if(reported) 100 else 0).put("reportedOutputTokens",if(reported) 10 else 0)
    .put("knownEstimatedCost",if(reported) "1" else "0").put("heldReserve","0").put("elapsedMs",10)

class UsageScreenTest {
    @get:Rule val ui = createComposeRule()
    private fun waitFor(tag: String) = ui.waitUntil(30_000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun scroll(tag: String) { waitFor("usage_list"); ui.onNodeWithTag("usage_list").performScrollToNode(hasTestTag(tag)) }
    private fun click(tag: String) { scroll(tag); ui.onNodeWithTag(tag).performClick() }
    private fun form(calls: String, cost: String = "", enable: Boolean = true) {
        scroll("usage_calls"); ui.onNodeWithTag("usage_calls").performTextReplacement(calls)
        scroll("usage_cost"); ui.onNodeWithTag("usage_cost").performTextReplacement(cost)
        if(enable) { scroll("usage_enabled"); ui.onNodeWithTag("usage_enabled").performClick() }
    }
    @Test fun exactDecimalLexemesAndIntentBoundsNeverRoundThroughDouble() {
        val raw = """{"cash":999999999.12345678,"id":9007199254740993,"exp":1e-8,"text":"\"1.20\""}"""
        val j = JSONObject(preserveJsonDecimals(raw))
        assertEquals("999999999.12345678",j.getString("cash")); assertEquals(9007199254740993L,j.getLong("id"))
        assertEquals("1e-8",j.getString("exp")); assertEquals("\"1.20\"",j.getString("text"))
        val b = UsageBudget.read(ub(priced=true))
        val intent = BudgetIntent.create(b,true,"20","999999999.12345678",false)
        assertEquals("999999999.12345678",intent.body().getString("dailyCostLimit")); assertEquals(intent,BudgetIntent.read(intent.body().toString()))
        for(calls in listOf("-1","1.0","1e2","1000001","00")) assertTrue(runCatching { BudgetIntent.create(b,true,calls,"",false) }.isFailure)
        for(cost in listOf("-1","NaN","Infinity","1e2","0.123456789","1,00")) assertTrue(runCatching { BudgetIntent.create(b,true,"1",cost,false) }.isFailure)
        assertTrue(runCatching { amount("1e-999999") }.isFailure)
        assertTrue(runCatching { BudgetIntent.create(UsageBudget.read(ub()),true,"1","0",false) }.isFailure)
        assertTrue(runCatching { UsagePage.read(up(ur(owner=2)),1,0) }.isFailure)
        assertTrue(runCatching { UsagePage.read(up(ur(2),ur(1)),1,0) }.isFailure)
        assertTrue(runCatching { UsagePage.read(up(ur(1),next=99),1,0) }.isFailure)
        for(code in listOf("AI_BUDGET_CALL_LIMIT","AI_BUDGET_COST_LIMIT","AI_BUDGET_PRICING_CHANGED","AI_BUDGET_OVERRUN_REVIEW"))
            assertTrue(com.fragpicker.android.feature.chat.chatError(code).contains("模型用量与预算"))
    }
    @Test fun readsTruthfulEmptyCoverageWithoutAnyMutation() {
        var writes = 0
        ui.setContent { UsageScreen(1,{ method,path,_ ->
            if(method != "GET") writes++
            when { path.endsWith("/budget") -> ub(); path.contains("/records?") -> up(); else -> us(path) }
        },{}) }
        waitFor("usage_today"); ui.onNodeWithTag("usage_today").assertTextEquals("今日已准入 0 次")
        ui.onNodeWithTag("usage_coverage").assertTextContains("知识增强 · 日总结 · 流式聊天")
        scroll("usage_empty"); ui.onNodeWithTag("usage_empty").assertTextContains("不代表其他服务没有费用",substring=true)
        click("usage_range_30"); scroll("usage_empty"); assertEquals(0,writes)
    }
    @Test fun savesOnlyAfterExplicitConfirmationWithExactMoneyAndRevision() {
        var current = ub(priced=true); val bodies = mutableListOf<JSONObject>()
        ui.setContent { UsageScreen(1,{ method,path,body ->
            if(method == "PUT") { bodies += body!!; current = ub(1,true,20,body.getString("dailyCostLimit"),priced=true); current }
            else when { path.endsWith("/budget") -> current; path.contains("/records?") -> up(); else -> us(path) }
        },{}) }
        waitFor("usage_coverage"); scroll("usage_policy"); form("20","999999999.12345678"); click("usage_review")
        ui.onNodeWithTag("usage_accept").assertIsEnabled(); assertTrue(bodies.isEmpty())
        ui.onNodeWithTag("usage_cancel").performClick(); assertTrue(bodies.isEmpty()); click("usage_review")
        ui.onNodeWithTag("usage_accept").performClick(); ui.waitUntil(30_000){bodies.size==1}
        assertEquals(0L,bodies.single().getLong("expectedRevision")); assertEquals("999999999.12345678",bodies.single().getString("dailyCostLimit"))
        ui.waitUntil(30_000){ui.onAllNodesWithTag("usage_pending").fetchSemanticsNodes().isEmpty()}
        scroll("usage_policy"); ui.onNodeWithTag("usage_policy").assertTextEquals("已开启 · 每日 20 次")
    }
    @Test fun restoresAmbiguousCommitWithoutReplayAndAdoptsCurrentServerState() {
        var current = ub(); var writes = 0
        val restore = StateRestorationTester(ui)
        restore.setContent { UsageScreen(1,{ method,path,_ ->
            if(method == "PUT") { writes++; current = ub(1,true,5); throw IOException("lost response") }
            else when { path.endsWith("/budget") -> current; path.contains("/records?") -> up(); else -> us(path) }
        },{}) }
        waitFor("usage_coverage"); scroll("usage_policy"); form("5"); click("usage_review"); ui.onNodeWithTag("usage_accept").performClick()
        waitFor("usage_pending"); restore.emulateSavedInstanceStateRestore(); waitFor("usage_coverage"); scroll("usage_reconcile")
        scroll("usage_retry"); ui.onNodeWithTag("usage_retry").assertIsNotEnabled(); assertEquals(1,writes)
        click("usage_adopt"); ui.waitForIdle(); assertEquals(1,writes); ui.onNodeWithTag("usage_pending").assertDoesNotExist()
    }
    @Test fun offlineAmbiguousOperationCanBeAbandonedLocallyWithoutUndoOrReplay() {
        var writes = 0; var offline = false; var closed = false
        ui.setContent { UsageScreen(1,{ method,path,_ ->
            if(method == "PUT") { writes++; offline = true; throw IOException("ambiguous") }
            if(offline) throw IOException("offline")
            when { path.endsWith("/budget") -> ub(); path.contains("/records?") -> up(); else -> us(path) }
        },{closed = true}) }
        waitFor("usage_coverage"); scroll("usage_policy"); form("3"); click("usage_review"); ui.onNodeWithTag("usage_accept").performClick()
        ui.waitUntil(30_000) { writes == 1 }; ui.waitForIdle(); click("usage_discard")
        ui.onNodeWithTag("usage_discard_accept").performClick(); ui.onNodeWithTag("usage_close").performClick()
        ui.waitForIdle(); assertTrue(closed); assertEquals(1,writes)
    }
    @Test fun retriesOnlyManuallyWhenServerStillHasTheOriginalRevision() {
        var writes = 0; var current = ub(); val bodies = mutableListOf<String>()
        ui.setContent { UsageScreen(1,{ method,path,body ->
            if(method == "PUT") { writes++; bodies += body.toString(); if(writes==1) throw IOException("before commit")
                current = ub(1,true,4); current }
            else when { path.endsWith("/budget") -> current; path.contains("/records?") -> up(); else -> us(path) }
        },{}) }
        waitFor("usage_coverage"); scroll("usage_policy"); form("4"); click("usage_review"); ui.onNodeWithTag("usage_accept").performClick(); waitFor("usage_pending")
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("usage_retry") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        assertEquals(1,writes); click("usage_retry"); ui.waitUntil(30_000){writes==2}; assertEquals(bodies[0],bodies[1])
    }
    @Test fun changedRevisionRequiresAdoptionAndNewConfirmation() {
        var current = ub(); var writes = 0; val revisions = mutableListOf<Long>()
        ui.setContent { UsageScreen(1,{ method,path,body ->
            if(method == "PUT") { writes++; revisions += body!!.getLong("expectedRevision")
                if(writes==1) { current = ub(1,true,9); throw AuthApiFailure(409,"MODEL_BUDGET_CHANGED") }
                current = ub(2,true,5); current }
            else when { path.endsWith("/budget") -> current; path.contains("/records?") -> up(); else -> us(path) }
        },{}) }
        waitFor("usage_coverage"); scroll("usage_policy"); form("5"); click("usage_review"); ui.onNodeWithTag("usage_accept").performClick(); waitFor("usage_pending")
        ui.waitUntil(30_000){ui.onAllNodes(hasTestTag("usage_adopt") and isEnabled()).fetchSemanticsNodes().isNotEmpty()}
        scroll("usage_retry"); ui.onNodeWithTag("usage_retry").assertIsNotEnabled(); click("usage_adopt")
        scroll("usage_calls"); ui.onNodeWithTag("usage_calls").performTextReplacement("5"); click("usage_review"); ui.onNodeWithTag("usage_accept").performClick()
        ui.waitUntil(30_000){writes==2}; assertEquals(listOf(0L,1L),revisions)
    }
    @Test fun unpricedCostAndOverrunRequireClearUserDecisions() {
        var current = ub(blocked=true); var writes = 0; var accepted: JSONObject? = null
        ui.setContent { UsageScreen(1,{ method,path,body ->
            if(method == "PUT") { writes++; accepted = body; current = ub(1,true,0); current }
            else when { path.endsWith("/budget") -> current; path.contains("/records?") -> up(); else -> us(path) }
        },{}) }
        waitFor("usage_coverage"); scroll("usage_policy"); form("0","1"); click("usage_review"); ui.onNodeWithTag("usage_accept").assertDoesNotExist(); assertEquals(0,writes)
        scroll("usage_cost"); ui.onNodeWithTag("usage_cost").performTextReplacement(""); click("usage_review"); ui.onNodeWithTag("usage_accept").assertDoesNotExist()
        click("usage_ack"); click("usage_review"); ui.onNodeWithTag("usage_accept").performClick(); ui.waitUntil(30_000){writes==1}
        assertTrue(accepted!!.getBoolean("acknowledgeOverrun")); assertTrue(accepted!!.isNull("dailyCostLimit")); assertEquals(0,accepted!!.getInt("dailyCallLimit"))
    }
    @Test fun separatesCurrenciesUnknownPricesAndUtcToBeijingRecords() {
        val current = ub().apply { getJSONObject("today").put("admitted",2).put("unpriced",1).put("currencies",2).put("currency","CNY").put("committed","10") }
        ui.setContent { UsageScreen(1,{ _,path,_ -> when {
            path.endsWith("/budget") -> current
            path.contains("/records?") -> up(ur())
            else -> us(path,JSONArray(listOf(ud("CNY",true),ud("USD",false))))
        } },{}) }
        waitFor("usage_coverage"); scroll("usage_mixed_currency"); ui.onNodeWithTag("usage_mixed_currency").assertTextContains("不合并金额",substring=true)
        scroll("usage_day_unpriced"); ui.onNodeWithTag("usage_day_unpriced").assertTextContains("金额未知",substring=true)
        scroll("usage_record_1"); ui.onNodeWithText("2026-12-22 00:00 北京时间").assertExists()
        ui.onNodeWithText("金额待核对，保留预留 CNY 0.13926401").assertExists()
    }
    @Test fun paginatesWithContiguousCursorAndKeepsOldDataOnOfflineRefresh() {
        val reads = mutableListOf<String>(); var offline = false
        ui.setContent { UsageScreen(1,{ _,path,_ ->
            if(offline) throw IOException("offline")
            when { path.endsWith("/budget") -> ub(); path.contains("/records?") -> { reads += path; if(path.contains("after=0&")) up(ur(1),next=1) else up(ur(2)) }; else -> us(path) }
        },{}) }
        waitFor("usage_coverage"); scroll("usage_policy"); click("usage_more"); scroll("usage_record_2"); assertTrue(reads.last().contains("after=1&"))
        offline = true; ui.onNodeWithTag("usage_refresh").performClick(); ui.waitForIdle(); scroll("usage_error")
        scroll("usage_review"); ui.onNodeWithTag("usage_review").assertIsNotEnabled(); scroll("usage_record_2"); ui.onNodeWithTag("usage_record_2").assertExists()
    }
    @Test fun darkSmallWidthLargeFontKeepsConfirmationActionsReachable() {
        var writes = 0
        ui.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density,1.5f)) {
                com.fragpicker.android.core.theme.FragmentsPickerTheme(com.fragpicker.android.core.theme.ThemeMode.DARK) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.width(320.dp)) {
                        UsageScreen(1,{ method,path,_ ->
                            if(method == "PUT") writes++
                            when { path.endsWith("/budget") -> ub(priced=true); path.contains("/records?") -> up(); else -> us(path) }
                        },{})
                    }
                }
            }
        }
        waitFor("usage_coverage"); scroll("usage_policy"); form("2","0.50000001"); click("usage_review")
        ui.onNodeWithTag("usage_accept").assertIsDisplayed(); ui.onNodeWithTag("usage_cancel").assertIsDisplayed().performClick(); assertEquals(0,writes)
    }
    @Test fun foregroundRefreshDoesNotReadOrWriteWhileLifecycleIsStopped() {
        class Owner: androidx.lifecycle.LifecycleOwner {
            val registry = androidx.lifecycle.LifecycleRegistry(this)
            override val lifecycle: androidx.lifecycle.Lifecycle get() = registry
        }
        val lifecycle = Owner(); var reads = 0; var writes = 0
        ui.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides lifecycle) {
                UsageScreen(1,{ method,path,_ ->
                    if(method == "GET") reads++ else writes++
                    when { path.endsWith("/budget") -> ub(); path.contains("/records?") -> up(); else -> us(path) }
                },{})
            }
        }
        ui.runOnIdle { lifecycle.registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        waitFor("usage_coverage"); scroll("usage_policy"); ui.runOnIdle { lifecycle.registry.currentState = androidx.lifecycle.Lifecycle.State.CREATED }
        val before = reads; ui.onNodeWithTag("usage_refresh").performClick(); ui.waitForIdle(); assertEquals(before,reads); assertEquals(0,writes)
        ui.runOnIdle { lifecycle.registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        ui.waitUntil(30_000) { reads > before }; assertEquals(0,writes)
        ui.runOnIdle { lifecycle.registry.currentState = androidx.lifecycle.Lifecycle.State.DESTROYED }
    }
    @Test fun accountSwitchCancelsOldMutationWithoutReplayOrOldData() {
        val owner = mutableStateOf(1L); var writes = 0; var cancelled = false
        ui.setContent { val id = owner.value; UsageScreen(id,{ method,path,_ ->
            if(method == "PUT") { writes++; try { awaitCancellation() } finally { cancelled = true } }
            else when { path.endsWith("/budget") -> ub(); path.contains("/records?") -> if(id==1L) up(ur()) else up(); else -> us(path) }
        },{}) }
        waitFor("usage_coverage"); scroll("usage_policy"); form("2"); click("usage_review"); ui.onNodeWithTag("usage_accept").performClick(); ui.waitUntil(30_000){writes==1}
        ui.runOnIdle { owner.value = 2 }; ui.waitUntil(30_000){cancelled}; scroll("usage_empty")
        ui.onNodeWithTag("usage_pending").assertDoesNotExist(); ui.onNodeWithTag("usage_record_1").assertDoesNotExist(); assertEquals(1,writes)
    }
    @org.junit.Test fun reviewGenerationPurposeHasExplicitChineseLabel(){org.junit.Assert.assertEquals("AI复习出题",com.fragpicker.android.feature.usage.purpose("REVIEW_GENERATE"))}
    @org.junit.Test fun feynmanPurposeHasExplicitChineseLabel(){org.junit.Assert.assertEquals("费曼复述反馈",com.fragpicker.android.feature.usage.purpose("FEYNMAN_FEEDBACK"))}
}
