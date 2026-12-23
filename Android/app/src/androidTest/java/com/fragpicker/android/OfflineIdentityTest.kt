package com.fragpicker.android

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

class OfflineIdentityTest {
    private val context=InstrumentationRegistry.getInstrumentation().targetContext
    private val profile=UserProfile(771188,"offline_reader","Asia/Shanghai")
    @Before fun clear(){OfflineIdentityStore(context).clear();SessionVault(context).clear()}
    @After fun clean(){OfflineIdentityStore(context).clear();SessionVault(context).clear()}
    @Test fun encryptedLocalIdentityReopensAndIsBoundToConfiguredServer(){
        val s=OfflineIdentityStore(context,"https://one.fixture");s.save(profile)
        assertEquals(profile,OfflineIdentityStore(context,"https://one.fixture/").read())
        val sealed=context.getSharedPreferences("offline_identity_v1",Context.MODE_PRIVATE).getString("sealed_profile",null)!!
        assertFalse(sealed.contains(profile.username));assertFalse(sealed.contains("771188"))
        assertTrue(runCatching{OfflineIdentityStore(context,"https://other.fixture").read()}.isFailure)
        assertEquals(profile,s.read());s.clear();assertNull(s.read())
    }
    @Test fun invalidOrDamagedIdentityNeverProducesAnAccount(){
        val s=OfflineIdentityStore(context)
        assertTrue(runCatching{s.save(profile.copy(id=0))}.isFailure);assertNull(s.read())
        assertTrue(runCatching{s.save(profile.copy(businessZone="not-a-zone"))}.isFailure)
        s.save(profile)
        context.getSharedPreferences("offline_identity_v1",0).edit().putString("sealed_profile","invalid").commit()
        assertTrue(runCatching{s.read()}.isFailure);s.clear();assertNull(s.read())
    }
    @Test fun disconnectedRestorePreservesOneUseCredentialAndLocalProfileNeverAuthorizesHttp()=runBlocking{
        val vault=SessionVault(context);val local=OfflineIdentityStore(context);local.save(profile)
        val token="offline_fixture_not_a_server_credential";vault.save(token);var cleaned=false
        val repo=AuthRepository(AuthApi("https://not-called.fixture"),vault,identity=local,canConnect={false},clearLocalData={cleaned=true})
        assertNull(repo.restore());assertEquals(profile,repo.offlineProfile())
        val e=runCatching{repo.authorized(profile.id){error("Local profile must not yield a bearer")}}.exceptionOrNull()
        assertTrue(e is AuthApiFailure);assertEquals("SESSION_EXPIRED",(e as AuthApiFailure).code)
        assertEquals(token,vault.consume());vault.save(token)
        assertFalse(repo.logout());assertTrue(cleaned);assertNull(local.read());assertNull(vault.consume())
    }
}
