package com.fragpicker.android

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.feature.export.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import java.io.FileInputStream
import java.time.Instant

class ExportStoreTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private fun store(owner:Long=1,base:String="https://export.fixture")=ExportStore(context,owner,base)
    @Before fun clear(){ExportStore.clearAll(context)}
    @After fun clean(){ExportStore.clearAll(context)}
    private fun reject(block:()->Unit){assertTrue(runCatching(block).isFailure)}
    @Test fun scopedRequestSurvivesRecreationButNeverChangesIntent(){val p=ExportFixtures.pending();store().put(p);assertEquals(p,store(base="https://export.fixture/").pending());assertNull(store(2).pending());assertNull(store(base="https://other.fixture").pending());reject{store().put(ExportFixtures.pending())};store().acknowledge(p);assertNull(store().pending())}
    @Test fun deliveryHasImmutableNonceAndSingleInFlightOwner(){val s=store();val d=s.prepare(ExportFixtures.current(),"SHARE");assertEquals(d,store().delivery());reject{s.prepare(d.meta,"SAVE")};val lease=s.claim(d);reject{store().claim(d)};s.release(lease);val next=store().claim(d);reject{s.check(lease)};store().release(next);s.abandonDelivery();assertNull(s.delivery())}
    @Test fun noFileCanBePublishedAfterLogoutOrClearEvenFromOldStoreInstance(){val s=store();val d=s.prepare(ExportFixtures.current(),"SHARE");val lease=s.claim(d);val file=s.stage(lease);file.writeBytes(ExportFixtures.bytes);ExportStore.clearAll(context);reject{s.check(lease)};reject{s.publish(lease,file)};reject{s.put(ExportFixtures.pending())};assertFalse(file.exists());assertNull(store().delivery())}
    @Test fun grantOnlyProviderReopensVerifiedCacheAndRefusesWritesPathsAndCorruption(){val s=store();val d=s.prepare(ExportFixtures.current(),"SHARE");val lease=s.claim(d);val file=s.stage(lease);file.writeBytes(ExportFixtures.bytes);val share=s.publish(lease,file);val uri=ExportStore.shareUri(context,share);assertEquals("application/json",context.contentResolver.getType(uri));assertArrayEquals(ExportFixtures.bytes,context.contentResolver.openInputStream(uri)!!.use{it.readBytes()});reject{context.contentResolver.openOutputStream(uri,"rw")};reject{ExportStore.resolve(context,uri.buildUpon().appendPath("extra").build())};reject{ExportStore.resolve(context,uri.buildUpon().appendQueryParameter("path","../secret").build())};val real=ExportStore.resolve(context,uri).second;real.writeBytes(ByteArray(ExportFixtures.bytes.size));reject{context.contentResolver.openInputStream(uri)};s.finish(lease);s.clearShares();assertFalse(real.exists())}
    @Test fun shareIntentsGrantOnlyReadForOneContentUri(){val s=store();val d=s.prepare(ExportFixtures.current(),"SHARE");val lease=s.claim(d);val file=s.stage(lease);file.writeBytes(ExportFixtures.bytes);val share=s.publish(lease,file);val intent=exportShareIntent(context,share);assertEquals(Intent.ACTION_SEND,intent.action);assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,intent.flags);assertEquals(1,intent.clipData!!.itemCount);assertEquals("content",intent.clipData!!.getItemAt(0).uri.scheme);assertEquals(ExportStore.shareUri(context,share),intent.clipData!!.getItemAt(0).uri);s.finish(lease)}
    @Test fun cacheCountBoundPrunesOldEntriesAndExpiredEntriesAreNotReadable(){val s=store();val all=mutableListOf<ExportShare>();repeat(4){val d=s.prepare(ExportFixtures.current(),"SHARE");val l=s.claim(d);val f=s.stage(l);f.writeBytes(ExportFixtures.bytes);val shared=s.publish(l,f);all+=shared;s.finish(l)};assertEquals(3,all.count{runCatching{ExportStore.resolve(context,ExportStore.shareUri(context,it))}.isSuccess});val prefs=context.getSharedPreferences(ExportStore.NAME,0);val value=prefs.all.filterKeys{it.startsWith("share:")}.values.first() as String;val e=ExportShare.read(value);prefs.edit().putString("share:${e.token}",e.copy(expires=Instant.EPOCH).json()).commit();reject{ExportStore.resolve(context,ExportStore.shareUri(context,e))};s.prune();assertEquals(2,prefs.all.keys.count{it.startsWith("share:")})}
    @Test fun malformedReceiptsBlockOverwriteUntilExplicitDiscard(){val s=store();val prefs=context.getSharedPreferences(ExportStore.NAME,0);prefs.edit().putString("https://export.fixture:1:request","{bad").commit();reject{s.pending()};reject{s.put(ExportFixtures.pending())};s.discard();assertNull(s.pending())}
    @Test fun actualUnifiedLogoutClearsRequestDeliveryAndProviderAccess(){val s=store();s.put(ExportFixtures.pending());val d=s.prepare(ExportFixtures.current(),"SHARE");val l=s.claim(d);val f=s.stage(l);f.writeBytes(ExportFixtures.bytes);val shared=s.publish(l,f);runBlocking{(context.applicationContext as FragPickerApplication).authRepository.logout()};assertNull(store().pending());assertNull(store().delivery());reject{ExportStore.resolve(context,ExportStore.shareUri(context,shared))};assertFalse(f.exists())}
}
