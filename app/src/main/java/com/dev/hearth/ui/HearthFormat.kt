package com.dev.hearth.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.net.toUri
import com.dev.hearth.data.network.ArmbianSshClient
import com.dev.hearth.data.network.LabHttp
import java.io.IOException
import java.util.Locale

object HearthFormat {
    fun formatCount(value: Long): String =
        String.format(Locale.US, "%,d", value)

    fun formatPercent(value: Double): String =
        String.format(Locale.US, "%.1f%%", value)

    fun formatMs(value: Double): String =
        String.format(Locale.US, "%.1f ms", value)

    fun formatBytesGb(bytes: Long): String {
        if (bytes <= 0L) return "0 GB"
        val gb = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f GB", gb)
    }

    fun formatBytesCompact(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format(Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.0f MB", mb)
        }
    }

    fun buildContainerWebUrl(portainerUrl: String, port: Int): String? {
        if (port !in 1..65535) return null
        val host = runCatching { LabHttp.normalizeWebUrl(portainerUrl).host }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return null
        val scheme = if (port == 443 || port == 8443 || port == 9443) "https" else "http"
        return if ((scheme == "http" && port == 80) || (scheme == "https" && port == 443)) {
            "$scheme://$host"
        } else {
            "$scheme://$host:$port"
        }
    }

    fun formatTemp(celsius: Double): String =
        String.format(Locale.US, "%.1f °C", celsius)

    fun formatLeaseDuration(seconds: Long?): String {
        if (seconds == null) return "Static"
        if (seconds <= 0L) return "Expired"
        val hours = seconds / 3600L
        val mins = (seconds % 3600L) / 60L
        return when {
            hours >= 24L -> "${hours / 24L}d ${hours % 24L}h"
            hours > 0L -> "${hours}h ${mins}m"
            mins > 0L -> "${mins}m"
            else -> "${seconds}s"
        }
    }

    fun formatUptime(seconds: Long?): String {
        if (seconds == null) return "-"
        if (seconds < 60L) return "<1m"
        val hours = seconds / 3600L
        val mins = (seconds % 3600L) / 60L
        return when {
            hours >= 24L -> "${hours / 24L}d ${hours % 24L}h"
            hours > 0L -> "${hours}h ${mins}m"
            else -> "${mins}m"
        }
    }

    fun buildSshUri(rawTarget: String, fallbackUrl: String): String {
        val parsed = ArmbianSshClient.parseTarget(rawTarget, fallbackUrl)
        val hasExplicitUser = rawTarget.trim().contains('@')
        val hostPart = if (parsed.port == 22) parsed.host else "${parsed.host}:${parsed.port}"
        return if (hasExplicitUser) "ssh://${parsed.user}@$hostPart" else "ssh://$hostPart"
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun openSshClient(context: Context, rawTarget: String, fallbackUrl: String): Result<Unit> = runCatching {
        val sshUri = buildSshUri(rawTarget, fallbackUrl)
        val intent = Intent(Intent.ACTION_VIEW, sshUri.toUri()).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            throw IOException("No SSH client app installed (e.g. ConnectBot or Termius).")
        }
    }

    fun openInCustomTab(context: Context, rawUrl: String): Result<Unit> = runCatching {
        val validated = LabHttp.normalizeWebUrl(rawUrl)
        val intent = Intent(Intent.ACTION_VIEW, validated.toString().toUri()).apply {
            putExtras(Bundle().apply {
                putBinder("android.support.customtabs.extra.SESSION", null)
            })
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
