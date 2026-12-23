package com.fragpicker.android.feature.offline

import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.auth.AuthApiFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal typealias OfflineReviewCall=suspend(String,JSONObject,String)->JSONObject
internal class OfflineReviewHttp(private val api:JsonApi){
    suspend fun post(path:String,body:JSONObject,instance:String):JSONObject {
        offInstance(instance);offRequire(path in setOf("/api/v1/sync/reviews","/api/v1/sync/reviews/state","/api/v1/sync/reviews/receipts"),"OFFLINE_SYNC_INVALID")
        return api.auth.authorized(api.userId){token->suspendCancellableCoroutine{continuation->
            val c=api.connection(path,token);c.requestMethod="POST";c.doOutput=true;c.setRequestProperty("X-FragPicker-Instance",instance);c.setRequestProperty("Content-Type","application/json; charset=utf-8");continuation.invokeOnCancellation{c.disconnect()}
            Dispatchers.IO.asExecutor().execute{try{if(!continuation.isActive)return@execute;c.outputStream.use{it.write(body.toString().toByteArray(Charsets.UTF_8))};val status=c.responseCode
                if(status !in 200..299)throw AuthApiFailure(status,if(status==409)"SYNC_INSTANCE_CHANGED" else "OFFLINE_HTTP_$status")
                val out=ByteArrayOutputStream();c.inputStream.use{input->val b=ByteArray(8192);while(true){val n=input.read(b);if(n<0)break;offRequire(out.size()+n<=1048576,"OFFLINE_SYNC_INVALID");out.write(b,0,n)}}
                val j=OfflineJson.read(out.toByteArray(),1048576);if(continuation.isActive)continuation.resume(j)
            }catch(e:Exception){if(continuation.isActive)continuation.resumeWithException(e)}finally{c.disconnect()}}
        }}
    }
}
