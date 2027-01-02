package com.dev.hearth.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlaylistAddCheck
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dev.hearth.BuildConfig

private enum class SettingsSheetKind {
    DISCOVERY,
    NODES,
    PORTAINER,
    DNS,
    OPENWRT_SSH,
    APPEARANCE,
    ALERTS,
    SECURITY,
    BACKUP,
    CHANGELOG,
    ABOUT,
}

@Composable
fun SettingsTab(
    state: HearthUiState,
    vm: HearthViewModel,
) {
    var activeSheet by remember { mutableStateOf<SettingsSheetKind?>(null) }
    val cfg = state.config
    val sec = state.secrets

    val nodeCount = listOf(cfg.ontUrl, cfg.switchUrl, cfg.openWrtWebUrl, cfg.armbianWebUrl, cfg.glancesUrl).count { it.isNotBlank() }
    val dnsCount = listOf(cfg.piholeUrl, cfg.adGuardUrl).count { it.isNotBlank() }
    val portainerStatus = if (cfg.portainerUrl.isNotBlank() && sec.portainerApiKey.isNotBlank()) "Configured" else "Not set"
    val discoveryStatus = when {
        state.scanning -> "Scanning..."
        state.scanCandidates.isNotEmpty() -> "${state.scanCandidates.size} found"
        else -> "Scan Wi-Fi subnet"
    }
    val openWrtSshStatus = buildList {
        if (cfg.openWrtUbusUrl.isNotBlank() && sec.openWrtPassword.isNotBlank()) add("ubus")
        if (sec.armbianSshPassword.isNotBlank() || sec.armbianSshPrivateKey.isNotBlank()) add("Armbian")
        if (sec.openWrtPassword.isNotBlank() || sec.openWrtSshPrivateKey.isNotBlank()) add("OpenWrt")
    }.ifEmpty { listOf("Not set") }.joinToString(" · ")

    val paletteLabel = if (state.dynamicColor) "Material You" else "Warm Hearth"
    val alertsStatus = if (!state.notificationSettings.anyEnabled) {
        "Off"
    } else {
        val parts = buildList {
            if (state.notificationSettings.dockerUpdatesEnabled) add("Docker")
            if (state.notificationSettings.dhcpNewDeviceEnabled) add("DHCP")
            if (state.notificationSettings.nodeDownEnabled) add("Nodes")
        }
        val iv = state.notificationSettings.intervalMinutes
        val ivText = if (iv >= 60) "${iv / 60}h" else "${iv}m"
        "${parts.joinToString(", ")} · $ivText"
    }
    val lockStatus = if (!state.appLockSettings.enabled) {
        "Off"
    } else {
        val delayText = when (state.appLockSettings.autoLockSeconds) {
            0 -> "Now"
            60 -> "1m"
            else -> "5m"
        }
        "On · $delayText"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        SectionLabel("Services", modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))
        OpsPanel {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                SettingsNavRow(
                    icon = Icons.Rounded.PlaylistAddCheck,
                    title = "Setup wizard",
                    subtitle = "Guided scan, URLs, credentials, and alerts",
                    highlight = true,
                    onClick = vm::openSetupWizard,
                )
                SettingsDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Radar,
                    title = "LAN discovery",
                    subtitle = discoveryStatus,
                    onClick = { activeSheet = SettingsSheetKind.DISCOVERY },
                )
                SettingsDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Lan,
                    title = "Nodes & web UIs",
                    subtitle = "$nodeCount/5 configured",
                    onClick = { activeSheet = SettingsSheetKind.NODES },
                )
                SettingsDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Inventory2,
                    title = "Docker (Portainer)",
                    subtitle = portainerStatus,
                    onClick = { activeSheet = SettingsSheetKind.PORTAINER },
                )
                SettingsDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Dns,
                    title = "DNS servers",
                    subtitle = "$dnsCount/2 configured",
                    onClick = { activeSheet = SettingsSheetKind.DNS },
                )
                SettingsDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Terminal,
                    title = "OpenWrt & SSH",
                    subtitle = openWrtSshStatus,
                    onClick = { activeSheet = SettingsSheetKind.OPENWRT_SSH },
                )
            }
        }

        SectionLabel("Preferences")
        OpsPanel {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                SettingsNavRow(
                    icon = Icons.Rounded.Palette,
                    title = "Appearance",
                    subtitle = "${state.themePreference.label} · $paletteLabel",
                    onClick = { activeSheet = SettingsSheetKind.APPEARANCE },
                )
                SettingsDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Notifications,
                    title = "Alerts",
                    subtitle = alertsStatus,
                    onClick = { activeSheet = SettingsSheetKind.ALERTS },
                )
                SettingsDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Lock,
                    title = "Security & lock",
                    subtitle = lockStatus,
                    onClick = { activeSheet = SettingsSheetKind.SECURITY },
                )
                SettingsDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Save,
                    title = "Backup & restore",
                    subtitle = "AES-256-GCM encrypted file",
                    onClick = { activeSheet = SettingsSheetKind.BACKUP },
                )
            }
        }

        SectionLabel("About")
        OpsPanel {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                SettingsNavRow(
                    icon = Icons.Rounded.History,
                    title = "Changelog",
                    subtitle = "Release history · latest v${HearthChangelog.latestVersion}",
                    onClick = { activeSheet = SettingsSheetKind.CHANGELOG },
                )
                SettingsDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Info,
                    title = "Hearth",
                    subtitle = "v${BuildConfig.VERSION_NAME} · Keystore vault & notes",
                    onClick = { activeSheet = SettingsSheetKind.ABOUT },
                )
            }
        }

        Box(modifier = Modifier.height(20.dp + LocalBottomBarPadding.current))
    }

    when (activeSheet) {
        SettingsSheetKind.DISCOVERY -> LanDiscoverySheet(state, vm) { activeSheet = null }
        SettingsSheetKind.NODES -> NodesSettingsSheet(state, vm) { activeSheet = null }
        SettingsSheetKind.PORTAINER -> PortainerSettingsSheet(state, vm) { activeSheet = null }
        SettingsSheetKind.DNS -> DnsSettingsSheet(state, vm) { activeSheet = null }
        SettingsSheetKind.OPENWRT_SSH -> OpenWrtSshSettingsSheet(state, vm) { activeSheet = null }
        SettingsSheetKind.APPEARANCE -> AppearanceSettingsSheet(state, vm) { activeSheet = null }
        SettingsSheetKind.ALERTS -> AlertsSettingsSheet(state, vm) { activeSheet = null }
        SettingsSheetKind.SECURITY -> SecurityLockSettingsSheet(state, vm) { activeSheet = null }
        SettingsSheetKind.BACKUP -> BackupRestoreSheet(state, vm) { activeSheet = null }
        SettingsSheetKind.CHANGELOG -> ChangelogSettingsSheet { activeSheet = null }
        SettingsSheetKind.ABOUT -> AboutSettingsSheet { activeSheet = null }
        null -> Unit
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 68.dp, end = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    )
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    highlight: Boolean = false,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HearthIconBadge(
            icon = icon,
            containerColor = if (highlight) cs.primaryContainer else cs.surfaceContainerHigh,
            iconTint = if (highlight) cs.onPrimaryContainer else cs.primary,
            size = 40.dp,
            iconSize = 20.dp,
            cornerRadius = 12.dp,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = tabularStyle(MaterialTheme.typography.bodySmall),
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = cs.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun UrlField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        singleLine = true,
    )
}

@Composable
internal fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        label = { Text(label) },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        singleLine = true,
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (visible) "Hide $label" else "Show $label",
                )
            }
        },
    )
}
