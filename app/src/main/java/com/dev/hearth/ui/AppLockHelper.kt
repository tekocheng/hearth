package com.dev.hearth.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

object AppLockHelper {
    // Track in-flight system prompt so ConfirmDeviceCredentialActivity onStop() never triggers a relock loop.
    @Volatile
    var isAuthInFlight: Boolean = false
        private set

    // One-shot guard so opening Android's SAF file picker under "Now" auto-lock does not unmount the sheet and lose picked URIs.
    @Volatile
    var isExternalPickerInFlight: Boolean = false
        private set

    fun beginExternalPicker() {
        isExternalPickerInFlight = true
    }

    fun endExternalPicker() {
        isExternalPickerInFlight = false
    }

    fun canAuthenticate(context: Context): Boolean {
        val manager = BiometricManager.from(context)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            manager.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            ) == BiometricManager.BIOMETRIC_SUCCESS
        } else {
            val bioOk = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
                BiometricManager.BIOMETRIC_SUCCESS
            val keyguardOk = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
            bioOk || keyguardOk
        }
    }

    fun findFragmentActivity(context: Context): FragmentActivity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is FragmentActivity) return cur
            cur = cur.baseContext
        }
        return null
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onCanceled: () -> Unit = {},
    ) {
        if (!canAuthenticate(activity)) {
            onError("No biometric or device screen lock is set up on this phone.")
            return
        }
        isAuthInFlight = true
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    isAuthInFlight = false
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    isAuthInFlight = false
                    if (
                        errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    ) {
                        onCanceled()
                    } else {
                        onError(errString.toString().ifBlank { "Authentication failed." })
                    }
                }
            },
        )
        val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }
        runCatching {
            prompt.authenticate(builder.build())
        }.onFailure { err ->
            isAuthInFlight = false
            onError(err.message ?: "Unable to open authentication prompt.")
        }
    }

    fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    internal fun shouldRelock(
        enabled: Boolean,
        backgroundedAtMs: Long,
        nowMs: Long,
        autoLockSeconds: Int,
    ): Boolean {
        if (!enabled || backgroundedAtMs <= 0L) return false
        if (autoLockSeconds <= 0) return true
        // Fail closed if monotonic clock ever moves backwards.
        if (nowMs < backgroundedAtMs) return true
        return (nowMs - backgroundedAtMs) >= autoLockSeconds * 1000L
    }
}

@Composable
fun AppLockOverlay(
    errorMessage: String?,
    onUnlock: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        color = cs.background,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            OpsPanel(
                modifier = Modifier.widthIn(max = 360.dp),
                cornerRadius = 24.dp,
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HearthIconBadge(
                        icon = Icons.Rounded.Lock,
                        containerColor = cs.primaryContainer,
                        iconTint = cs.onPrimaryContainer,
                        size = 56.dp,
                        iconSize = 26.dp,
                        cornerRadius = 18.dp,
                    )
                    Text(
                        text = "Hearth is locked",
                        style = MaterialTheme.typography.headlineSmall,
                        color = cs.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "Unlock with biometrics or your device screen lock to view your servers.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    if (!errorMessage.isNullOrBlank()) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            textAlign = TextAlign.Center,
                        )
                    }
                    OpsPrimaryButton(
                        text = "Unlock",
                        icon = Icons.Rounded.Fingerprint,
                        onClick = onUnlock,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                    )
                }
            }
        }
    }
}
