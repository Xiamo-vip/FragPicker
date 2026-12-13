package com.fragpicker.android.feature.feed

import com.fragpicker.android.feature.intent.*
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fragpicker.android.core.network.*
import com.fragpicker.android.core.auth.AuthApiFailure
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.util.UUID

data class FeedState(val sending: Boolean = false, val id: Long? = null, val status: String? = null,
                     val date: String = "", val duplicate: Boolean = false, val error: String? = null,
                     val checking: Boolean = false)

class FeedViewModel(private val api: JsonApi, private val preferences: SharedPreferences) : ViewModel() {
    private val preferenceKey = "${api.baseUrl}:${api.userId}"
    private val mutable = MutableStateFlow(FeedState(id = preferences.getLong(preferenceKey, 0).takeIf { it > 0 }))
    val state = mutable.asStateFlow()
    private var polling: Job? = null
    private var observing = false
    private var requestKey = UUID.randomUUID().toString()
    private data class Payload(val share: String, val note: String, val kind: IntentKind, val custom: String) {
        override fun toString() = "Payload[redacted]"
        fun json() = JSONObject().put("shareText", share).put("note", note).apply {
            if (kind != IntentKind.NONE) {
                val intent = JSONObject().put("kind", kind.name)
                if (kind == IntentKind.CUSTOM) intent.put("customLabel", custom)
                put("intent", intent)
            }
        }
    }
    private var requestPayload: Payload? = null
    private val pending = MutableStateFlow<DuplicateCheck?>(null)
    internal val duplicateCheck = pending.asStateFlow()

    internal fun cancelCheck() {
        if (pending.value == null) return
        pending.value = null
        mutable.value = state.value.copy(sending = false, checking = false)
        if (observing) resume()
    }

    internal fun keepBoth() {
        val decision = pending.value ?: return
        if (decision.exact != null) return
        pending.value = null
        send(checkNotNull(requestPayload))
    }

    internal fun submit(share: String, note: String, kind: IntentKind = IntentKind.NONE, custom: String = "",
                        reviewOnly: Boolean = false) {
        if (state.value.sending) return
        if (share.isBlank() || share.length > 4096 || !Regex("https?://\\S+").containsMatchIn(share) || note.length > 1000) {
            mutable.value = state.value.copy(error = "请输入包含视频链接的分享内容，备注最多1000字。")
            return
        }
        val payload = Payload(share.trim(), note.trim(), kind, if (kind == IntentKind.CUSTOM) custom.trim() else "")
        if (payload != requestPayload) { requestKey = UUID.randomUUID().toString(); requestPayload = payload }
        polling?.cancel(); polling = null
        mutable.value = state.value.copy(sending = true, checking = true, error = null)
        viewModelScope.launch {
            val check = try {
                // Do not transmit notes or intent before the user decides to keep a second share.
                DuplicateCheck.parse(api.request("POST", "/api/v1/similarities/preview",
                    JSONObject().put("shareText", payload.share)))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (failure is AuthApiFailure && failure.status in 400..499 && failure.status != 404) {
                    mutable.value = state.value.copy(sending = false, checking = false, error = failureMessage(failure))
                    return@launch
                }
                DuplicateCheck(emptyList(), false, unavailable = true)
            }
            when {
                check != null -> pending.value = check
                reviewOnly -> mutable.value = state.value.copy(sending = false, checking = false,
                    error = "原收藏已变化，请重新确认投喂。")
                else -> send(payload)
            }
        }
    }

    private fun send(payload: Payload) {
        mutable.value = state.value.copy(checking = false)
        viewModelScope.launch {
            try {
                val result = api.request("POST", "/api/v1/fragments", payload.json(), requestKey)
                val id = result.getLong("fragmentId")
                preferences.edit().putLong(preferenceKey, id).apply()
                mutable.value = FeedState(id = id, status = result.getString("status"), date = result.getString("businessDate"), duplicate = result.getBoolean("duplicate"))
                if (observing) startPolling()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                mutable.value = state.value.copy(sending = false, error = failureMessage(failure) + " 若提交结果未确认，请在本页保持链接、备注和意图不变后重试。")
            }
        }
    }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == preferenceKey) viewModelScope.launch { adoptReceipt() }
    }
    init { preferences.registerOnSharedPreferenceChangeListener(preferenceListener) }
    private fun adoptReceipt() {
        val stored = preferences.getLong(preferenceKey, 0).takeIf { it > 0 }
        if (!state.value.sending && stored != state.value.id) {
            polling?.cancel(); polling = null; mutable.value = FeedState(id = stored)
            if (observing) startPolling()
        }
    }
    override fun onCleared() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        super.onCleared()
    }
    fun resume() {
        observing = true
        adoptReceipt()

        startPolling()
    }
    private fun startPolling() {
        if (polling?.isActive == true || state.value.id == null || state.value.sending) return
        polling = viewModelScope.launch {
            do {
                if (!refresh()) break
                if (state.value.status in listOf("READY", "FAILED")) break
                delay(5_000)
            } while (isActive)
        }
    }

    fun pause() { observing = false; polling?.cancel(); polling = null }
    fun retryStatus() { mutable.value = state.value.copy(error = null); pause(); resume() }
    private suspend fun refresh(): Boolean {
        val id = state.value.id ?: return false
        return try {
            val result = api.request("GET", "/api/v1/fragments/$id")
            mutable.value = state.value.copy(status = result.getString("status"), date = result.getString("businessDate"),
                error = if (result.getString("status") == "FAILED") "处理未完成，错误类别：${result.optString("errorCode", "UNKNOWN")}" else null)
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (failure is AuthApiFailure && failure.status == 404) {
                preferences.edit().remove(preferenceKey).apply(); mutable.value = FeedState()
            } else mutable.value = state.value.copy(error = failureMessage(failure))
            false
        }
    }
}
