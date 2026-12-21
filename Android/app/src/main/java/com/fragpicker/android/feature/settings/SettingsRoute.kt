package com.fragpicker.android.feature.settings

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.fragpicker.android.core.network.JsonApi
import com.fragpicker.android.core.theme.ThemeMode
import com.fragpicker.android.core.ui.LocalOpenVideo
import com.fragpicker.android.core.ui.VideoDestination
import com.fragpicker.android.feature.auth.LoginUiState
import com.fragpicker.android.feature.backfill.BackfillCenter

@Composable
fun SettingsRoute(api: JsonApi, mode: ThemeMode, onMode: (ThemeMode) -> Unit, account: LoginUiState,
    onLogout: () -> Unit) {
    var upgrading by rememberSaveable(api.userId) { mutableStateOf(false) }
    var usage by rememberSaveable(api.userId) { mutableStateOf(false) }
    val open = LocalOpenVideo.current
    if (usage) com.fragpicker.android.feature.usage.UsageScreen(api.userId,
        { method, path, body -> api.requestExact(method, path, body) }, { usage = false })
    else if (upgrading) BackfillCenter(api.userId,
        { method, path, body, key -> api.request(method, path, body, key) },
        { upgrading = false }, { open(VideoDestination(it)) })
    else SettingsScreen(mode, onMode, account, onLogout, onUpgrade = { upgrading = true }, onUsage = { usage = true })
}
