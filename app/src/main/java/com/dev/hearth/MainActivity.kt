package com.dev.hearth

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import com.dev.hearth.data.model.ThemePreference
import com.dev.hearth.data.network.SshKeepAliveService
import com.dev.hearth.ui.AppLockHelper
import com.dev.hearth.ui.AppLockOverlay
import com.dev.hearth.ui.GitHubGateScreen
import com.dev.hearth.ui.HearthRoot
import com.dev.hearth.ui.HearthViewModel
import com.dev.hearth.ui.theme.HearthTheme

// FragmentActivity is required by androidx.biometric.BiometricPrompt.
class MainActivity : FragmentActivity() {
    private val vm: HearthViewModel by viewModels()
    private var autoPromptedForLock = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleNotificationIntent(intent)
        enableEdgeToEdge()
        setContent {
            val state by vm.uiState.collectAsState()
            val darkTheme = when (state.themePreference) {
                ThemePreference.SYSTEM -> isSystemInDarkTheme()
                ThemePreference.LIGHT -> false
                ThemePreference.DARK -> true
            }
            val blockWindow = state.appLockSettings.enabled && state.appLockSettings.blockScreenshots
            LaunchedEffect(blockWindow) {
                if (blockWindow) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            HearthTheme(
                darkTheme = darkTheme,
                dynamicColor = state.dynamicColor,
            ) {
                when {
                    !state.ownerVerified -> GitHubGateScreen(
                        busy = state.ownerVerifyBusy,
                        errorMessage = state.ownerVerifyError,
                        onVerify = vm::verifyOwnerToken,
                    )
                    state.isAppLocked -> AppLockOverlay(
                        errorMessage = state.appLockError,
                        onUnlock = ::promptUnlock,
                    )
                    else -> HearthRoot(state = state, vm = vm)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.onAppForeground(AppLockHelper.elapsedRealtimeMs())
        if (vm.uiState.value.ownerVerified && vm.uiState.value.isAppLocked && !autoPromptedForLock && !AppLockHelper.isAuthInFlight) {
            autoPromptedForLock = true
            // Post until the decor view attaches so cold-start BiometricPrompt always has a focused window.
            window.decorView.post {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                    vm.uiState.value.ownerVerified &&
                    vm.uiState.value.isAppLocked &&
                    !AppLockHelper.isAuthInFlight
                ) {
                    promptUnlock()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AppLockHelper.endExternalPicker()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !AppLockHelper.isAuthInFlight && !AppLockHelper.isExternalPickerInFlight) {
            vm.onAppBackground(AppLockHelper.elapsedRealtimeMs())
            autoPromptedForLock = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun promptUnlock() {
        if (AppLockHelper.isAuthInFlight) return
        AppLockHelper.authenticate(
            activity = this,
            title = "Unlock Hearth",
            subtitle = "Confirm your identity to access your servers.",
            onSuccess = {
                autoPromptedForLock = false
                vm.unlockApp()
            },
            onError = { message ->
                vm.setAppLockError(message)
            },
            onCanceled = {
                vm.setAppLockError(null)
            },
        )
    }

    private fun handleNotificationIntent(intent: Intent?) {
        when {
            intent?.getBooleanExtra(SshKeepAliveService.EXTRA_OPEN_TERMINAL, false) == true -> vm.selectTab(3)
            intent?.hasExtra(EXTRA_OPEN_TAB) == true -> {
                val tab = intent.getIntExtra(EXTRA_OPEN_TAB, -1)
                if (tab in 0..4) vm.selectTab(tab)
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_TAB = "extra_open_tab"
    }
}
