package com.dev.kura

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.dev.kura.data.model.ThemePreference
import com.dev.kura.data.network.SshKeepAliveService
import com.dev.kura.ui.HomelabRoot
import com.dev.kura.ui.HomelabViewModel
import com.dev.kura.ui.theme.HomelabTheme

class MainActivity : ComponentActivity() {
    private val vm: HomelabViewModel by viewModels()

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
            HomelabTheme(
                darkTheme = darkTheme,
                dynamicColor = state.dynamicColor,
            ) {
                HomelabRoot(state = state, vm = vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleNotificationIntent(intent)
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
