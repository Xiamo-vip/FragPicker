package com.fragpicker.android

import androidx.compose.ui.res.stringResource

import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.fragpicker.android.core.theme.*
import com.fragpicker.android.core.auth.*
import com.fragpicker.android.feature.auth.*
import com.fragpicker.android.feature.settings.SettingsScreen
import com.fragpicker.android.core.ui.AppShell
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.feature.feed.FeedRoute
import com.fragpicker.android.feature.feed.IncomingShareViewModel
import com.fragpicker.android.feature.detail.DetailRoute
import com.fragpicker.android.core.ui.LocalOpenFragment
import com.fragpicker.android.feature.history.HistoryRoute
import com.fragpicker.android.feature.chat.ChatRoute

class MainActivity : ComponentActivity() {
    private val clipboardEntry = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private val clipboardFocus = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private val shares: IncomingShareViewModel by viewModels()
    private val theme: ThemeViewModel by viewModels {
        viewModelFactory { initializer { ThemeViewModel(ThemeRepository(applicationContext)) } }
    }
    private val authRepository get() = (application as FragPickerApplication).authRepository
    private val login: LoginViewModel by viewModels {
        viewModelFactory { initializer { LoginViewModel(authRepository) } }
    }
    private val registration: RegistrationViewModel by viewModels {
        viewModelFactory { initializer { RegistrationViewModel(authRepository) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) shares.accept(intent)
        enableEdgeToEdge()
        setContent {
            val focusEpoch by clipboardFocus.collectAsStateWithLifecycle()
            val entryEpoch by clipboardEntry.collectAsStateWithLifecycle()
            val mode by theme.mode.collectAsStateWithLifecycle()
            val account by login.state.collectAsStateWithLifecycle()
            androidx.compose.runtime.LaunchedEffect(account.user?.id){account.user?.let{user->kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){runCatching{com.fragpicker.android.feature.offline.OfflineReviewsScheduling.enqueue(applicationContext,user.id,BuildConfig.API_BASE_URL)}}}}
            val registrationState by registration.state.collectAsStateWithLifecycle()
            val incomingShare by shares.pending.collectAsStateWithLifecycle()
            var showRegistration by rememberSaveable { mutableStateOf(false) }
            var registeredUsername by rememberSaveable { mutableStateOf("") }
            var showSettings by rememberSaveable { mutableStateOf(false) }
            var showLesson by rememberSaveable { mutableStateOf(false) }
            androidx.compose.runtime.LaunchedEffect(incomingShare, account.user) {
                if (incomingShare != null || account.user != null) showLesson = false
            }
            BackHandler(enabled = showRegistration || showSettings) { showRegistration = false; showSettings = false }
            FragmentsPickerTheme(mode) {
                if (account.offlineMode && account.offlineUser != null) {
                    if (account.loading) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    else com.fragpicker.android.feature.offline.OfflineRoute(
                        JsonApi(authRepository, account.offlineUser!!.id), login::leaveOffline, {}, localOnly = true,
                        onClearLocal = { shares.clear(); registeredUsername = ""; login.logout() })
                } else if (account.user != null) {
                    AppShell(account.user!!,
                        overlay = { com.fragpicker.android.feature.clipboard.ClipboardRoute(
                            JsonApi(authRepository, account.user!!.id), focusEpoch, entryEpoch, incomingShare != null) },
                        home = {
                            val navigate = com.fragpicker.android.core.ui.LocalOpenDestination.current
                            com.fragpicker.android.feature.home.HomeRoute(JsonApi(authRepository, account.user!!.id), account.user!!,
                                { navigate(com.fragpicker.android.core.ui.Destination.FEED) },
                                { navigate(com.fragpicker.android.core.ui.Destination.CHAT) },
                                { navigate(com.fragpicker.android.core.ui.Destination.HISTORY) }, LocalOpenFragment.current)
                        },
                        openFeedRequest = incomingShare?.getString("id"),
                        detail = { target, back -> DetailRoute(JsonApi(authRepository, account.user!!.id), target, back,
                            com.fragpicker.android.core.ui.LocalFragmentDeleted.current) },
                        history = { HistoryRoute(JsonApi(authRepository, account.user!!.id), LocalOpenFragment.current) },
                        chat = { ChatRoute(JsonApi(authRepository, account.user!!.id), LocalOpenFragment.current) },
                        feed = { FeedRoute(JsonApi(authRepository, account.user!!.id), account.user!!, LocalOpenFragment.current,
                            incomingShare?.getString("id"), incomingShare?.getString("text"), shares::consume) }, settings = {
                        com.fragpicker.android.feature.settings.SettingsRoute(JsonApi(authRepository, account.user!!.id), mode, theme::setMode, account, onLogout = {
                            registeredUsername = ""; showRegistration = false; showSettings = false; shares.clear(); login.logout()
                        })
                    })
                } else if (showLesson) {
                    com.fragpicker.android.feature.offline.StarterLessonRoute { showLesson = false }
                } else if (showSettings) {
                    SettingsScreen(mode, theme::setMode, account, onLogout = {
                        registeredUsername = ""; showRegistration = false; showSettings = false; login.logout()
                    }, onBack = { showSettings = false })
                } else {
                Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent) { padding ->
                    Column(
                        Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState())
                            .padding(horizontal = 28.dp, vertical = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.app_name), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            IconButton(onClick = { showSettings = true }) { Icon(Icons.Rounded.Settings, "设置") }
                        }
                        if (incomingShare != null) Text("已接收视频分享，登录后可确认投喂。", color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("incoming_share"))
                        if (showRegistration) {
                            RegistrationScreen(registrationState, registration::register,
                                onBack = { showRegistration = false }, onCreated = {
                                    registeredUsername = it; login.clearError(); showRegistration = false
                                })
                        } else {
                            LoginScreen(account, login::login, onRegister = {
                                registration.reset(); showRegistration = true
                            }, initialUsername = registeredUsername,
                                onLesson = if (incomingShare == null) ({ showLesson = true }) else null)
                        }
                        if (!showRegistration && account.offlineUser != null) {
                            OutlinedButton(onClick = login::enterOffline, enabled = !account.loading,
                                modifier = Modifier.fillMaxWidth().testTag("login_offline")) { Text("阅读已下载资料") }
                            Text("本机资料：${account.offlineUser!!.username}。仅用于离线阅读，不代表服务器登录。", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = login::retryRestore, enabled = !account.loading,
                                modifier = Modifier.testTag("login_retry_session")) { Text("联网恢复会话") }
                        }
                        Text("看过，不该只是划过。", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Start))
                    }
                }
                }
            }
        }
    }
    override fun onStart() {
        super.onStart(); clipboardEntry.value++
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) clipboardFocus.value++
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); clipboardEntry.value++; shares.accept(intent)
    }
}
