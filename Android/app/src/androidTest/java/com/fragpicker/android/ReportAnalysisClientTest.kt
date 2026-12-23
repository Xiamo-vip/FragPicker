package com.fragpicker.android

import com.fragpicker.android.feature.report.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class ReportAnalysisClientTest {
    private fun rejects(block:()->Unit){assertTrue(runCatching(block).isFailure)}
    @Test fun exactQuoteAndImmutableFiveFieldConsent(){val v=AnalysisPreview.read(AnalysisFixtures.preview(),9);assertEquals("1.00000001",v.budget.quote.inputRate!!.toPlainString());val p=AnalysisPending.create(v);assertEquals(p,AnalysisPending.read(p.json()));assertEquals(setOf("reportId","expectedRevision","inputFingerprint","pricingFingerprint","confirmed"),p.confirmation().keys().asSequence().toSet());assertTrue(v.matches(p));assertFalse(v.matches(p.copy(revision=2)));assertFalse(p.toString().contains(p.key))}
    @Test fun rejectsCoercedOwnershipCalendarAndUnsupportedProtocol(){for(mut in listOf<(JSONObject)->Unit>({it.put("version","unknown")},{it.getJSONObject("report").put("reportId","9")},{it.getJSONObject("report").put("endExclusive","2024-01-09")},{it.put("confirmationRequired","true")},{it.put("inputFingerprint","x")},{it.getJSONObject("budget").getJSONObject("currentQuote").put("inputTokenCeiling",1.5)})){rejects{AnalysisPreview.read(AnalysisFixtures.preview().also(mut),9)}}}
    @Test fun staleAndDisabledCannotCreateConsent(){rejects{AnalysisPending.create(AnalysisPreview.read(AnalysisFixtures.preview("STALE"),9))};rejects{AnalysisPending.create(AnalysisPreview.read(AnalysisFixtures.preview(enabled=false),9))}}
    @Test fun budgetEnforcedWithoutClaimingUnknownPriceFree(){val j=AnalysisFixtures.preview();j.getJSONObject("budget").getJSONObject("policy").put("enabled",true).put("dailyCallLimit",0);val v=AnalysisPreview.read(j,9);assertTrue(v.budgetBlocked);rejects{AnalysisPending.create(v)}}
    @Test fun localReceiptRejectsExtrasCoercionAndMissingSession(){val p=AnalysisFixtures.pending();rejects{AnalysisPending.read(JSONObject(p.json()).put("userId",1).toString())};rejects{AnalysisPending.read(JSONObject(p.json()).put("report","9").toString())};rejects{p.copy(turn=4)};assertTrue(p.sameIntent(p.copy(session=3,turn=4)))}
    @Test fun snapshotBindsQuestionSessionTurnAndSingleRound(){val p=AnalysisFixtures.pending().copy(session=3,turn=4);assertTrue(AnalysisTurn.read(AnalysisFixtures.turn(),p).terminal);for(mut in listOf<(JSONObject)->Unit>({it.put("sessionId",5)},{it.put("turnId",5)},{it.put("question","other")},{it.put("modelRounds",2)},{it.put("answer","")},{it.put("completedAt","2023-01-01T00:00:00Z")})){rejects{AnalysisTurn.read(AnalysisFixtures.turn().also(mut),p)}}}
    @Test fun runningAndFailureNeverAdmitDraftAnswer(){val p=AnalysisFixtures.pending().copy(session=3,turn=4);assertFalse(AnalysisTurn.read(AnalysisFixtures.turn("RUNNING"),p).terminal);assertEquals("FAILED",AnalysisTurn.read(AnalysisFixtures.turn("FAILED"),p).state);rejects{AnalysisTurn.read(AnalysisFixtures.turn("FAILED").put("answer","draft"),p)}}
    @Test fun readonlyRecoveryAndTypedStreamKeepKeys()=runBlocking {val calls=mutableListOf<String>();var body:JSONObject?=null;val client=ReportAnalysisClient({m,path,_,key->calls+="$m $path $key";if(m=="POST")AnalysisFixtures.session() else if(path.contains("preview"))AnalysisFixtures.preview() else AnalysisFixtures.turn()},{s,k,b->assertEquals(3L,s);assertEquals(body!!.getString("key"),k);assertTrue(b.getJSONObject("report").getBoolean("confirmed"));emptyFlow()});val p=AnalysisPending.create(client.preview(9));body=JSONObject().put("key",p.key);val q=p.copy(session=client.session(p));client.stream(q);client.read(q.copy(turn=4));assertEquals(listOf("GET /api/v1/reports/9/interpretation-preview null","POST /api/v1/chat/sessions ${p.createKey}","GET /api/v1/chat/sessions/3/messages/4 null"),calls)}
}
