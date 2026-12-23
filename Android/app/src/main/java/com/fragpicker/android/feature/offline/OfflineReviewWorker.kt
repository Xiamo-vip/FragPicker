package com.fragpicker.android.feature.offline

import android.content.Context
import androidx.work.*
import com.fragpicker.android.BuildConfig
import com.fragpicker.android.FragPickerApplication
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal object OfflineReviewsScheduling {
    const val TAG="offline_review_sync"
    fun enqueue(context:Context,owner:Long,base:String){
        val l=OfflineLibrary(context,owner,base)
        if(l.binding()==null)return
        val input=workDataOf("owner" to owner,"base" to base,"epoch" to l.epoch)
        val constraint=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val once=OneTimeWorkRequestBuilder<OfflineReviewWorker>().setInputData(input).setConstraints(constraint).setBackoffCriteria(BackoffPolicy.EXPONENTIAL,10,TimeUnit.SECONDS).addTag(TAG).build()
        WorkManager.getInstance(context).enqueueUniqueWork("offline_review_once_${l.scope}_${l.epoch}",ExistingWorkPolicy.KEEP,once)
        val periodic=PeriodicWorkRequestBuilder<OfflineReviewWorker>(15,TimeUnit.MINUTES).setInputData(input).setConstraints(constraint).addTag(TAG).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("offline_review_periodic_${l.scope}_${l.epoch}",ExistingPeriodicWorkPolicy.KEEP,periodic)
    }
    fun clearAll(context:Context){WorkManager.getInstance(context).cancelAllWorkByTag(TAG)}
}
class OfflineReviewWorker(context:Context,parameters:WorkerParameters):CoroutineWorker(context,parameters){
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val owner=inputData.getLong("owner",0);val base=inputData.getString("base");val epoch=inputData.getString("epoch")
        if(owner<=0 || base!=BuildConfig.API_BASE_URL || epoch==null)return@withContext Result.failure()
        var library:OfflineLibrary?=null;var lock:Mutex?=null;var locked=false
        try{
            library=OfflineLibrary(applicationContext,owner,base,expectedEpoch=epoch)
            lock=locks.getOrPut(library.scope){Mutex()};locked=lock.tryLock();if(!locked)return@withContext Result.retry()
            val binding=library.binding()?:return@withContext Result.success()
            val auth=(applicationContext as FragPickerApplication).authRepository
            val user=auth.restore()?:throw AuthApiFailure(401,"SESSION_EXPIRED");offRequire(user.id==owner,"OFFLINE_SESSION_CHANGED");offRequire(user.serverInstanceId==binding.instanceId,"OFFLINE_INSTANCE_CHANGED")
            val api=JsonApi(auth,owner,base);val local=library
            val more=withTimeout(8*60*1000L){OfflineReviewSync(local,OfflineReviewHttp(api)::post,{block->auth.whileOwned(owner,block)}).run()}
            // This source feed is also instance-checked and never deletes unbound legacy packages.
            try{OfflineDownloadEngine(OfflineDownloads(applicationContext,owner,base),local,{m,p,b->api.request(m,p,b)},OfflineHttp(api)::transfer,{block->auth.whileOwned(owner,block)}).syncSources(binding.instanceId)}catch(e:CancellationException){throw e}catch(_:Exception){auth.whileOwned(owner){local.syncStatus(binding.instanceId,"OFFLINE_SOURCE_CHECK_PENDING")}}
            if(more)Result.retry() else Result.success()
        }catch(e:TimeoutCancellationException){Result.retry()}
        catch(e:CancellationException){throw e}
        catch(e:Exception){
            val code=when{e is AuthApiFailure && e.status==409->"SYNC_INSTANCE_CHANGED";e is AuthApiFailure && e.status in setOf(401,403)->"OFFLINE_LOGIN_REQUIRED";e is AuthApiFailure->"OFFLINE_HTTP_${e.status}";e is OfflineFailure->e.code;else->"OFFLINE_NETWORK_FAILED"}
            val retry=e is java.io.IOException && (e !is AuthApiFailure || e.status==429 || e.status>=500)
            runCatching{val l=library?:return@runCatching;val b=l.binding()?:return@runCatching;val auth=(applicationContext as FragPickerApplication).authRepository;auth.whileOwned(owner){if(code in setOf("SYNC_INSTANCE_CHANGED","OFFLINE_INSTANCE_CHANGED"))l.blockInstance(b.instanceId,code);l.syncStatus(b.instanceId,code)}}
            if(retry && runAttemptCount<8)Result.retry() else Result.failure()
        }finally{if(locked)lock?.unlock()}
    }
    companion object{private val locks=ConcurrentHashMap<String,Mutex>()}
}
