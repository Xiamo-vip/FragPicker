package com.fragpicker.android.feature.offline

import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.auth.AuthApiFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Exact strong-ETag HTTP suffix transfer; byte sinks are lease-fenced by the journal. */
internal class OfflineHttp(private val api:JsonApi){
    suspend fun transfer(path:String,sha:String,size:Long,mime:String,start:Long,sink:(ByteArray,Int)->Unit){
        offSha(sha);offRequire(size in 1..16L*1024*1024 && start in 0 until size)
        api.auth.authorized(api.userId){bearer->suspendCancellableCoroutine<Unit>{continuation->
            val c=api.connection(path,bearer);c.useCaches=false;c.setRequestProperty("If-Match","\"$sha\"");if(start>0)c.setRequestProperty("Range","bytes=$start-")
            continuation.invokeOnCancellation{c.disconnect()}
            Dispatchers.IO.asExecutor().execute{
                try{
                    if(!continuation.isActive)return@execute
                    val status=c.responseCode
                    if(status==401 || status==403)throw AuthApiFailure(status,"SESSION_EXPIRED")
                    if(status !in setOf(200,206))throw AuthApiFailure(status,"OFFLINE_HTTP_$status")
                    validateHeaders(start,size,sha,mime,status,c.getHeaderField("ETag"),c.contentType,c.getHeaderFieldLong("Content-Length",-1),c.getHeaderField("Content-Range"))
                    var received=0L;val buffer=ByteArray(32768)
                    c.inputStream.use{input->while(true){if(!continuation.isActive)throw kotlinx.coroutines.CancellationException();val n=input.read(buffer);if(n<0)break;if(n==0)continue;received+=n;offRequire(received<=size-start,"OFFLINE_RESOURCE_CORRUPT");sink(buffer,n)}}
                    offRequire(received==size-start,"OFFLINE_RESOURCE_CORRUPT");if(continuation.isActive)continuation.resume(Unit)
                }catch(e:Exception){if(continuation.isActive)continuation.resumeWithException(e)}finally{c.disconnect()}
            }
        }}
    }
    companion object {
        fun validateHeaders(start:Long,size:Long,sha:String,mime:String,status:Int,etag:String?,type:String?,length:Long,range:String?){
            if(start>0 && status==200)throw OfflineFailure("OFFLINE_RANGE_RESET")
            offRequire((start==0L && status==200 || start>0 && status==206) && etag=="\"$sha\"","OFFLINE_TRANSFER_CHANGED")
            offRequire(type?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)==mime,"OFFLINE_TRANSFER_CHANGED")
            if(start>0)offRequire(range=="bytes $start-${size-1}/$size","OFFLINE_TRANSFER_CHANGED")
            offRequire(length==-1L || length==size-start,"OFFLINE_TRANSFER_CHANGED")
        }
    }

}
