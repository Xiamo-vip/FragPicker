package com.fragpicker.android

import android.content.Context
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import com.fragpicker.android.core.auth.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey

/** Functional old-payload interoperability through the unchanged Android Keystore algorithm. */
class OfflineInstanceIdentityTest {
    private val c=InstrumentationRegistry.getInstrumentation().targetContext
    @After fun clean(){OfflineIdentityStore(c).clear()}
    @Test fun preInstanceProtectedProfileRemainsExplicitlyLegacyButNewUnknownProfileDoesNot(){
        val store=OfflineIdentityStore(c);val user=UserProfile(123,"legacy_reader","Asia/Shanghai");store.save(user)
        val key=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}.getKey("fragpicker-offline-identity-v1",null) as SecretKey
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key);cipher.updateAAD(("fragpicker-offline-identity-v1:"+BuildConfig.API_BASE_URL.trimEnd('/')).toByteArray())
        val old=JSONObject().put("id",user.id).put("username",user.username).put("businessZone",user.businessZone).toString().toByteArray()
        val sealed=Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+":"+Base64.encodeToString(cipher.doFinal(old),Base64.NO_WRAP)
        assertTrue(c.getSharedPreferences("offline_identity_v1",Context.MODE_PRIVATE).edit().putString("sealed_profile",sealed).commit())
        assertEquals(user.copy(legacyOffline=true),store.read());store.save(user);assertEquals(user,store.read());assertFalse(store.read()!!.legacyOffline)
    }
    @Test fun authenticatedDatabaseIdentitySurvivesKeystoreReopen(){val p=UserProfile(123,"bound_reader","Asia/Shanghai","10000000-0000-4000-8000-000000000001");OfflineIdentityStore(c).save(p);assertEquals(p,OfflineIdentityStore(c).read())}
}
