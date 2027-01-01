package com.dev.kura.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.PlaylistAddCheck
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dev.kura.data.model.DiscoveryTarget
import com.dev.kura.data.model.NotificationSettings
import com.dev.kura.data.model.SshAuthMode
import com.dev.kura.data.model.SshKnownHost
import com.dev.kura.data.model.SshProfile
import com.dev.kura.data.model.ThemePreference
import com.dev.kura.data.network.ArmbianSshClient
import com.dev.kura.data.network.HomelabMonitorWorker
import com.dev.kura.ui.theme.LocalLabSemanticColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsTab(
    state: HomelabUiState,
    vm: HomelabViewModel,
) {
    var draftConfig by remember(state.settingsRevision) { mutableStateOf(state.config) }
    var draftSecrets by remember(state.settingsRevision) { mutableStateOf(state.secrets) }
    var endpointIdText by remember(state.settingsRevision) {
        mutableStateOf(state.config.portainerEndpointId?.toString().orEmpty())
    }
    var extraSubnet by remember { mutableStateOf("") }
    var showArmbianKey by remember { mutableStateOf(false) }
    var showOpenWrtKey by remember { mutableStateOf(false) }
    var pickKeyTarget by remember { mutableStateOf(SshProfile.ARMBIAN) }
    var pendingNotifUpdate by remember { mutableStateOf<((NotificationSettings) -> NotificationSettings)?>(null) }
    val context = LocalContext.current
    val sem = LocalLabSemanticColors.current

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
        if (turningOn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !HomelabMonitorWorker.canPostNotifications(context)) {
            pendingNotifUpdate = transform
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.updateNotificationSettings(next)
        }
    }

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

    fun currentDraftConfig() = draftConfig.copy(
        portainerEndpointId = endpointIdText.trim().toIntOrNull()?.takeIf { it > 0 },
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        SectionLabel("Quick Setup")
        OpsPanel {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Setup wizard", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Scan LAN, review URLs, add credentials, and enable alerts step by step.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OpsOutlinedButton(
                    text = "Open",
                    icon = Icons.Rounded.PlaylistAddCheck,
                    onClick = vm::openSetupWizard,
                )
            }
        }

        SectionLabel("LAN Auto-Discovery")
        OpsPanel(loading = state.scanning) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Scans your active Wi-Fi /24 subnet in parallel (ports 80, 443, 3000, 8080, 8085, 8443, 9000, 9443, 61208). Existing URLs are not overwritten automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = extraSubnet,
                    onValueChange = { extraSubnet = it },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    label = { Text("Extra subnet (optional)") },
                    placeholder = { Text("192.168.100") },
                    singleLine = true,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.scanning) {
                        OpsOutlinedButton(text = "Cancel", onClick = vm::cancelLanScan)
                    } else {
                        OpsPrimaryButton(
                            text = "Scan network",
                            icon = Icons.Rounded.Radar,
                            onClick = { vm.startLanScan(extraSubnet) },
                        )
                    }
                    if (state.scanCandidates.isNotEmpty() && !state.scanning) {
                        OpsOutlinedButton(
                            text = "Fill empty fields",
                            onClick = {
                                var updated = currentDraftConfig()
                                var appliedCount = 0
                                state.scanCandidates.forEach { cand ->
                                    val isEmpty = when (cand.target) {
                                        DiscoveryTarget.ONT -> updated.ontUrl.isBlank()
                                        DiscoveryTarget.SWITCH -> updated.switchUrl.isBlank()
                                        DiscoveryTarget.OPENWRT_WEB -> updated.openWrtWebUrl.isBlank()
                                        DiscoveryTarget.OPENWRT_UBUS -> updated.openWrtUbusUrl.isBlank()
                                        DiscoveryTarget.PORTAINER -> updated.portainerUrl.isBlank()
                                        DiscoveryTarget.GLANCES -> updated.glancesUrl.isBlank()
                                        DiscoveryTarget.PIHOLE -> updated.piholeUrl.isBlank()
                                        DiscoveryTarget.ADGUARD -> updated.adGuardUrl.isBlank()
                                    }
                                    if (isEmpty) {
                                        updated = vm.applyCandidateToConfig(updated, cand)
                                        appliedCount += 1
                                    }
                                }
                                draftConfig = updated
                                vm.postNotice(
                                    if (appliedCount > 0) "$appliedCount URL(s) added to draft. Fill credentials and tap Save."
                                    else "All matching fields are already filled.",
                                )
                            },
                        )
                    }
                }
                state.scanHint.subnetPrefix?.let { prefix ->
                    val gw = state.scanHint.gatewayIpv4 ?: "-"
                    val dnsText = state.scanHint.dnsServers.ifEmpty { listOf("-") }.joinToString(", ")
                    Text(
                        text = "$prefix.0/24 · gw $gw · dns $dnsText",
                        style = tabularStyle(MaterialTheme.typography.labelSmall),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.scanStatus.isNotBlank()) {
                    Text(state.scanStatus, style = MaterialTheme.typography.bodySmall)
                }
                state.scanError?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            state.scanCandidates.forEachIndexed { idx, cand ->
                HorizontalDivider(color = if (idx == 0) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(cand.target.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(cand.url, style = tabularStyle(MaterialTheme.typography.bodySmall), color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(cand.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    OpsQuietButton(
                        text = "Use",
                        color = MaterialTheme.colorScheme.primary,
                        onClick = {
                            draftConfig = vm.applyCandidateToConfig(currentDraftConfig(), cand)
                            vm.postNotice("${cand.target.label} added to draft. Tap Save.")
                        },
                    )
                }
            }
        }

        SectionLabel("Devices & Web UIs (Static IP)")
        OpsPanel {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UrlField(draftConfig.ontUrl, { draftConfig = draftConfig.copy(ontUrl = it) }, "Huawei ONT URL", "http://<ont-ip>")
                TestRow("ont", "Test ONT", state.testingKey, state.testResults["ont"], sem.ok) {
                    vm.testConnection("ont", currentDraftConfig(), draftSecrets)
                }
                UrlField(draftConfig.switchUrl, { draftConfig = draftConfig.copy(switchUrl = it) }, "Ruijie RG-ES208GC URL (eWeb)", "http://<switch-ip>")
                TestRow("switch", "Test Switch", state.testingKey, state.testResults["switch"], sem.ok) {
                    vm.testConnection("switch", currentDraftConfig(), draftSecrets)
                }
                UrlField(draftConfig.openWrtWebUrl, { draftConfig = draftConfig.copy(openWrtWebUrl = it) }, "OpenWrt LuCI URL", "http://<openwrt-ip>")
                UrlField(draftConfig.armbianWebUrl, { draftConfig = draftConfig.copy(armbianWebUrl = it) }, "Armbian Web UI URL (optional)", "http://<armbian-ip>")
                UrlField(draftConfig.glancesUrl, { draftConfig = draftConfig.copy(glancesUrl = it) }, "Glances URL (Armbian metrics)", "http://<armbian-ip>:61208")
                TestRow("glances", "Test Glances", state.testingKey, state.testResults["glances"], sem.ok) {
                    vm.testConnection("glances", currentDraftConfig(), draftSecrets)
                }
            }
        }

        SectionLabel("Armbian SSH (Built-in Terminal)")
        OpsPanel {
            val armbianFallback = ArmbianSshClient.fallbackUrlFor(SshProfile.ARMBIAN, draftConfig)
            val armbianHostPort = remember(draftConfig.armbianSshTarget, armbianFallback) {
                runCatching { ArmbianSshClient.parseTarget(draftConfig.armbianSshTarget, armbianFallback).hostPortKey }.getOrNull()
            }
            SshProfileForm(
                modifier = Modifier.padding(14.dp),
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
                    pickKeyLauncher.launch(arrayOf("*/*"))
                },
                testKey = "ssh",
                testLabel = "Test SSH",
                testingKey = state.testingKey,
                testResult = state.testResults["ssh"],
                okColor = sem.ok,
                onTest = { vm.testConnection("ssh", currentDraftConfig(), draftSecrets) },
                pinnedKey = armbianHostPort?.let { state.sshKnownHosts[it] },
                onResetHostKey = vm::requestResetSshHostKey,
            )
        }

        SectionLabel("Portainer (Docker)")
        OpsPanel {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UrlField(draftConfig.portainerUrl, { draftConfig = draftConfig.copy(portainerUrl = it) }, "Portainer URL", "http://<armbian-ip>:9000")
                SecretField(draftSecrets.portainerApiKey, { draftSecrets = draftSecrets.copy(portainerApiKey = it) }, "API Key (X-API-Key)")
                OutlinedTextField(
                    value = endpointIdText,
                    onValueChange = { endpointIdText = it.filter(Char::isDigit) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    label = { Text("Endpoint ID (optional, blank = auto)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                )
                TestRow("portainer", "Test Portainer", state.testingKey, state.testResults["portainer"], sem.ok) {
                    vm.testConnection("portainer", currentDraftConfig(), draftSecrets)
                }
            }
        }

        SectionLabel("Pi-hole v6 (Personal DNS)")
        OpsPanel {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UrlField(draftConfig.piholeUrl, { draftConfig = draftConfig.copy(piholeUrl = it) }, "Pi-hole v6 URL", "http://<pihole-ip>:8080")
                SecretField(draftSecrets.piholePassword, { draftSecrets = draftSecrets.copy(piholePassword = it) }, "Pi-hole v6 App Password")
                TestRow("pihole", "Test Pi-hole v6", state.testingKey, state.testResults["pihole"], sem.ok) {
                    vm.testConnection("pihole", currentDraftConfig(), draftSecrets)
                }
            }
        }

        SectionLabel("AdGuard Home (Family DNS)")
        OpsPanel {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UrlField(draftConfig.adGuardUrl, { draftConfig = draftConfig.copy(adGuardUrl = it) }, "AdGuard Home URL", "http://<adguard-ip>:8085")
                OutlinedTextField(
                    value = draftConfig.adGuardUsername,
                    onValueChange = { draftConfig = draftConfig.copy(adGuardUsername = it) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    label = { Text("AdGuard Home username") },
                    singleLine = true,
                )
                SecretField(draftSecrets.adGuardPassword, { draftSecrets = draftSecrets.copy(adGuardPassword = it) }, "AdGuard Home password")
                TestRow("adguard", "Test AdGuard Home", state.testingKey, state.testResults["adguard"], sem.ok) {
                    vm.testConnection("adguard", currentDraftConfig(), draftSecrets)
                }
            }
        }

        SectionLabel("OpenWrt (ubus DHCP, Interfaces & SQM)")
        OpsPanel {
            val owFallback = ArmbianSshClient.fallbackUrlFor(SshProfile.OPENWRT, draftConfig)
            val owHostPort = remember(draftConfig.openWrtSshTarget, owFallback) {
                runCatching { ArmbianSshClient.parseTarget(draftConfig.openWrtSshTarget, owFallback).hostPortKey }.getOrNull()
            }

            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UrlField(draftConfig.openWrtUbusUrl, { draftConfig = draftConfig.copy(openWrtUbusUrl = it) }, "OpenWrt ubus URL", "http://<openwrt-ip>/ubus")
                OutlinedTextField(
                    value = draftConfig.openWrtUsername,
                    onValueChange = { draftConfig = draftConfig.copy(openWrtUsername = it) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    label = { Text("OpenWrt username") },
                    singleLine = true,
                )
                SecretField(draftSecrets.openWrtPassword, { draftSecrets = draftSecrets.copy(openWrtPassword = it) }, "OpenWrt password (ubus & SSH)")
                TestRow("openwrt", "Test OpenWrt ubus", state.testingKey, state.testResults["openwrt"], sem.ok) {
                    vm.testConnection("openwrt", currentDraftConfig(), draftSecrets)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Text("OpenWrt SSH (Built-in Terminal)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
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
                        pickKeyLauncher.launch(arrayOf("*/*"))
                    },
                    testKey = "ssh_openwrt",
                    testLabel = "Test OpenWrt SSH",
                    testingKey = state.testingKey,
                    testResult = state.testResults["ssh_openwrt"],
                    okColor = sem.ok,
                    onTest = { vm.testConnection("ssh_openwrt", currentDraftConfig(), draftSecrets) },
                    pinnedKey = owHostPort?.let { state.sshKnownHosts[it] },
                    onResetHostKey = vm::requestResetSshHostKey,
                )
            }
        }

        OpsPrimaryButton(
            text = "Save all settings",
            onClick = { vm.saveSettings(currentDraftConfig(), draftSecrets) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp),
        )

        SectionLabel("Appearance")
        OpsPanel {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OpsSegmentedSwitch(
                    items = ThemePreference.entries,
                    selectedItem = state.themePreference,
                    labelOf = { it.label },
                    onSelect = vm::setThemePreference,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Dynamic color (Material You)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "Turn off to use the Graphite + Teal palette.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = state.dynamicColor, onCheckedChange = vm::setDynamicColor)
                }
            }
        }

        SectionLabel("Notifications (Background)")
        OpsPanel {
            val notif = state.notificationSettings
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Docker image updates", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "Checked at most every 6h to avoid registry rate limits.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = notif.dockerUpdatesEnabled,
                        onCheckedChange = { on -> applyNotifChange { it.copy(dockerUpdatesEnabled = on) } },
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("New DHCP devices", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "Alerts once per unknown MAC on OpenWrt. First run seeds existing devices silently.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = notif.dhcpNewDeviceEnabled,
                        onCheckedChange = { on -> applyNotifChange { it.copy(dhcpNewDeviceEnabled = on) } },
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Node offline alerts", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "Skipped when all configured nodes drop at once (off LAN/Tailscale).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = notif.nodeDownEnabled,
                        onCheckedChange = { on -> applyNotifChange { it.copy(nodeDownEnabled = on) } },
                    )
                }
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
                Text(
                    text = "Android WorkManager runs at least every 15m and uses separate channels per alert type.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SectionLabel("Security & Lock")
        OpsPanel {
            val lock = state.appLockSettings
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("App lock", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "Require biometrics or your device screen lock to open Hearth.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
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
                }
                if (lock.enabled) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Block screenshots & recents", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "Sets FLAG_SECURE to hide server details from recents and screen capture.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = lock.blockScreenshots,
                            onCheckedChange = { on -> vm.updateAppLockSettings(lock.copy(blockScreenshots = on)) },
                        )
                    }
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

        SectionLabel("Security & Notes")
        OpsPanel {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("1. Secrets are encrypted with Android Keystore AES-256-GCM (backups disabled).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("2. Plain HTTP is restricted to private LAN IPs, .lan/.home.arpa, or Tailscale.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("3. Pi-hole v6 requires an App Password when 2FA is enabled. Do not update Pi-hole and AdGuard together.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("4. SSH credentials (password or OpenSSH key) are encrypted via Keystore, and host keys are verified with TOFU.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Box(modifier = Modifier.height(20.dp + LocalBottomBarPadding.current))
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
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = targetValue,
            onValueChange = onTargetChange,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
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
                    shape = RoundedCornerShape(10.dp),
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
                    Text(pinnedKey.sha256, style = tabularStyle(MaterialTheme.typography.bodySmall), color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        shape = RoundedCornerShape(10.dp),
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
        shape = RoundedCornerShape(10.dp),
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
