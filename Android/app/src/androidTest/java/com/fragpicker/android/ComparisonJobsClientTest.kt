package com.fragpicker.android

import com.fragpicker.android.core.auth.*
import com.fragpicker.android.core.network.*
import com.fragpicker.android.feature.claims.*
import com.fragpicker.android.feature.usage.purpose
import kotlinx.coroutines.*
import org.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

internal val CVIDEOS=listOf(7L,8L)
internal const val CQUOTE="小表可以顺序扫描，例如十行数据。"
internal fun ci():JSONObject {
    fun source(id: Long,video: Long)=JSONObject().put("claimId",id).put("videoId",video).put("revision",1).put("sourceHash","a".repeat(64))
        .put("startMs",100).put("endMs",2000).put("title","视频$video").put("author","作者$video")
        .put("content",JSONObject().put("topic","检索策略").put("conclusion","可以顺序扫描").put("conditions",JSONArray(listOf("小表"))).put("examples",JSONArray(listOf("例如十行数据")))
            .put("sourceKind","TRANSCRIPT").put("sourceOrdinal",0).put("quote",CQUOTE))
    return JSONObject().put("videoIds",JSONArray(CVIDEOS)).put("claims",JSONArray(listOf(source(11,7),source(12,8))))
}
internal fun cb():JSONObject=JSONObject("""{"policy":{"enabled":false,"dailyCallLimit":0,"dailyCostLimit":null,"currency":"CNY","pricingFingerprint":"${"b".repeat(64)}","blocked":false,"revision":0},"currentQuote":{"model":"fixture-only","providerEnabled":true,"currency":"CNY","inputPerMillion":"1.00000001","outputPerMillion":"2","perRequestReserve":"0.13926401","fingerprint":"${"b".repeat(64)}","priced":true,"inputTokenCeiling":131072,"outputTokenCeiling":4096},"today":{"admitted":0,"unpriced":0,"committed":"0","currencies":0,"currency":null},"businessDate":"2026-12-22","coveredPurposes":["ENRICHMENT","DIGEST","CHAT","CLAIM_COMPARE"]}""")
internal fun cpv(enabled: Boolean=true,input: JSONObject=ci()):JSONObject {
    val missing=CVIDEOS.filter { v -> input.getJSONArray("claims").objects().none { it.getLong("videoId") == v } }
    return JSONObject().put("input",input).put("unavailableVideoIds",JSONArray(missing)).put("inputFingerprint","c".repeat(64)).put("budget",cb())
        .put("enabled",enabled).put("canSubmit",enabled && missing.isEmpty()).put("notExhaustive",true).put("maxModelCalls",1)
}
internal fun ct(id: Long=1,state: String="PENDING",call: String="NOT_STARTED",revision: Long=1,error: String?=null):JSONObject = JSONObject()
    .put("id",id).put("fragmentIds",JSONArray(CVIDEOS)).put("state",state).put("callState",call).put("revision",revision).put("errorCode",error ?: JSONObject.NULL)
    .put("usageId",if(call == "NOT_STARTED") JSONObject.NULL else 3).put("model",if(call == "NOT_STARTED") JSONObject.NULL else "fixture-only")
    .put("algorithmVersion","SELECTED_CLAIMS_V1").put("chargesMayHaveOccurred",call != "NOT_STARTED").put("enabled",true)
    .put("dueAt","2026-12-22T01:00:00").put("leaseExpiresAt",JSONObject.NULL).put("createdAt","2026-12-22T01:00:00").put("updatedAt","2026-12-22T01:00:00")
internal fun cd(task: JSONObject=ct(),stale: Boolean=false):JSONObject {
    val report=if(task.getString("state") != "SUCCEEDED") JSONObject.NULL else JSONObject().put("notExhaustive",true)
        .put("assessments",JSONArray(listOf(JSONObject().put("claimA",11).put("claimB",12).put("kind","COMPLEMENTARY").put("explanation","仅为模型候选").put("quoteA",CQUOTE).put("quoteB",CQUOTE))))
        .put("relations",JSONArray(listOf(JSONObject().put("id",21).put("disposition","RETAINED_USER_CHOICE"))))
    return JSONObject().put("task",task).put("input",ci()).put("inputStatus",if(stale) "STALE" else "CURRENT").put("report",report)
}
internal fun cpage(vararg tasks: JSONObject,next: Long?=null)=JSONObject().put("items",JSONArray(tasks.toList())).put("nextAfter",next ?: JSONObject.NULL)
private fun reject(block: ()->Unit)=assertTrue(runCatching(block).isFailure)

class ComparisonJobsClientTest {
    @Test fun previewValidatesScopeAndExactMoneyWithoutImplyingBudgetAdmission(){
        val j=cpv();j.getJSONObject("budget").getJSONObject("policy").put("enabled",true).put("dailyCallLimit",0)
        val p=ComparisonPreview.read(j,CVIDEOS);assertTrue(p.canSubmit);assertEquals("1.00000001",p.budget.quote.inputRate!!.toPlainString());assertEquals("主动观点比较",purpose("CLAIM_COMPARE"))
        reject { ComparisonPreview.read(j,listOf(7L,9L)) };reject { ComparisonPreview.read(j.put("maxModelCalls",1.5),CVIDEOS) }
    }
    @Test fun rejectsMissingEvidenceBeingPresentedAsReady(){
        val input=ci();input.getJSONArray("claims").remove(1);val p=ComparisonPreview.read(cpv(input=input),CVIDEOS);assertFalse(p.canSubmit);assertEquals(listOf(8L),p.unavailable)
        reject { ComparisonPreview.read(cpv(input=input).put("canSubmit",true),CVIDEOS) };reject { ComparisonCommand.confirmed(1,p) }
    }
    @Test fun rejectsFalseCompletenessDuplicatesForeignSourcesAndCoercedIds(){
        reject { ComparisonPreview.read(cpv().put("notExhaustive",false),CVIDEOS) }
        for(mode in listOf("duplicate","foreign","fraction","time","hash")){
            val i=ci();val a=i.getJSONArray("claims");when(mode){"duplicate"->a.put(a.getJSONObject(0));"foreign"->a.getJSONObject(0).put("videoId",99);"fraction"->a.getJSONObject(0).put("claimId",1.5);"time"->a.getJSONObject(0).put("endMs",50);"hash"->a.getJSONObject(0).put("sourceHash","wrong")}
            reject { ComparisonInput.read(i) }
        }
        reject { selectedVideos(listOf(7,7)) };reject { selectedVideos(listOf(8,7)) };reject { selectedVideos(listOf(7)) }
        reject { ComparisonTask.read(ct().put("chargesMayHaveOccurred","false")) }
    }
    @Test fun preservesLargeIntegralIdsAndUnknownChargeState(){
        val id=9007199254740993L;assertEquals(id,ComparisonTask.read(ct(id)).id)
        val t=ComparisonTask.read(ct(state="UNKNOWN",call="STARTED"));assertTrue(t.charged);assertFalse(t.resumable);assertFalse(t.active)
        reject { ComparisonTask.read(ct(state="UNKNOWN")) };reject { ComparisonTask.read(ct().put("id",1.5)) }
    }
    @Test fun blankAuthorIsAnUnknownAuthorNotAnInvalidServerSnapshot(){
        val i=ci();i.getJSONArray("claims").getJSONObject(0).put("author","")
        assertNull(ComparisonInput.read(i).sources.first().author)
    }
    @Test fun resultKeepsHumanCanonicalChoiceSeparateAndRejectsForgedQuotes(){
        val j=cd(ct(state="SUCCEEDED",call="RESPONSE_SAVED"));val d=ComparisonDetail.read(j,1)
        assertEquals("RETAINED_USER_CHOICE",d.report!!.single().disposition);assertEquals("COMPLEMENTARY",d.report!!.single().kind)
        j.getJSONObject("report").getJSONArray("assessments").getJSONObject(0).put("quoteA","模型编造")
        reject { ComparisonDetail.read(j,1) };reject { ComparisonDetail.read(cd(),2) }
    }
    @Test fun emptySuccessfulReportIsNotACompleteNoConflictClaim(){
        val j=cd(ct(state="SUCCEEDED",call="RESPONSE_SAVED"));val r=j.getJSONObject("report");r.put("assessments",JSONArray()).put("relations",JSONArray())
        assertTrue(ComparisonDetail.read(j,1).report!!.isEmpty());r.put("notExhaustive",false);reject { ComparisonDetail.read(j,1) }
        reject { ComparisonDetail.read(cd().put("report",JSONObject()),1) }
    }
    @Test fun rejectsDuplicateTaskPageAndInvalidCursors(){
        assertEquals(1L,ComparisonPage.read(cpage(ct(),next=1),0).next)
        reject { ComparisonPage.read(cpage(ct(),ct()),0) };reject { ComparisonPage.read(cpage(ct(),next=2),0) };reject { ComparisonPage.read(cpage(ct()),1) }
    }
    @Test fun confirmedCommandPersistsNoEvidenceOrCredentialsAndCannotChangeOwner(){
        val c=ComparisonCommand.confirmed(1,ComparisonPreview.read(cpv(),CVIDEOS));assertEquals(c,ComparisonCommand.read(c.saved()))
        assertFalse(c.saved().contains(CQUOTE));assertFalse(c.toString().contains(c.key));assertFalse(c.body().has("owner"));assertFalse(c.body().has("userId"))
        reject { ComparisonCommand.read(JSONObject(c.saved()).put("confirmed",false).toString()) }
    }
    @Test fun readingAndPreviewingNeverCreateJobs()=runBlocking {
        var writes=0;var saved: String?=null
        val state=ComparisonJobState(1,{method,path,_,_->if(path.endsWith("preview")) cpv() else {if(method != "GET")writes++;if(path.contains("?")) cpage(ct()) else cd()}},{saved},{saved=it})
        state.load();state.preview(CVIDEOS);state.open(1);state.poll();assertEquals(0,writes);assertNull(saved);assertNotNull(state.confirmation())
        state.paused();assertNull(state.confirmation());assertFalse(state.detailFresh)
    }
    @Test fun disabledPreviewCannotBecomeAWrite()=runBlocking {
        var saved: String?=null;var calls=0;val s=ComparisonJobState(1,{_,_,_,_->calls++;cpv(false)},{saved},{saved=it})
        s.preview(CVIDEOS);assertNull(s.confirmation());assertEquals(1,calls);assertNull(saved)
    }
    @Test fun submitStoresOriginalKeyBeforeIoAndConfirmsReceiptBeforeDetailFailure()=runBlocking {
        var saved: String?=null;var writes=0
        val s=ComparisonJobState(1,{method,path,body,key->when {path.endsWith("preview")->cpv();method=="POST"->{writes++;val c=ComparisonCommand.read(saved!!);assertEquals(c.key,key);assertEquals(c.body().toString(),body.toString());ct()};else->throw IOException("detail read offline")}},{saved},{saved=it})
        s.preview(CVIDEOS);s.submit(s.confirmation()!!);assertNull(saved);assertEquals(1,writes);assertNotNull(s.error);assertEquals(1L,s.lastReceipt!!.id);assertNull(s.selected)
    }
    @Test fun uncertainCreateRestoresWithoutAutomaticWriteThenExplicitlyReusesSameKey()=runBlocking {
        var saved: String?=null;val keys=mutableListOf<String?>();var failed=true
        val request: suspend (String,String,JSONObject?,String?)->JSONObject={method,path,_,key->when {path.endsWith("preview")->cpv();method=="POST"->{keys+=key;if(failed)throw IOException("lost response");ct()};path.contains("?")->cpage(ct());else->cd()}}
        var s=ComparisonJobState(1,request,{saved},{saved=it});s.preview(CVIDEOS);val command=s.confirmation()!!;s.submit(command);assertNotNull(saved)
        s=ComparisonJobState(1,request,{saved},{saved=it});s.load();s.open(1);assertEquals(1,keys.size);assertNull(s.confirmation())
        failed=false;s.submit(s.pendingCreate!!,true);assertNull(saved);assertEquals(listOf(command.key,command.key),keys)
    }
    @Test fun invalidSuccessResponseRetainsUncertainCreateInsteadOfMakingNewKey()=runBlocking {
        var saved: String?=null;val s=ComparisonJobState(1,{_,path,_,_->if(path.endsWith("preview"))cpv() else ct().put("fragmentIds",JSONArray(listOf(7,99)))},{saved},{saved=it})
        s.preview(CVIDEOS);val c=s.confirmation()!!;s.submit(c);assertEquals(c,s.pendingCreate);assertFalse(s.writing)
    }
    @Test fun foreignOrCorruptedPendingCannotBeRetried()=runBlocking {
        var saved: String?=ComparisonCommand.confirmed(2,ComparisonPreview.read(cpv(),CVIDEOS)).saved();var calls=0
        val s=ComparisonJobState(1,{_,_,_,_->calls++;ct()},{saved},{saved=it});assertNull(s.pendingCreate);assertTrue(s.unresolved);s.preview(CVIDEOS);assertEquals(0,calls)
        saved="corrupt";assertNull(s.pendingCreate);assertNull(s.pendingControl);s.abandon();assertNull(saved)
    }
    @Test fun cancellationDuringCreateKeepsRecoveryAndPausingNeverCancelsServer()=runBlocking {
        var saved: String?=null;val entered=CompletableDeferred<Unit>();var posts=0
        val s=ComparisonJobState(1,{method,path,_,_->if(path.endsWith("preview"))cpv() else {assertEquals("POST",method);posts++;entered.complete(Unit);awaitCancellation()}},{saved},{saved=it})
        s.preview(CVIDEOS);val c=s.confirmation()!!;val job=launch { s.submit(c) };entered.await();job.cancelAndJoin();assertNotNull(saved);assertFalse(s.writing);s.paused();assertEquals(1,posts)
    }
    @Test fun oldPreviewConfirmationIsRejectedLocallyAfterSelectionInvalidation()=runBlocking {
        var saved: String?=null;var calls=0;val s=ComparisonJobState(1,{_,_,_,_->calls++;cpv()},{saved},{saved=it})
        s.preview(CVIDEOS);val c=s.confirmation()!!;s.invalidatePreview();s.submit(c);assertEquals(1,calls);assertNull(saved);assertNotNull(s.error)
    }
    @Test fun controlsNeedFreshVersionAndUnknownCannotResume()=runBlocking {
        var saved: String?=null;var row=ct(state="UNKNOWN",call="STARTED");var posts=0
        val s=ComparisonJobState(1,{method,_,_,_->if(method=="POST")posts++;cd(row)},{saved},{saved=it});s.open(1);assertNull(s.control("resume","b".repeat(64)))
        val cancel=s.control("cancel")!!;s.paused();s.change(cancel);assertEquals(0,posts);assertNull(saved)
        row=ct(state="RUNNING",call="STARTED",revision=3);s.open(1);s.change(cancel);assertEquals(0,posts)
    }
    @Test fun unstartedResumeRequiresFreshMatchingQuoteAndStaleEvidenceCannotResume()=runBlocking {
        var saved: String?=null;var stale=false
        val s=ComparisonJobState(1,{_,path,_,_->if(path.endsWith("preview"))cpv() else cd(ct(state="BUDGET_WAIT"),stale)},{saved},{saved=it})
        s.open(1);assertNull(s.control("resume","b".repeat(64)));s.preview(CVIDEOS)
        assertNull(s.control("resume","a".repeat(64)));assertNotNull(s.control("resume","b".repeat(64)))
        stale=true;s.open(1);assertNull(s.control("resume","b".repeat(64)));assertNotNull(s.control("cancel"))
    }
    @Test fun uncertainCancelReconcilesByGetAndNeverAutomaticallyReposts()=runBlocking {
        var saved: String?=null;var row=ct();var posts=0
        val s=ComparisonJobState(1,{method,_,_,_->if(method=="POST"){posts++;row=ct(state="CANCELLED",revision=2);throw IOException("ack lost")};cd(row)},{saved},{saved=it})
        s.open(1);s.change(s.control("cancel")!!);assertNotNull(saved);s.reconcileControl();assertNull(saved);assertEquals(1,posts);assertEquals("CANCELLED",s.selected!!.task.state)
    }
    @Test fun uncertainResumeNeverReplaysAfterServerHasProgressedOrFailedAgain()=runBlocking {
        var saved: String?=null;var row=ct(state="FAILED",call="RESPONSE_SAVED",error="COMPARISON_PERSISTENCE_FAILED");var posts=0
        val s=ComparisonJobState(1,{method,_,_,_->if(method=="POST"){posts++;row=ct(state="FAILED",call="RESPONSE_SAVED",revision=5,error="COMPARISON_PERSISTENCE_FAILED");throw IOException("ack lost")};cd(row)},{saved},{saved=it})
        s.open(1);s.change(s.control("resume","b".repeat(64))!!);assertNotNull(saved);s.reconcileControl();assertNull(saved);assertEquals(1,posts)
    }
    @Test fun controlWithUnchangedRevisionStaysUnresolvedAndDeletionClearsOnlyThatControl()=runBlocking {
        var saved: String?=ComparisonControl(1,1,1,"cancel",null).saved();var deleted=false
        val s=ComparisonJobState(1,{_,_,_,_->if(deleted)throw AuthApiFailure(404,"NOT_FOUND");cd()},{saved},{saved=it})
        s.reconcileControl();assertNotNull(saved);assertNull(s.control("cancel"));deleted=true;s.reconcileControl();assertNull(saved);assertNull(s.selected)
    }
    @Test fun accountFailureClearsVisibleEvidenceButRetainsUncertainRequestForOwnerOnly()=runBlocking {
        var saved: String?=null;var fail=false;val s=ComparisonJobState(1,{_,path,_,_->if(fail)throw AuthApiFailure(401,"EXPIRED");if(path.endsWith("preview"))cpv() else cd()},{saved},{saved=it})
        s.preview(CVIDEOS);s.open(1);fail=true;s.submit(s.confirmation()!!);assertNull(s.preview);assertNull(s.selected);assertNotNull(saved);assertFalse(s.detailFresh)
    }
    @Test fun realAndroidHttpTransportPreservesExactQuoteAndSameKeyAcrossAuthRefresh()=runBlocking {
        val socket=java.net.ServerSocket(0,10,java.net.InetAddress.getByName("127.0.0.1"))
        val keys=java.util.Collections.synchronizedList(mutableListOf<String?>());val bodies=java.util.Collections.synchronizedList(mutableListOf<String>())
        val errors=java.util.Collections.synchronizedList(mutableListOf<Throwable>());val requests=java.util.concurrent.atomic.AtomicInteger()
        val base="http://127.0.0.1:${socket.localPort}"
        val thread=Thread {
            try { while(!socket.isClosed) socket.accept().use { client ->
                client.soTimeout=10000;val input=client.getInputStream()
                fun line():String { val b=java.io.ByteArrayOutputStream();while(true){val c=input.read();if(c<0 || c==10)break;if(c!=13)b.write(c)};return b.toString("UTF-8") }
                val path=line().split(' ')[1];val headers=mutableMapOf<String,String>()
                while(true){val h=line();if(h.isEmpty())break;headers[h.substringBefore(':').lowercase()]=h.substringAfter(':').trim()}
                val bytes=ByteArray(headers["content-length"]?.toInt() ?: 0);var offset=0
                while(offset<bytes.size){val n=input.read(bytes,offset,bytes.size-offset);check(n>0);offset+=n}
                val body=String(bytes,Charsets.UTF_8);requests.incrementAndGet()
                val user=JSONObject().put("id",1).put("username","fixture").put("businessZone","Asia/Shanghai")
                var status=200
                val response=when(path){
                    "/api/v1/auth/login","/api/v1/auth/refresh" -> JSONObject().put("user",user).put("tokenType","Bearer").put("accessToken",if(path.endsWith("refresh")) "fresh" else "old").put("refreshToken","fixture-refresh").toString()
                    "/api/v1/users/me" -> user.toString()
                    "/api/v1/auth/logout" -> "{}"
                    "/api/v1/claims/compare/preview" -> cpv().toString().replace("\"1.00000001\"","1.00000001").replace("\"0.13926401\"","0.13926401")
                    COMPARE_JOBS -> { keys+=headers["idempotency-key"];bodies+=body
                        if(keys.size==1){status=401;"{\"code\":\"ACCESS_EXPIRED\"}"}else ct().toString() }
                    else -> error("Unexpected path $path")
                }
                val out=response.toByteArray(Charsets.UTF_8);val head="HTTP/1.1 $status Fixture\r\nContent-Type: application/json\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n"
                client.getOutputStream().apply { write(head.toByteArray(Charsets.US_ASCII));write(out);flush() }
            } } catch(e: Exception){ if(!socket.isClosed)errors+=e }
        }.apply { isDaemon=true;start() }
        val context=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val isolated=object:android.content.ContextWrapper(context){
            val suffix=java.util.UUID.randomUUID().toString()
            override fun getApplicationContext():android.content.Context=this
            override fun getSharedPreferences(name:String,mode:Int)=super.getSharedPreferences("$name-compare-$suffix",mode)
        }
        val auth=AuthRepository(AuthApi(base),SessionVault(isolated))
        try {
            auth.login("fixture","fixture-password");val api=ComparisonJobsApi(JsonApi(auth,1,base))
            val p=ComparisonPreview.read(api.request("POST","/api/v1/claims/compare/preview",JSONObject().put("fragmentIds",JSONArray(CVIDEOS)),null),CVIDEOS)
            assertEquals("1.00000001",p.budget.quote.inputRate!!.toPlainString());assertEquals("0.13926401",p.budget.quote.reserve!!.toPlainString())
            val c=ComparisonCommand.confirmed(1,p);val task=ComparisonTask.read(api.request("POST",COMPARE_JOBS,c.body(),c.key))
            assertEquals(1L,task.id);assertEquals(listOf(c.key,c.key),keys.toList());assertEquals(bodies[0],bodies[1]);assertFalse(bodies[0].contains("userId"));assertTrue(requests.get()>=7)
            assertTrue(errors.isEmpty())
        } finally { auth.logout();socket.close();thread.join(10000) }
        assertFalse(thread.isAlive)
    }
}
