package com.fragpicker.android.feature.export

import android.content.*
import android.net.Uri
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.network.JsonApi
import kotlinx.coroutines.*
import java.io.*
import java.net.HttpURLConnection
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import org.json.JSONObject

internal data class ExportProgress(val phase:String,val done:Long=0,val total:Long=0)
internal fun exportDigest(input:InputStream,expected:ExportMeta,check:()->Unit={}):String {
    val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(32768);var total=0L
    while(true){check();val n=input.read(buffer);if(n<0)break;total+=n;require(total<=expected.size!! && total<=EXPORT_MAX_BYTES){"Export length changed"};digest.update(buffer,0,n)}
    require(total==expected.size){"Export length changed"};return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
}
/** Streaming, bounded transport; only authenticated GET is retried by the existing auth repository. */
internal suspend fun downloadExport(connection:HttpURLConnection,file:File,meta:ExportMeta,guard:()->Unit,progress:(ExportProgress)->Unit)=suspendCancellableCoroutine<Unit>{ c->
    c.invokeOnCancellation{connection.disconnect()}
    Dispatchers.IO.asExecutor().execute{
        try{
            guard();require(meta.downloadable && meta.size!!<=EXPORT_MAX_BYTES);if(!c.isActive)return@execute
            connection.requestMethod="GET";connection.instanceFollowRedirects=false;connection.setRequestProperty("Accept",if(meta.mime=="application/json")meta.mime else "${meta.mime}, application/json");connection.setRequestProperty("Accept-Encoding","identity")
            val status=connection.responseCode
            if(status!=200){val text=runCatching{connection.errorStream?.use{val out=ByteArrayOutputStream();val buffer=ByteArray(1024);while(out.size()<8192){val n=it.read(buffer,0,minOf(buffer.size,8192-out.size()));if(n<0)break;out.write(buffer,0,n)};out.toString("UTF-8")}.orEmpty()}.getOrDefault("");throw AuthApiFailure(status,runCatching{JSONObject(text).getString("code")}.getOrDefault("HTTP_ERROR"))}
            require(connection.contentType?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)==meta.mime){"Unexpected export type"}
            require(connection.contentEncoding==null || connection.contentEncoding.equals("identity",true));val length=connection.getHeaderField("Content-Length")?.toLongOrNull();require(length==null || length==meta.size)
            val digest=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(32768);var total=0L;var shown=0L;val deadline=System.nanoTime()+180_000_000_000L
            connection.inputStream.use{input->FileOutputStream(file,false).use{out->
                while(true){if(!c.isActive)throw CancellationException();guard();if(System.nanoTime()>deadline)throw IOException("Export deadline exceeded");val n=input.read(buffer);if(n<0)break;total+=n;require(total<=meta.size!! && total<=EXPORT_MAX_BYTES);digest.update(buffer,0,n);out.write(buffer,0,n);if(total-shown>=262144 || total==meta.size){progress(ExportProgress("正在下载并校验",total,meta.size));shown=total}}
                out.fd.sync()
            }}
            require(total==meta.size && digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==meta.sha){"Export integrity mismatch"};guard();connection.disconnect();if(c.isActive)c.resume(Unit)
        }catch(e:Exception){connection.disconnect();if(c.isActive)c.resumeWithException(e)}finally{connection.disconnect()}
    }
}
/** Both metadata and binary failures invalidate published cache; network interruption never substitutes it. */
internal suspend fun currentExport(expected:ExportMeta,load:suspend()->ExportMeta,invalidate:suspend()->Unit):ExportMeta {
    try{val fresh=load();require(expected.sameFile(fresh) && fresh.expires!!>java.time.Instant.now());return fresh}
    catch(e:CancellationException){throw e}
    catch(e:Exception){if(e is IllegalArgumentException || e is AuthApiFailure && e.status in setOf(404,409,410))withContext(NonCancellable){runCatching{invalidate()}};throw e}
}
internal class ExportTransfers(private val context:Context,private val api:JsonApi,private val store:ExportStore){
    suspend fun download(lease:ExportLease,progress:(ExportProgress)->Unit):File {
        val expected=lease.delivery.meta;currentExport(expected,{ExportClient{m,p,b->api.request(m,p,b)}.get(expected.id)},{withContext(Dispatchers.IO){store.clearShares(expected.id)}})
        val file=withContext(Dispatchers.IO){store.stage(lease)}
        try{api.auth.authorized(api.userId){bearer->downloadExport(api.connection("$EXPORTS/${expected.id}/file",bearer),file,expected,{store.check(lease)},progress)};return file}catch(e:Exception){android.util.Log.w("FragmentExport","Download failed: ${e.javaClass.simpleName}; HTTP ${(e as? AuthApiFailure)?.status ?: 0}");withContext(NonCancellable+Dispatchers.IO){file.delete();if(e is AuthApiFailure && e.status in setOf(404,409,410))runCatching{store.clearShares(expected.id)}};throw e}
    }
    suspend fun save(lease:ExportLease,progress:(ExportProgress)->Unit):ExportSaved {
        val d=lease.delivery;require(d.mode=="SAVE" && d.uri!=null);val file=download(lease,progress)
        try{return saveExportDocument(context,file,lease,store,progress)}finally{withContext(NonCancellable+Dispatchers.IO){file.delete()}}
    }
    suspend fun share(lease:ExportLease,progress:(ExportProgress)->Unit):ExportShare {
        require(lease.delivery.mode=="SHARE");val file=download(lease,progress)
        try{return withContext(Dispatchers.IO){currentCoroutineContext().ensureActive();store.publish(lease,file)}}finally{withContext(NonCancellable+Dispatchers.IO){if(file.exists())file.delete()}}
    }
}
internal fun exportShareIntent(context:Context,entry:ExportShare):Intent {
    val uri=ExportStore.shareUri(context,entry)
    return Intent(Intent.ACTION_SEND).setType(entry.meta.mime).putExtra(Intent.EXTRA_STREAM,uri).apply{clipData=ClipData.newUri(context.contentResolver,entry.meta.filename,uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)}
}

/** Close document streams on cancellation so a stalled provider cannot keep an old transfer live. */
internal suspend fun saveExportDocument(context:Context,file:File,lease:ExportLease,store:ExportStore,progress:(ExportProgress)->Unit)=suspendCancellableCoroutine<ExportSaved>{c->
    val inputRef=java.util.concurrent.atomic.AtomicReference<Closeable?>();val outputRef=java.util.concurrent.atomic.AtomicReference<Closeable?>()
    fun close(){runCatching{inputRef.getAndSet(null)?.close()};runCatching{outputRef.getAndSet(null)?.close()}}
    c.invokeOnCancellation{Dispatchers.IO.asExecutor().execute{close()}}
    Dispatchers.IO.asExecutor().execute{
        val d=lease.delivery;val deadline=System.nanoTime()+180_000_000_000L
        fun guard(){if(!c.isActive)throw CancellationException();store.check(lease);if(System.nanoTime()>deadline)throw IOException("Document deadline exceeded")}
        try{
            guard();val uri=Uri.parse(d.uri!!);var total=0L;progress(ExportProgress("正在写入所选文档",0,d.meta.size!!))
            val out=context.contentResolver.openOutputStream(uri,"wt")?:throw IOException("Document output unavailable");outputRef.set(out);guard()
            val input=FileInputStream(file);inputRef.set(input);val buf=ByteArray(32768)
            while(true){guard();val n=input.read(buf);if(n<0)break;out.write(buf,0,n);total+=n;if(total%262144==0L || total==d.meta.size)progress(ExportProgress("正在写入所选文档",total,d.meta.size))}
            out.flush();close();guard();progress(ExportProgress("正在回读校验文档",0,d.meta.size))
            val back=context.contentResolver.openInputStream(uri)?:throw IOException("Document readback unavailable");inputRef.set(back)
            val sha=back.use{exportDigest(it,d.meta){guard()}};inputRef.set(null);require(sha==d.meta.sha){"Saved export integrity mismatch"};guard()
            val saved=ExportSaved(d.meta,d.uri,d.grants and Intent.FLAG_GRANT_READ_URI_PERMISSION);store.finish(lease,saved);if(c.isActive)c.resume(saved)
        }catch(e:Exception){if(c.isActive)c.resumeWithException(e)}finally{close()}
    }
}
