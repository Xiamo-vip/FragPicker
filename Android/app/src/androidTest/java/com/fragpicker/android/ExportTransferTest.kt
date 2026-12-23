package com.fragpicker.android

import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.export.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import java.io.*
import java.net.*
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ExportTransferTest {
    private val root=File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,"export-transport-tests").apply{mkdirs()}
    private val files=mutableListOf<File>()
    private fun file()=File(root,UUID.randomUUID().toString()).also{files+=it}
    @After fun clean(){files.forEach{it.delete()}}
    private open class Reply(val bytes:ByteArray=ExportFixtures.bytes,val status:Int=200,val mime:String="application/json",val length:Long?=bytes.size.toLong()):HttpURLConnection(URL("http://127.0.0.1/fixture")){
        var disconnected=false
        override fun connect(){}
        override fun disconnect(){disconnected=true}
        override fun usingProxy()=false
        override fun getResponseCode()=status
        override fun getContentType()=mime
        override fun getContentEncoding():String?=null
        override fun getHeaderField(name:String)=if(name.equals("Content-Length",true))length?.toString() else null
        override fun getInputStream():InputStream=ByteArrayInputStream(bytes)
        override fun getErrorStream():InputStream=ByteArrayInputStream("{\"code\":\"EXPORT_NOT_READY\"}".toByteArray())
    }
    @Test fun streamsExactUnicodeBytesAndReportsProgressWithoutJsonResponseLimit()=runBlocking{val bytes=ByteArray(1200000){(it%255).toByte()};val m=ExportMeta.read(ExportFixtures.meta(bytes=bytes));val c=Reply(bytes,length=null);val f=file();var last:ExportProgress?=null;downloadExport(c,f,m,{}, {last=it});assertArrayEquals(bytes,f.readBytes());assertEquals(bytes.size.toLong(),last!!.done);assertTrue(c.disconnected);assertFalse(c.instanceFollowRedirects)}
    @Test fun refusesWrongMimeLengthDigestAndIncompleteBodies()=runBlocking{for(c in listOf(Reply(mime="text/html"),Reply(length=1),Reply(bytes=byteArrayOf(1,2)),Reply(bytes=ByteArray(ExportFixtures.bytes.size)))){val f=file();assertTrue(runCatching{downloadExport(c,f,ExportFixtures.current(),{}, {})}.isFailure);assertTrue(c.disconnected)}}
    @Test fun redirectsAreNotFollowedAndAuthFailureIsNotAFile()=runBlocking{for(code in listOf(302,401,409,410,503)){val c=Reply(status=code);val f=file();assertTrue(runCatching{downloadExport(c,f,ExportFixtures.current(),{}, {})}.isFailure);assertEquals(0L,f.length());assertTrue(c.disconnected);assertFalse(c.instanceFollowRedirects)}}
    @Test fun unreadableErrorBodyRetainsAuthoritativeHttpStatus()=runBlocking{val c=object:Reply(status=410){override fun getErrorStream():InputStream=throw IOException("error body unavailable")};val error=runCatching{downloadExport(c,file(),ExportFixtures.current("OBSIDIAN_ZIP"),{},{})}.exceptionOrNull();assertTrue(error is com.fragpicker.android.core.auth.AuthApiFailure);assertEquals(410,(error as com.fragpicker.android.core.auth.AuthApiFailure).status);assertEquals("application/zip, application/json",c.getRequestProperty("Accept"));assertTrue(c.disconnected)}
    @Test fun epochOrLeaseChangeStopsBeforeUnverifiedFileCanBePublished()=runBlocking{val c=Reply();val f=file();assertTrue(runCatching{downloadExport(c,f,ExportFixtures.current(),{throw IllegalStateException("expired")},{})}.isFailure);assertEquals(0L,f.length());assertTrue(c.disconnected)}
    @Test fun cancellationDisconnectsAStalledReadAndNeverReportsSuccess()=runBlocking{
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val c=object:Reply(){override fun getInputStream()=object:InputStream(){override fun read():Int{entered.countDown();release.await(10,TimeUnit.SECONDS);return -1};override fun read(b:ByteArray,off:Int,len:Int)=read()};override fun disconnect(){super.disconnect();release.countDown()}}
        var success=false;val j=launch(Dispatchers.Default){downloadExport(c,file(),ExportFixtures.current(),{},{});success=true};assertTrue(withContext(Dispatchers.IO){entered.await(5,TimeUnit.SECONDS)});j.cancelAndJoin();assertFalse(success);assertTrue(c.disconnected)
    }
    @Test fun readbackDigestDetectsExtraOrMissingBytes(){val m=ExportFixtures.current();assertEquals(m.sha,ByteArrayInputStream(ExportFixtures.bytes).use{exportDigest(it,m)});assertTrue(runCatching{ByteArrayInputStream(ExportFixtures.bytes+byteArrayOf(0)).use{exportDigest(it,m)}}.isFailure);assertTrue(runCatching{ByteArrayInputStream(byteArrayOf()).use{exportDigest(it,m)}}.isFailure)}
    @Test fun changedExpiredOrUnavailableMetadataRevokesCacheButOfflineReadDoesNot()=runBlocking{
        val m=ExportFixtures.current();var clears=0
        for(code in listOf(404,409,410)){assertTrue(runCatching{currentExport(m,{throw com.fragpicker.android.core.auth.AuthApiFailure(code,"fixture")},{clears++})}.isFailure)}
        assertEquals(3,clears);assertTrue(runCatching{currentExport(m,{m.copy(revision=m.revision+1)},{clears++})}.isFailure);assertEquals(4,clears)
        val expired=m.copy(expires=java.time.Instant.EPOCH);assertTrue(runCatching{currentExport(expired,{expired},{clears++})}.isFailure);assertEquals(5,clears)
        assertTrue(runCatching{currentExport(m,{throw IOException("offline")},{clears++})}.isFailure);assertEquals(5,clears);assertEquals(m,currentExport(m,{m},{clears++}));assertEquals(5,clears)
    }

}
