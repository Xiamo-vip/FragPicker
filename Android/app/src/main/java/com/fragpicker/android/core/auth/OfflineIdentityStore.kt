package com.fragpicker.android.core.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.fragpicker.android.BuildConfig
import org.json.JSONObject
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Local reading identity only: never a bearer, refresh credential, or server authorization. IO only. */
class OfflineIdentityStore(context: Context, base: String = BuildConfig.API_BASE_URL) {
    private val prefs = context.applicationContext.getSharedPreferences("offline_identity_v1", Context.MODE_PRIVATE)
    private val aad = ("fragpicker-offline-identity-v1:" + base.trimEnd('/')).toByteArray(Charsets.UTF_8)

    fun save(user: UserProfile) = synchronized(lock) {
        validate(user)
        val bytes = JSONObject().put("id", user.id).put("username", user.username).put("businessZone", user.businessZone).put("serverInstanceId",user.serverInstanceId?:JSONObject.NULL).toString().toByteArray(Charsets.UTF_8)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key()); cipher.updateAAD(aad)
            val sealed = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(bytes), Base64.NO_WRAP)
            if (!prefs.edit().putString("sealed_profile", sealed).commit()) throw IOException("Offline identity could not be saved")
        } finally { bytes.fill(0) }
    }

    fun read(): UserProfile? = synchronized(lock) {
        val sealed = prefs.getString("sealed_profile", null) ?: return@synchronized null
        require(sealed.length <= 4096)
        val parts = sealed.split(':', limit = 2); require(parts.size == 2)
        val iv = Base64.decode(parts[0], Base64.NO_WRAP); require(iv.size == 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)); cipher.updateAAD(aad)
        val bytes = cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP))
        try {
            require(bytes.size <= 1024)
            val j = JSONObject(bytes.toString(Charsets.UTF_8))
            val keys=j.keys().asSequence().toSet();require(keys==setOf("id","username","businessZone") || keys==setOf("id","username","businessZone","serverInstanceId"))
            require(!j.has("serverInstanceId") || j.isNull("serverInstanceId") || j.get("serverInstanceId") is String)
            require(j.get("id") is Long || j.get("id") is Int)
            require(j.get("username") is String && j.get("businessZone") is String)
            UserProfile(j.getLong("id"), j.getString("username"), j.getString("businessZone"),if(j.isNull("serverInstanceId"))null else j.getString("serverInstanceId"),!j.has("serverInstanceId")).also(::validate)
        } finally { bytes.fill(0) }
    }

    fun clear() = synchronized(lock) {
        if (!prefs.edit().clear().commit()) throw IOException("Offline identity could not be cleared")
    }

    private fun validate(user: UserProfile) {
        require(user.id > 0 && user.username.matches(Regex("[A-Za-z0-9_]{3,32}")) && user.businessZone.length <= 100)
        user.serverInstanceId?.let{require(it.length==36 && java.util.UUID.fromString(it).toString()==it)}
        java.time.ZoneId.of(user.businessZone)
    }
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build())
            generateKey()
        }
    }
    companion object { private const val ALIAS = "fragpicker-offline-identity-v1"; private val lock = Any() }
}
