package org.ward.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.ward.android.service.WardService
import org.ward.android.ui.AppViewModel
import org.ward.android.ui.WardApp
import org.ward.android.ui.WardTheme
import org.ward.android.data.SettingsStore
import org.ward.android.ui.CrashScreen
import org.ward.android.util.JidUtil

class MainActivity : ComponentActivity() {
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WardCore.init(applicationContext)
        val settings = WardCore.get().settings
        applyScreenshotPolicy(settings.bool("security.block_screenshots"))
        lifecycleScope.launch {
            settings.state.collect { applyScreenshotPolicy(it["security.block_screenshots"] == "true") }
        }
        handleIntent(intent)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val lastCrash = CrashHandler.read(this)
        setContent {
            if (lastCrash != null) {
                WardTheme(SettingsStore(this)) {
                    CrashScreen(lastCrash) { CrashHandler.clear(this); recreate() }
                }
                return@setContent
            }
            val vm: AppViewModel = viewModel()
            WardTheme(vm.settings) { WardApp(vm) }
        }
    }

    /**
     * A notification tap or an xmpp: link is delivered here. Recreating the activity would throw
     * away the unlocked session and the open chat, so navigation is handed to the running UI
     * instead.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent?.getLongExtra(EXTRA_OPEN_CHAT, 0L)?.takeIf { it > 0L }?.let { pendingChatId.value = it }
        val data = intent?.data ?: return
        when {
            data.scheme == "xmpp" || data.scheme == "matrix" -> pendingJid.value = JidUtil.bare(data.toString())
            data.scheme == "ward" && data.host == "matrix-auth" -> {
                lifecycleScope.launch {
                    org.ward.android.matrix.MatrixAuth.handleAuthCallback(data).onSuccess { res ->
                        runCatching {
                            val core = WardCore.get()
                            val existing = core.accounts().firstOrNull {
                                it.isMatrix && it.jid.equals(res.userId.trim(), ignoreCase = true)
                            }
                            if (existing != null) {
                                core.reauthMatrixAccount(
                                    accountId = existing.id,
                                    accessToken = res.accessToken,
                                    refreshToken = res.refreshToken,
                                    expiresInMs = res.expiresInMs,
                                    deviceId = res.deviceId,
                                    homeserverUrl = res.homeserverUrl,
                                    oidcTokenEndpoint = res.oidcTokenEndpoint,
                                    oidcClientId = res.oidcClientId
                                )
                            } else {
                                val acc = core.addMatrixAccount(
                                    res.userId,
                                    res.homeserverUrl,
                                    res.deviceId,
                                    res.accessToken,
                                    remember = true,
                                    refreshToken = res.refreshToken,
                                    expiresInMs = res.expiresInMs,
                                    oidcTokenEndpoint = res.oidcTokenEndpoint,
                                    oidcClientId = res.oidcClientId
                                )
                                core.connectAccount(acc, res.accessToken)
                            }
                        }
                    }
                }
            }
            data.scheme == "https" && data.host == "matrix.to" -> {
                val target = JidUtil.bare(data.toString())
                if (target.isNotBlank()) pendingJid.value = target
            }
        }
    }

    /**
     * FLAG_SECURE keeps the window out of screenshots, screen recordings and the recent-apps
     * thumbnail. It is applied here rather than in Compose so it is in place before the first
     * frame, and it is updated live when the security preference changes.
     */
    private fun applyScreenshotPolicy(enabled: Boolean) {
        if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    companion object {
        const val EXTRA_OPEN_CHAT = "openChatId"

        /** Chat the running UI should open next; consumed by WardApp. */
        val pendingChatId = MutableStateFlow<Long?>(null)
        val pendingJid = MutableStateFlow<String?>(null)
    }
}
