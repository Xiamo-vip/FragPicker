package com.fragpicker.android.feature.offline

import android.content.Context
import androidx.work.*
import com.fragpicker.android.BuildConfig
import com.fragpicker.android.FragPickerApplication
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.auth.AuthApiFailure
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

internal object OfflineScheduling {
    fun enqueue(context:Context,store:OfflineDownloads,t:OfflineDownload){
        if(!t.active)return
        val data=workDataOf("owner" to store.owner,"base" to store.base,"epoch" to store.epoch,"nonce" to t.nonce,"generation" to t.generation)
        val request=OneTimeWorkRequestBuilder<OfflineDownloadWorker>().setInputData(data).setConstraints(Constraints.Builder().setRequiredNetworkType(if(t.wifi)NetworkType.UNMETERED else NetworkType.CONNECTED).build()).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,10,TimeUnit.SECONDS).addTag(OfflineDownloads.TAG).addTag("offline_scope_${store.scope}").build()
        WorkManager.getInstance(context).enqueueUniqueWork(name(store,t),ExistingWorkPolicy.KEEP,request)
    }
    fun name(s:OfflineDownloads,t:OfflineDownload)="offline_${s.scope}_${t.nonce}_${t.generation}"
    fun cancel(context:Context,s:OfflineDownloads,t:OfflineDownload){WorkManager.getInstance(context).cancelUniqueWork(name(s,t))}
}
class OfflineDownloadWorker(context:Context,parameters:WorkerParameters):CoroutineWorker(context,parameters){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        var store:OfflineDownloads?=null;var lease:OfflineTransferLease?=null
        try{
            val owner=inputData.getLong("owner",0);val base=inputData.getString("base")?:return@withContext Result.failure();offRequire(base==BuildConfig.API_BASE_URL,"OFFLINE_PROFILE_INVALID")
            val epoch=inputData.getString("epoch")?:return@withContext Result.failure();val nonce=inputData.getString("nonce")?:return@withContext Result.failure();val generation=inputData.getString("generation")?:return@withContext Result.failure()
            store=OfflineDownloads(applicationContext,owner,base,epoch);lease=store.claim(nonce,generation)?:return@withContext Result.success()
            val auth=(applicationContext as FragPickerApplication).authRepository
            val user=auth.restore()?:throw AuthApiFailure(401,"SESSION_EXPIRED");offRequire(user.id==owner,"OFFLINE_SESSION_CHANGED")
            val api=JsonApi(auth,owner,base);val local=store;val owned=lease
            val engine=OfflineDownloadEngine(local,OfflineLibrary(applicationContext,owner,base),{m,p,b->api.request(m,p,b)},OfflineHttp(api)::transfer,{block->auth.whileOwned(owner,block)})
            if(engine.run(owned)){runCatching{OfflineReviewsScheduling.enqueue(applicationContext,owner,base)};Result.success()} else if(runAttemptCount<8)Result.retry() else {local.update(owned){it.copy(state="FAILED",error="OFFLINE_PREPARATION_TIMEOUT")};Result.failure()}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            val retry=(e is java.io.IOException || e is AuthApiFailure && (e.status==429 || e.status>=500) || e is OfflineFailure && e.code in setOf("OFFLINE_CURSOR_CHANGED","OFFLINE_SYNC_MORE")) && runAttemptCount<5
            val code=when(e){is AuthApiFailure->if(e.status in setOf(401,403))"OFFLINE_LOGIN_REQUIRED" else "OFFLINE_HTTP_${e.status}";is OfflineFailure->e.code;else->"OFFLINE_NETWORK_FAILED"}
            if(store!=null && lease!=null)runCatching{store.update(lease){it.copy(state=if(retry)"QUEUED" else "FAILED",error=if(retry)"OFFLINE_RETRY_WAIT" else code.take(96))}}
            if(retry)Result.retry() else Result.failure()
        }finally{if(store!=null && lease!=null)store.release(lease)}
    }
}
