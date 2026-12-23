package com.fragpicker.android.core.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AuthRepository(private val api: AuthApi, private val vault: SessionVault, private val identity: OfflineIdentityStore? = null, private val canConnect: () -> Boolean = { true }, private val clearLocalData: () -> Unit = {}) {
    private val mutex = Mutex()
    private var activeSession: LoginSession? = null

    suspend fun restore(): UserProfile? = mutex.withLock {
        activeSession?.let { return@withLock it.user }
        if (!canConnect()) return@withLock null
        val token = withContext(Dispatchers.IO) { vault.consume() } ?: return@withLock null
        activate(api.refresh(token))
    }

    suspend fun offlineProfile(): UserProfile? = mutex.withLock { withContext(Dispatchers.IO) { identity?.read() } }

    suspend fun login(username: String, password: String): UserProfile = mutex.withLock {
        activate(api.login(username, password))
    }

    suspend fun register(username: String, password: String): UserProfile = mutex.withLock {
        api.register(username, password)
    }

    suspend fun <T> authorized(userId: Long, operation: suspend (String) -> T): T {
        val token = mutex.withLock { ownedSession(userId).accessToken }
        try { return operation(token) }
        catch (failure: AuthApiFailure) {
            if (failure.status != 401) throw failure
            val refreshed = mutex.withLock {
                val current = ownedSession(userId)
                if (current.accessToken == token) {
                    val refresh = withContext(Dispatchers.IO) { vault.consume() }
                        ?: throw AuthApiFailure(401, "SESSION_EXPIRED")
                    activate(api.refresh(refresh))
                }
                ownedSession(userId).accessToken
            }
            // Only authentication failure retries; callers keep the exact same idempotency key.
            return operation(refreshed)
        }
    }

    /** Serialize a bounded local publication with login/logout; never perform network I/O in this block. */
    suspend fun <T> whileOwned(userId: Long, operation: () -> T): T = mutex.withLock {
        ownedSession(userId)
        operation()
    }

    private fun ownedSession(userId: Long): LoginSession = activeSession?.takeIf { it.user.id == userId }
        ?: throw AuthApiFailure(401, "SESSION_EXPIRED")

    suspend fun logout(): Boolean = mutex.withLock {
        try {
            val session = activeSession ?: return@withLock false
            try {
                api.logout(session.accessToken)
            } catch (failure: AuthApiFailure) {
                if (failure.status != 401) throw failure
                // One refresh if the access token expired; consume the persisted credential once.
                val token = withContext(Dispatchers.IO) { vault.consume() } ?: throw failure
                api.logout(api.refresh(token).accessToken)
            }
            true
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            false
        } finally {
            activeSession = null
            withContext(NonCancellable + Dispatchers.IO) {
                try { vault.clear() } finally { try { identity?.clear() } finally { clearLocalData() } }
            }
        }
    }

    private suspend fun activate(session: LoginSession): UserProfile {
        val user = api.currentUser(session.accessToken)
        check(user.id == session.user.id) { "Session user mismatch" }
        val instance=if(identity==null)null else try{api.serverInstance(session.accessToken)}catch(e:CancellationException){throw e}catch(e:AuthApiFailure){if(e.status in setOf(401,403))throw e;null}catch(_:java.io.IOException){null}
        val verified=user.copy(serverInstanceId=instance)
        withContext(Dispatchers.IO) { vault.save(session.refreshToken); identity?.save(verified) }
        activeSession = LoginSession(session.accessToken, session.refreshToken, verified)
        return verified
    }
}
