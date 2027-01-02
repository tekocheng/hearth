package com.dev.hearth.ui

import android.Manifest
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dev.hearth.BuildConfig
import com.dev.hearth.data.model.DeviceEndpointConfig
import com.dev.hearth.data.model.DiscoveryCandidate
import com.dev.hearth.data.model.DiscoveryTarget
import com.dev.hearth.data.model.NotificationSettings
import com.dev.hearth.data.model.SshAuthMode
import com.dev.hearth.data.model.SshKnownHost
import com.dev.hearth.data.model.SshProfile
import com.dev.hearth.data.model.ThemePreference
import com.dev.hearth.data.network.ArmbianSshClient
import com.dev.hearth.data.network.HearthMonitorWorker
import com.dev.hearth.data.storage.HearthBackupCodec
import com.dev.hearth.ui.theme.LocalLabSemanticColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsModalSheet(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
            if (footer != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                footer()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LanDiscoveryContent(
    state: HearthUiState,
    extraSubnet: String,
    onExtraSubnetChange: (String) -> Unit,
    currentConfig: DeviceEndpointConfig,
    onScan: () -> Unit,
    onCancel: () -> Unit,
    onFillEmpty: (DeviceEndpointConfig, Int) -> Unit,
    onUseCandidate: (DiscoveryCandidate) -> Unit,
    vm: HearthViewModel,
    showNetworkHint: Boolean = true,
    showDetail: Boolean = true,
    markAdded: Boolean = false,
) {
    OutlinedTextField(
        value = extraSubnet,
        onValueChange = onExtraSubnetChange,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        label = { Text("Extra subnet (optional)") },
        placeholder = { Text("192.168.100") },
        singleLine = true,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.scanning) {
            OpsOutlinedButton(text = "Cancel", onClick = onCancel)
        } else {
            OpsPrimaryButton(
                text = "Scan network",
                icon = Icons.Rounded.Radar,
                onClick = onScan,
            )
        }
        if (state.scanCandidates.isNotEmpty() && !state.scanning) {
            OpsOutlinedButton(
                text = "Fill empty fields",
                onClick = {
                    var updated = currentConfig
                    var appliedCount = 0
                    state.scanCandidates.forEach { cand ->
                        if (configFieldForTarget(updated, cand.target).isBlank()) {
                            updated = vm.applyCandidateToConfig(updated, cand)
                            appliedCount += 1
                        }
                    }
                    onFillEmpty(updated, appliedCount)
                },
            )
        }
    }
    OpsOverlayProgress(visible = state.scanning)
    if (showNetworkHint) {
        state.scanHint.subnetPrefix?.let { prefix ->
            val gw = state.scanHint.gatewayIpv4 ?: "-"
            val dnsText = state.scanHint.dnsServers.ifEmpty { listOf("-") }.joinToString(", ")
            Text(
                text = "$prefix.0/24 · gw $gw · dns $dnsText",
                style = tabularStyle(MaterialTheme.typography.labelSmall),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (state.scanStatus.isNotBlank()) {
        Text(state.scanStatus, style = MaterialTheme.typography.bodySmall)
    }
    state.scanError?.let { err ->
        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (state.scanCandidates.isNotEmpty()) {
        OpsPanel {
            state.scanCandidates.forEachIndexed { idx, cand ->
                if (idx > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
                val alreadySet = markAdded && configFieldForTarget(currentConfig, cand.target) == cand.url
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(cand.target.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            text = cand.url,
                            style = tabularStyle(MaterialTheme.typography.bodySmall),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (showDetail) {
                            Text(
                                text = cand.detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    OpsQuietButton(
                        text = if (alreadySet) "Added" else "Use",
                        color = if (alreadySet) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        onClick = { onUseCandidate(cand) },
                    )
                }
            }
        }
    }
}

private fun configFieldForTarget(cfg: DeviceEndpointConfig, target: DiscoveryTarget): String = when (target) {
    DiscoveryTarget.ONT -> cfg.ontUrl
    DiscoveryTarget.SWITCH -> cfg.switchUrl
    DiscoveryTarget.OPENWRT_WEB -> cfg.openWrtWebUrl
    DiscoveryTarget.OPENWRT_UBUS -> cfg.openWrtUbusUrl
    DiscoveryTarget.PORTAINER -> cfg.portainerUrl
    DiscoveryTarget.GLANCES -> cfg.glancesUrl
    DiscoveryTarget.PIHOLE -> cfg.piholeUrl
    DiscoveryTarget.ADGUARD -> cfg.adGuardUrl
}

@Composable
internal fun LanDiscoverySheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    var extraSubnet by remember { mutableStateOf("") }
    SettingsModalSheet(
        title = "LAN auto-discovery",
        subtitle = "Scans your Wi-Fi /24 subnet for hearth services. Existing URLs are kept unless you tap Use.",
        onDismiss = onDismiss,
    ) {
        LanDiscoveryContent(
            state = state,
            extraSubnet = extraSubnet,
            onExtraSubnetChange = { extraSubnet = it },
            currentConfig = state.config,
            onScan = { vm.startLanScan(extraSubnet) },
            onCancel = vm::cancelLanScan,
            onFillEmpty = { updated, count ->
                if (count > 0) vm.saveSettings(updated, state.secrets)
                else vm.postNotice("All matching fields are already filled.")
            },
            onUseCandidate = { cand ->
                vm.saveSettings(vm.applyCandidateToConfig(state.config, cand), state.secrets)
            },
            vm = vm,
        )
    }
}

@Composable
internal fun NodesSettingsSheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    var draft by remember(state.settingsRevision) { mutableStateOf(state.config) }
    val sem = LocalLabSemanticColors.current
    SettingsModalSheet(
        title = "Nodes & web UIs",
        subtitle = "Static URLs for reachability checks and Armbian metrics.",
        onDismiss = onDismiss,
        footer = {
            OpsPrimaryButton(
                text = "Save",
                onClick = {
                    vm.saveSettings(draft, state.secrets)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        UrlField(draft.ontUrl, { draft = draft.copy(ontUrl = it) }, "Huawei ONT URL", "http://<ont-ip>")
        TestRow("ont", "Test ONT", state.testingKey, state.testResults["ont"], sem.ok) {
            vm.testConnection("ont", draft, state.secrets)
        }
        UrlField(draft.switchUrl, { draft = draft.copy(switchUrl = it) }, "Ruijie RG-ES208GC URL", "http://<switch-ip>")
        TestRow("switch", "Test Switch", state.testingKey, state.testResults["switch"], sem.ok) {
            vm.testConnection("switch", draft, state.secrets)
        }
        UrlField(draft.openWrtWebUrl, { draft = draft.copy(openWrtWebUrl = it) }, "OpenWrt LuCI URL", "http://<openwrt-ip>")
        UrlField(draft.armbianWebUrl, { draft = draft.copy(armbianWebUrl = it) }, "Armbian host URL (optional)", "http://<armbian-ip>")
        UrlField(draft.glancesUrl, { draft = draft.copy(glancesUrl = it) }, "Glances URL", "http://<armbian-ip>:61208")
        TestRow("glances", "Test Glances", state.testingKey, state.testResults["glances"], sem.ok) {
            vm.testConnection("glances", draft, state.secrets)
        }
    }
}

@Composable
internal fun PortainerSettingsSheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    var draftConfig by remember(state.settingsRevision) { mutableStateOf(state.config) }
    var draftSecrets by remember(state.settingsRevision) { mutableStateOf(state.secrets) }
    var endpointIdText by remember(state.settingsRevision) {
        mutableStateOf(state.config.portainerEndpointId?.toString().orEmpty())
    }
    val sem = LocalLabSemanticColors.current

    fun mergedConfig() = draftConfig.copy(
        portainerEndpointId = endpointIdText.trim().toIntOrNull()?.takeIf { it > 0 },
    )

    SettingsModalSheet(
        title = "Docker (Portainer)",
        subtitle = "Connect with a Portainer CE API key (X-API-Key).",
        onDismiss = onDismiss,
        footer = {
            OpsPrimaryButton(
                text = "Save",
                onClick = {
                    vm.saveSettings(mergedConfig(), draftSecrets)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        UrlField(draftConfig.portainerUrl, { draftConfig = draftConfig.copy(portainerUrl = it) }, "Portainer URL", "http://<armbian-ip>:9000")
        SecretField(draftSecrets.portainerApiKey, { draftSecrets = draftSecrets.copy(portainerApiKey = it) }, "API Key (X-API-Key)")
        OutlinedTextField(
            value = endpointIdText,
            onValueChange = { endpointIdText = it.filter(Char::isDigit) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            label = { Text("Endpoint ID (optional, blank = auto)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
        )
        TestRow("portainer", "Test Portainer", state.testingKey, state.testResults["portainer"], sem.ok) {
            vm.testConnection("portainer", mergedConfig(), draftSecrets)
        }
    }
}

@Composable
internal fun DnsSettingsSheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    var draftConfig by remember(state.settingsRevision) { mutableStateOf(state.config) }
    var draftSecrets by remember(state.settingsRevision) { mutableStateOf(state.secrets) }
    val sem = LocalLabSemanticColors.current
    SettingsModalSheet(
        title = "DNS servers",
        subtitle = "Pi-hole v6 (personal) and AdGuard Home (family).",
        onDismiss = onDismiss,
        footer = {
            OpsPrimaryButton(
                text = "Save",
                onClick = {
                    vm.saveSettings(draftConfig, draftSecrets)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        Text("Pi-hole v6", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        UrlField(draftConfig.piholeUrl, { draftConfig = draftConfig.copy(piholeUrl = it) }, "Pi-hole v6 URL", "http://<pihole-ip>:8080")
        SecretField(draftSecrets.piholePassword, { draftSecrets = draftSecrets.copy(piholePassword = it) }, "Pi-hole v6 App Password")
        TestRow("pihole", "Test Pi-hole v6", state.testingKey, state.testResults["pihole"], sem.ok) {
            vm.testConnection("pihole", draftConfig, draftSecrets)
        }
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
        Text("AdGuard Home", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        UrlField(draftConfig.adGuardUrl, { draftConfig = draftConfig.copy(adGuardUrl = it) }, "AdGuard Home URL", "http://<adguard-ip>:8085")
        OutlinedTextField(
            value = draftConfig.adGuardUsername,
            onValueChange = { draftConfig = draftConfig.copy(adGuardUsername = it) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            label = { Text("AdGuard Home username") },
            singleLine = true,
        )
        SecretField(draftSecrets.adGuardPassword, { draftSecrets = draftSecrets.copy(adGuardPassword = it) }, "AdGuard Home password")
        TestRow("adguard", "Test AdGuard Home", state.testingKey, state.testResults["adguard"], sem.ok) {
            vm.testConnection("adguard", draftConfig, draftSecrets)
        }
    }
}

@Composable
internal fun OpenWrtSshSettingsSheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    var draftConfig by remember(state.settingsRevision) { mutableStateOf(state.config) }
    var draftSecrets by remember(state.settingsRevision) { mutableStateOf(state.secrets) }
    var showArmbianKey by remember { mutableStateOf(false) }
    var showOpenWrtKey by remember { mutableStateOf(false) }
    var pickKeyTarget by remember { mutableStateOf(SshProfile.ARMBIAN) }
    val context = LocalContext.current
    val sem = LocalLabSemanticColors.current

    val pickKeyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > ArmbianSshClient.MAX_KEY_FILE_BYTES) {
                        throw java.io.IOException("Key file exceeds 64 KB.")
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: throw java.io.IOException("Unable to read key file.")
            val text = bytes.toString(Charsets.UTF_8).trim()
            if (!ArmbianSshClient.looksLikePrivateKey(text)) {
                throw java.io.IOException("Not a valid OpenSSH/PEM private key (do not pick a .pub file).")
            }
            draftSecrets = if (pickKeyTarget == SshProfile.OPENWRT) {
                draftSecrets.copy(openWrtSshPrivateKey = text)
            } else {
                draftSecrets.copy(armbianSshPrivateKey = text)
            }
            vm.postNotice("${pickKeyTarget.label} key loaded (${ArmbianSshClient.summarizePrivateKey(text)}). Tap Save to encrypt.")
        }.onFailure { err ->
            vm.postNotice(err.message ?: "Failed to read key file.")
        }
    }

    val armbianFallback = ArmbianSshClient.fallbackUrlFor(SshProfile.ARMBIAN, draftConfig)
    val armbianHostPort = remember(draftConfig.armbianSshTarget, armbianFallback) {
        runCatching { ArmbianSshClient.parseTarget(draftConfig.armbianSshTarget, armbianFallback).hostPortKey }.getOrNull()
    }
    val owFallback = ArmbianSshClient.fallbackUrlFor(SshProfile.OPENWRT, draftConfig)
    val owHostPort = remember(draftConfig.openWrtSshTarget, owFallback) {
        runCatching { ArmbianSshClient.parseTarget(draftConfig.openWrtSshTarget, owFallback).hostPortKey }.getOrNull()
    }

    SettingsModalSheet(
        title = "OpenWrt & SSH",
        subtitle = "Router ubus credentials and built-in terminal SSH profiles.",
        onDismiss = onDismiss,
        footer = {
            OpsPrimaryButton(
                text = "Save",
                onClick = {
                    vm.saveSettings(draftConfig, draftSecrets)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        },
    ) {
        Text("OpenWrt ubus", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        UrlField(draftConfig.openWrtUbusUrl, { draftConfig = draftConfig.copy(openWrtUbusUrl = it) }, "OpenWrt ubus URL", "http://<openwrt-ip>/ubus")
        OutlinedTextField(
            value = draftConfig.openWrtUsername,
            onValueChange = { draftConfig = draftConfig.copy(openWrtUsername = it) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            label = { Text("OpenWrt username") },
            singleLine = true,
        )
        SecretField(draftSecrets.openWrtPassword, { draftSecrets = draftSecrets.copy(openWrtPassword = it) }, "OpenWrt password (ubus & SSH)")
        TestRow("openwrt", "Test OpenWrt ubus", state.testingKey, state.testResults["openwrt"], sem.ok) {
            vm.testConnection("openwrt", draftConfig, draftSecrets)
        }
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
        Text("Armbian SSH", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        SshProfileForm(
            targetLabel = "SSH target (blank = reuse Armbian IP)",
            targetPlaceholder = "root@192.168.1.10",
            targetValue = draftConfig.armbianSshTarget,
            onTargetChange = { draftConfig = draftConfig.copy(armbianSshTarget = it) },
            authMode = draftConfig.armbianSshAuthMode,
            onAuthModeChange = { draftConfig = draftConfig.copy(armbianSshAuthMode = it) },
            passwordValue = draftSecrets.armbianSshPassword,
            onPasswordChange = { draftSecrets = draftSecrets.copy(armbianSshPassword = it) },
            passwordLabel = "Armbian SSH password",
            passwordReuseHint = null,
            privateKeyValue = draftSecrets.armbianSshPrivateKey,
            onPrivateKeyChange = { draftSecrets = draftSecrets.copy(armbianSshPrivateKey = it) },
            privateKeyLabel = "OpenSSH private key",
            passphraseValue = draftSecrets.armbianSshKeyPassphrase,
            onPassphraseChange = { draftSecrets = draftSecrets.copy(armbianSshKeyPassphrase = it) },
            showKey = showArmbianKey,
            onToggleShowKey = { showArmbianKey = !showArmbianKey },
            onPickKeyFile = {
                pickKeyTarget = SshProfile.ARMBIAN
                AppLockHelper.beginExternalPicker()
                pickKeyLauncher.launch(arrayOf("*/*"))
            },
            testKey = "ssh",
            testLabel = "Test Armbian SSH",
            testingKey = state.testingKey,
            testResult = state.testResults["ssh"],
            okColor = sem.ok,
            onTest = { vm.testConnection("ssh", draftConfig, draftSecrets) },
            pinnedKey = armbianHostPort?.let { state.sshKnownHosts[it] },
            onResetHostKey = vm::requestResetSshHostKey,
        )
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
        Text("OpenWrt SSH", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        SshProfileForm(
            targetLabel = "OpenWrt SSH target (blank = reuse OpenWrt IP)",
            targetPlaceholder = "root@192.168.1.1",
            targetValue = draftConfig.openWrtSshTarget,
            onTargetChange = { draftConfig = draftConfig.copy(openWrtSshTarget = it) },
            authMode = draftConfig.openWrtSshAuthMode,
            onAuthModeChange = { draftConfig = draftConfig.copy(openWrtSshAuthMode = it) },
            passwordValue = null,
            onPasswordChange = null,
            passwordLabel = null,
            passwordReuseHint = "Password mode reuses the OpenWrt password above.",
            privateKeyValue = draftSecrets.openWrtSshPrivateKey,
            onPrivateKeyChange = { draftSecrets = draftSecrets.copy(openWrtSshPrivateKey = it) },
            privateKeyLabel = "OpenWrt OpenSSH private key",
            passphraseValue = draftSecrets.openWrtSshKeyPassphrase,
            onPassphraseChange = { draftSecrets = draftSecrets.copy(openWrtSshKeyPassphrase = it) },
            showKey = showOpenWrtKey,
            onToggleShowKey = { showOpenWrtKey = !showOpenWrtKey },
            onPickKeyFile = {
                pickKeyTarget = SshProfile.OPENWRT
                AppLockHelper.beginExternalPicker()
                pickKeyLauncher.launch(arrayOf("*/*"))
            },
            testKey = "ssh_openwrt",
            testLabel = "Test OpenWrt SSH",
            testingKey = state.testingKey,
            testResult = state.testResults["ssh_openwrt"],
            okColor = sem.ok,
            onTest = { vm.testConnection("ssh_openwrt", draftConfig, draftSecrets) },
            pinnedKey = owHostPort?.let { state.sshKnownHosts[it] },
            onResetHostKey = vm::requestResetSshHostKey,
        )
    }
}

@Composable
internal fun AppearanceSettingsSheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    SettingsModalSheet(
        title = "Appearance",
        subtitle = "Theme mode and Material You wallpaper colors.",
        onDismiss = onDismiss,
    ) {
        OpsSegmentedSwitch(
            items = ThemePreference.entries,
            selectedItem = state.themePreference,
            labelOf = { it.label },
            onSelect = vm::setThemePreference,
        )
        SettingsToggleRow(
            title = "Dynamic color (Material You)",
            subtitle = "Applies across all tabs including Terminal. Off uses Warm Hearth (Ember & Stone).",
            checked = state.dynamicColor,
            onCheckedChange = vm::setDynamicColor,
        )
    }
}

@Composable
internal fun AlertsSettingsSheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    var pendingNotifUpdate by remember { mutableStateOf<((NotificationSettings) -> NotificationSettings)?>(null) }
    val context = LocalContext.current
    val notif = state.notificationSettings

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val applyUpdate = pendingNotifUpdate
        pendingNotifUpdate = null
        if (granted && applyUpdate != null) {
            vm.updateNotificationSettings(applyUpdate(state.notificationSettings))
        } else if (!granted) {
            vm.postNotice("Notification permission denied. Enable it in App Info > Hearth > Notifications.")
        }
    }

    fun applyNotifChange(transform: (NotificationSettings) -> NotificationSettings) {
        val next = transform(state.notificationSettings)
        val turningOn = next.anyEnabled && !state.notificationSettings.anyEnabled
        if (turningOn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !HearthMonitorWorker.canPostNotifications(context)) {
            pendingNotifUpdate = transform
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.updateNotificationSettings(next)
        }
    }

    SettingsModalSheet(
        title = "Background alerts",
        subtitle = "WorkManager checks run with separate notification channels per event.",
        onDismiss = onDismiss,
    ) {
        SettingsToggleRow(
            title = "Docker image updates",
            subtitle = "Throttled to at most every 6h to avoid registry rate limits.",
            checked = notif.dockerUpdatesEnabled,
            onCheckedChange = { on -> applyNotifChange { it.copy(dockerUpdatesEnabled = on) } },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        SettingsToggleRow(
            title = "New DHCP devices",
            subtitle = "Alerts once per unknown MAC on OpenWrt. First run seeds silently.",
            checked = notif.dhcpNewDeviceEnabled,
            onCheckedChange = { on -> applyNotifChange { it.copy(dhcpNewDeviceEnabled = on) } },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        SettingsToggleRow(
            title = "Node offline alerts",
            subtitle = "Skipped when all configured nodes drop together (off LAN).",
            checked = notif.nodeDownEnabled,
            onCheckedChange = { on -> applyNotifChange { it.copy(nodeDownEnabled = on) } },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        Text(
            text = "Check interval",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OpsSegmentedSwitch(
            items = listOf(15, 30, 60, 360),
            selectedItem = if (notif.intervalMinutes in listOf(15, 30, 60, 360)) notif.intervalMinutes else 60,
            labelOf = { m -> if (m >= 60) "${m / 60}h" else "${m}m" },
            onSelect = { m -> vm.updateNotificationSettings(notif.copy(intervalMinutes = m)) },
        )
    }
}

@Composable
internal fun SecurityLockSettingsSheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lock = state.appLockSettings
    SettingsModalSheet(
        title = "Security & lock",
        subtitle = "Optional device authentication and screenshot protection.",
        onDismiss = onDismiss,
    ) {
        SettingsToggleRow(
            title = "App lock",
            subtitle = "Require biometrics or your device screen lock to open Hearth.",
            checked = lock.enabled,
            onCheckedChange = { enable ->
                val activity = AppLockHelper.findFragmentActivity(context)
                if (enable) {
                    if (!AppLockHelper.canAuthenticate(context)) {
                        vm.postNotice("Set up biometrics or a screen lock in Android Settings first.")
                    } else if (activity == null) {
                        vm.postNotice("Unable to open device authentication prompt.")
                    } else {
                        AppLockHelper.authenticate(
                            activity = activity,
                            title = "Enable app lock",
                            subtitle = "Confirm your identity to lock Hearth.",
                            onSuccess = { vm.updateAppLockSettings(lock.copy(enabled = true)) },
                            onError = vm::postNotice,
                        )
                    }
                } else {
                    if (!AppLockHelper.canAuthenticate(context) || activity == null) {
                        vm.updateAppLockSettings(lock.copy(enabled = false))
                    } else {
                        AppLockHelper.authenticate(
                            activity = activity,
                            title = "Disable app lock",
                            subtitle = "Confirm your identity to turn off Hearth app lock.",
                            onSuccess = { vm.updateAppLockSettings(lock.copy(enabled = false)) },
                            onError = vm::postNotice,
                        )
                    }
                }
            },
        )
        if (lock.enabled) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            SettingsToggleRow(
                title = "Block screenshots & recents",
                subtitle = "Sets FLAG_SECURE to hide server details from capture.",
                checked = lock.blockScreenshots,
                onCheckedChange = { on -> vm.updateAppLockSettings(lock.copy(blockScreenshots = on)) },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Text(
                text = "Auto-lock after leaving app",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OpsSegmentedSwitch(
                items = listOf(0, 60, 300),
                selectedItem = if (lock.autoLockSeconds in listOf(0, 60, 300)) lock.autoLockSeconds else 0,
                labelOf = { sec ->
                    when (sec) {
                        0 -> "Now"
                        60 -> "1m"
                        else -> "5m"
                    }
                },
                onSelect = { sec -> vm.updateAppLockSettings(lock.copy(autoLockSeconds = sec)) },
            )
        }
    }
}

@Composable
internal fun BackupRestoreSheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var exportPass by remember { mutableStateOf("") }
    var exportPassConfirm by remember { mutableStateOf("") }
    var pendingExportPass by remember { mutableStateOf<String?>(null) }
    var exportError by remember { mutableStateOf<String?>(null) }

    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    var restoreFileName by remember { mutableStateOf("") }
    var restorePass by remember { mutableStateOf("") }
    var restoreError by remember { mutableStateOf<String?>(null) }
    var confirmingRestore by remember { mutableStateOf(false) }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val pass = pendingExportPass
        pendingExportPass = null
        if (uri != null && pass != null) {
            vm.exportBackup(context.contentResolver, uri, pass)
            exportPass = ""
            exportPassConfirm = ""
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        restoreUri = uri
        restoreError = null
        confirmingRestore = false
        restoreFileName = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull().orEmpty().ifBlank { "Selected backup file" }
    }

    SettingsModalSheet(
        title = "Backup & restore",
        subtitle = "Encrypted with PBKDF2-SHA256 + AES-256-GCM.",
        onDismiss = onDismiss,
    ) {
        Text(
            text = "Includes URLs, credentials, SSH keys, pinned host keys, SSH history, appearance, font size, alerts, and lock settings. The GitHub owner check still runs on fresh installs.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        Text("Export backup", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        SecretField(
            value = exportPass,
            onValueChange = {
                exportPass = it
                exportError = null
            },
            label = "Passphrase (min ${HearthBackupCodec.MIN_PASSPHRASE_LENGTH} chars)",
        )
        SecretField(
            value = exportPassConfirm,
            onValueChange = {
                exportPassConfirm = it
                exportError = null
            },
            label = "Confirm passphrase",
        )
        exportError?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        OpsPrimaryButton(
            text = if (state.backupBusy) "Working..." else "Export encrypted backup",
            enabled = !state.backupBusy,
            onClick = {
                when {
                    exportPass.length < HearthBackupCodec.MIN_PASSPHRASE_LENGTH ->
                        exportError = "Passphrase must be at least ${HearthBackupCodec.MIN_PASSPHRASE_LENGTH} characters."
                    exportPass != exportPassConfirm ->
                        exportError = "Passphrases do not match."
                    else -> {
                        exportError = null
                        pendingExportPass = exportPass
                        AppLockHelper.beginExternalPicker()
                        createBackupLauncher.launch("hearth-backup-${java.time.LocalDate.now()}.hearthbackup")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        Text("Restore backup", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        OpsOutlinedButton(
            text = if (restoreUri == null) "Choose backup file" else "Change file",
            icon = Icons.Rounded.FileOpen,
            enabled = !state.backupBusy,
            onClick = {
                AppLockHelper.beginExternalPicker()
                openBackupLauncher.launch(arrayOf("*/*"))
            },
        )
        if (restoreUri != null) {
            Text(
                text = restoreFileName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            SecretField(
                value = restorePass,
                onValueChange = {
                    restorePass = it
                    restoreError = null
                    confirmingRestore = false
                },
                label = "Backup passphrase",
            )
            Text(
                text = "Restoring replaces current endpoints, secrets, SSH keys, and preferences.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            restoreError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (confirmingRestore) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OpsOutlinedButton(
                        text = "Cancel",
                        enabled = !state.backupBusy,
                        onClick = { confirmingRestore = false },
                        modifier = Modifier.weight(1f),
                    )
                    OpsPrimaryButton(
                        text = if (state.backupBusy) "Restoring..." else "Overwrite now",
                        enabled = !state.backupBusy,
                        onClick = {
                            val targetUri = restoreUri ?: return@OpsPrimaryButton
                            val pass = restorePass
                            restorePass = ""
                            confirmingRestore = false
                            restoreUri = null
                            restoreFileName = ""
                            vm.restoreBackup(context.contentResolver, targetUri, pass)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                OpsOutlinedButton(
                    text = if (state.backupBusy) "Working..." else "Restore backup",
                    enabled = !state.backupBusy,
                    onClick = {
                        if (restorePass.length < HearthBackupCodec.MIN_PASSPHRASE_LENGTH) {
                            restoreError = "Enter the backup passphrase (min ${HearthBackupCodec.MIN_PASSPHRASE_LENGTH} chars)."
                        } else {
                            restoreError = null
                            confirmingRestore = true
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
internal fun ChangelogSettingsSheet(onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    SettingsModalSheet(
        title = "Changelog",
        subtitle = "Installed v${BuildConfig.VERSION_NAME}",
        onDismiss = onDismiss,
    ) {
        HearthChangelog.releases.forEach { release ->
            val isCurrent = HearthChangelog.matchesInstalledVersion(release.version, BuildConfig.VERSION_NAME)
            OpsPanel {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "v${release.version}",
                                style = tabularStyle(MaterialTheme.typography.titleMedium),
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isCurrent) {
                                OpsTag(
                                    label = "Current",
                                    color = cs.onPrimaryContainer,
                                    containerColor = cs.primaryContainer,
                                )
                            }
                        }
                        Text(
                            text = release.date,
                            style = tabularStyle(MaterialTheme.typography.labelSmall),
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        release.changes.forEach { item ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                OpsStatusDot(
                                    color = if (isCurrent) cs.primary else cs.outline,
                                    size = 6.dp,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                                Text(
                                    text = item,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AboutSettingsSheet(onDismiss: () -> Unit) {
    val notes = listOf(
        "Secrets are encrypted with Android Keystore AES-256-GCM (cloud backups disabled).",
        "Plain HTTP is restricted to private LAN IPs, .lan/.home.arpa, or Tailscale.",
        "Pi-hole v6 requires an App Password when 2FA is enabled. Update Pi-hole and AdGuard separately.",
        "SSH credentials are encrypted via Keystore and host keys are pinned with TOFU.",
        "First-run GitHub owner token is discarded immediately after verifying ownership.",
    )
    SettingsModalSheet(
        title = "About Hearth",
        subtitle = "Version ${BuildConfig.VERSION_NAME}",
        onDismiss = onDismiss,
    ) {
        OpsPanel {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                notes.forEachIndexed { idx, line ->
                    if (idx > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    }
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SshProfileForm(
    targetLabel: String,
    targetPlaceholder: String,
    targetValue: String,
    onTargetChange: (String) -> Unit,
    authMode: SshAuthMode,
    onAuthModeChange: (SshAuthMode) -> Unit,
    passwordValue: String?,
    onPasswordChange: ((String) -> Unit)?,
    passwordLabel: String?,
    passwordReuseHint: String?,
    privateKeyValue: String,
    onPrivateKeyChange: (String) -> Unit,
    privateKeyLabel: String,
    passphraseValue: String,
    onPassphraseChange: (String) -> Unit,
    showKey: Boolean,
    onToggleShowKey: () -> Unit,
    onPickKeyFile: () -> Unit,
    testKey: String,
    testLabel: String,
    testingKey: String?,
    testResult: String?,
    okColor: Color,
    onTest: () -> Unit,
    pinnedKey: SshKnownHost?,
    onResetHostKey: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = targetValue,
            onValueChange = onTargetChange,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            label = { Text(targetLabel) },
            placeholder = { Text(targetPlaceholder) },
            singleLine = true,
        )
        OpsSegmentedSwitch(
            items = SshAuthMode.entries,
            selectedItem = authMode,
            labelOf = { it.label },
            onSelect = onAuthModeChange,
        )
        if (authMode == SshAuthMode.PASSWORD) {
            if (passwordValue != null && onPasswordChange != null && passwordLabel != null) {
                SecretField(
                    value = passwordValue,
                    onValueChange = onPasswordChange,
                    label = passwordLabel,
                )
            } else if (passwordReuseHint != null) {
                Text(
                    text = passwordReuseHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Text(
                text = "Key status: ${ArmbianSshClient.summarizePrivateKey(privateKeyValue)}",
                style = MaterialTheme.typography.bodySmall,
                color = if (privateKeyValue.isNotBlank()) okColor else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OpsOutlinedButton(
                    text = "Pick key file",
                    icon = Icons.Rounded.FileOpen,
                    onClick = onPickKeyFile,
                )
                OpsOutlinedButton(
                    text = if (showKey) "Hide" else "Paste / view",
                    onClick = onToggleShowKey,
                )
                if (privateKeyValue.isNotBlank()) {
                    OpsQuietButton(
                        text = "Remove key",
                        color = MaterialTheme.colorScheme.error,
                        onClick = { onPrivateKeyChange("") },
                    )
                }
            }
            if (showKey) {
                OutlinedTextField(
                    value = privateKeyValue,
                    onValueChange = onPrivateKeyChange,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp),
                    shape = RoundedCornerShape(14.dp),
                    label = { Text(privateKeyLabel) },
                    placeholder = { Text("-----BEGIN OPENSSH PRIVATE KEY-----") },
                    maxLines = 8,
                )
            }
            SecretField(
                value = passphraseValue,
                onValueChange = onPassphraseChange,
                label = "Key passphrase (optional)",
            )
        }
        TestRow(testKey, testLabel, testingKey, testResult, okColor, onTest)
        if (pinnedKey != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Pinned host key (${pinnedKey.keyType})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        pinnedKey.sha256,
                        style = tabularStyle(MaterialTheme.typography.bodySmall),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OpsQuietButton(
                    text = "Reset",
                    color = MaterialTheme.colorScheme.error,
                    onClick = { onResetHostKey(pinnedKey.hostPort) },
                )
            }
        }
    }
}

@Composable
private fun TestRow(
    key: String,
    label: String,
    testingKey: String?,
    result: String?,
    okColor: Color,
    onTest: () -> Unit,
) {
    val isTesting = testingKey == key
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        OpsOutlinedButton(
            text = if (isTesting) "Testing..." else label,
            enabled = testingKey == null,
            onClick = onTest,
        )
        if (!result.isNullOrBlank()) {
            val isOk = result.startsWith("OK:")
            Text(
                text = result,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = if (isOk) okColor else MaterialTheme.colorScheme.error,
            )
        }
    }
}
