package com.fragpicker.android.feature.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fragpicker.android.core.auth.AuthApiFailure
import com.fragpicker.android.core.auth.AuthRepository
import com.fragpicker.android.core.auth.UserProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

data class LoginUiState(val loading: Boolean = true, val user: UserProfile? = null, val error: String? = null,
    val offlineUser: UserProfile? = null, val offlineMode: Boolean = false)

class LoginViewModel(private val repository: AuthRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(LoginUiState())
    val state = mutableState.asStateFlow()

    fun clearError() {
        if (!state.value.loading) mutableState.value = state.value.copy(error = null)
    }

    fun logout() {
        if (state.value.loading || state.value.user == null && state.value.offlineUser == null) return
        val previous = state.value
        mutableState.value = previous.copy(loading = true, error = null)
        viewModelScope.launch {
            try {
                val confirmed = repository.logout()
                mutableState.value = LoginUiState(loading = false,
                    error = if (confirmed) null else "此设备已退出，服务器会话撤销未能确认。")
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                mutableState.value = LoginUiState(loading = false, error = "本机清理未完成，请重新登录后重试清理。")
            }
        }
    }

    init { restoreSession() }

    private fun restoreSession() {
        mutableState.value = LoginUiState(loading = true)
        viewModelScope.launch {
            val cached = try { repository.offlineProfile() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            try {
                val user = repository.restore()
                mutableState.value = LoginUiState(loading = false, user = user, offlineUser = if (user == null) cached else null)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { mutableState.value = LoginUiState(loading = false, offlineUser = cached, error = "在线会话未恢复。可阅读已下载资料，或联网后重试登录。") }
        }
    }
    fun retryRestore() { if (!state.value.loading && state.value.user == null && !state.value.offlineMode) restoreSession() }
    fun enterOffline() {
        if (!state.value.loading && state.value.user == null && state.value.offlineUser != null)
            mutableState.value = state.value.copy(offlineMode = true, error = null)
    }
    fun leaveOffline() { if (!state.value.loading) mutableState.value = state.value.copy(offlineMode = false) }


    fun login(username: String, password: String) {
        if (state.value.loading) return
        if (!username.matches(Regex("[A-Za-z0-9_]{3,32}")) || password.isBlank()) {
            mutableState.value = state.value.copy(loading = false, error = "请输入有效用户名和密码。")
            return
        }
        val cached = state.value.offlineUser
        mutableState.value = LoginUiState(loading = true, offlineUser = cached)
        viewModelScope.launch {
            try { mutableState.value = LoginUiState(loading = false, user = repository.login(username, password)) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                val message = when {
                    error is AuthApiFailure && error.code == "INVALID_CREDENTIALS" -> "用户名或密码不正确。"
                    error is AuthApiFailure && error.status == 429 -> "尝试过于频繁，请稍后再试。"
                    error is AuthApiFailure -> "登录服务暂时不可用，请稍后再试。"
                    error is IOException -> "无法连接服务器，请检查网络后重试。"
                    else -> "登录未完成，请重试。"
                }
                mutableState.value = LoginUiState(loading = false, error = message, offlineUser = cached)
            }
        }
    }
}
