package com.dev.hearth.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dev.hearth.data.model.DiscoveryTarget
import com.dev.hearth.data.model.NotificationSettings
import com.dev.hearth.data.network.HearthMonitorWorker

private val WIZARD_STEP_TITLES = listOf(
    "Scan LAN",
    "Endpoints",
    "Credentials",
    "Alerts & save",
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SetupWizardSheet(
    state: HearthUiState,
    vm: HearthViewModel,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var step by remember { mutableIntStateOf(0) }
    var draftConfig by remember { mutableStateOf(state.config) }
    var draftSecrets by remember { mutableStateOf(state.secrets) }
    var draftNotif by remember { mutableStateOf(state.notificationSettings) }
    var extraSubnet by remember { mutableStateOf("") }
    var pendingNotifUpdate by remember { mutableStateOf<((NotificationSettings) -> NotificationSettings)?>(null) }
    val context = LocalContext.current

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val apply = pendingNotifUpdate
        pendingNotifUpdate = null
        if (granted && apply != null) {
            draftNotif = apply(draftNotif)
        } else if (!granted) {
            vm.postNotice("Notification permission denied. You can enable alerts later in Settings.")
        }
    }

    fun applyNotifToggle(transform: (NotificationSettings) -> NotificationSettings) {
        val next = transform(draftNotif)
        val turningOn = next.anyEnabled && !draftNotif.anyEnabled
        if (turningOn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !HearthMonitorWorker.canPostNotifications(context)) {
            pendingNotifUpdate = transform
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            draftNotif = next
        }
    }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Setup wizard",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = "Step ${step + 1} of ${WIZARD_STEP_TITLES.size} · ${WIZARD_STEP_TITLES[step]}",
                        style = tabularStyle(MaterialTheme.typography.bodySmall),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OpsQuietButton(
                    text = "Skip",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    onClick = onDismiss,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WIZARD_STEP_TITLES.indices.forEach { idx ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(
                                if (idx <= step) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceContainerHighest,
                            ),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (step) {
                    0 -> {
                        Text(
                            text = "Connect to your home Wi-Fi or LAN and scan for ONT, Ruijie switch, OpenWrt, Portainer, Glances, Pi-hole v6, and AdGuard Home.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = extraSubnet,
                            onValueChange = { extraSubnet = it },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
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
                                        var updated = draftConfig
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
                                            if (isEmpty) updated = vm.applyCandidateToConfig(updated, cand)
                                        }
                                        draftConfig = updated
                                    },
                                )
                            }
                        }
                        OpsOverlayProgress(visible = state.scanning)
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
                                    val alreadySet = when (cand.target) {
                                        DiscoveryTarget.ONT -> draftConfig.ontUrl == cand.url
                                        DiscoveryTarget.SWITCH -> draftConfig.switchUrl == cand.url
                                        DiscoveryTarget.OPENWRT_WEB -> draftConfig.openWrtWebUrl == cand.url
                                        DiscoveryTarget.OPENWRT_UBUS -> draftConfig.openWrtUbusUrl == cand.url
                                        DiscoveryTarget.PORTAINER -> draftConfig.portainerUrl == cand.url
                                        DiscoveryTarget.GLANCES -> draftConfig.glancesUrl == cand.url
                                        DiscoveryTarget.PIHOLE -> draftConfig.piholeUrl == cand.url
                                        DiscoveryTarget.ADGUARD -> draftConfig.adGuardUrl == cand.url
                                    }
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
                                        }
                                        OpsQuietButton(
                                            text = if (alreadySet) "Added" else "Use",
                                            color = if (alreadySet) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                                            onClick = { draftConfig = vm.applyCandidateToConfig(draftConfig, cand) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        Text(
                            text = "Review or enter the static URLs you want Hearth to monitor. Leave unused services blank.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        UrlField(draftConfig.ontUrl, { draftConfig = draftConfig.copy(ontUrl = it) }, "Huawei ONT URL", "http://<ont-ip>")
                        UrlField(draftConfig.switchUrl, { draftConfig = draftConfig.copy(switchUrl = it) }, "Ruijie switch URL", "http://<switch-ip>")
                        UrlField(draftConfig.openWrtWebUrl, { draftConfig = draftConfig.copy(openWrtWebUrl = it) }, "OpenWrt LuCI URL", "http://<openwrt-ip>")
                        UrlField(draftConfig.openWrtUbusUrl, { draftConfig = draftConfig.copy(openWrtUbusUrl = it) }, "OpenWrt ubus URL", "http://<openwrt-ip>/ubus")
                        UrlField(draftConfig.armbianWebUrl, { draftConfig = draftConfig.copy(armbianWebUrl = it) }, "Armbian host URL (optional)", "http://<armbian-ip>")
                        UrlField(draftConfig.glancesUrl, { draftConfig = draftConfig.copy(glancesUrl = it) }, "Glances URL", "http://<armbian-ip>:61208")
                        UrlField(draftConfig.portainerUrl, { draftConfig = draftConfig.copy(portainerUrl = it) }, "Portainer URL", "http://<armbian-ip>:9000")
                        UrlField(draftConfig.piholeUrl, { draftConfig = draftConfig.copy(piholeUrl = it) }, "Pi-hole v6 URL", "http://<pihole-ip>:8080")
                        UrlField(draftConfig.adGuardUrl, { draftConfig = draftConfig.copy(adGuardUrl = it) }, "AdGuard Home URL", "http://<adguard-ip>:8085")
                    }

                    2 -> {
                        val hasPortainer = draftConfig.portainerUrl.isNotBlank()
                        val hasPihole = draftConfig.piholeUrl.isNotBlank()
                        val hasAdGuard = draftConfig.adGuardUrl.isNotBlank()
                        val hasOpenWrt = draftConfig.openWrtUbusUrl.isNotBlank() || draftConfig.openWrtWebUrl.isNotBlank()
                        val hasArmbian = draftConfig.armbianWebUrl.isNotBlank() || draftConfig.glancesUrl.isNotBlank() || hasPortainer
                        if (!hasPortainer && !hasPihole && !hasAdGuard && !hasOpenWrt && !hasArmbian) {
                            Text(
                                text = "No service URLs are configured yet. Go back to scan or add endpoints, or continue to finish.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                text = "Secrets are encrypted with Android Keystore AES-256-GCM. You can add OpenSSH keys and test connections later in Settings.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (hasPortainer) {
                                SecretField(draftSecrets.portainerApiKey, { draftSecrets = draftSecrets.copy(portainerApiKey = it) }, "Portainer API Key")
                            }
                            if (hasPihole) {
                                SecretField(draftSecrets.piholePassword, { draftSecrets = draftSecrets.copy(piholePassword = it) }, "Pi-hole v6 App Password")
                            }
                            if (hasAdGuard) {
                                OutlinedTextField(
                                    value = draftConfig.adGuardUsername,
                                    onValueChange = { draftConfig = draftConfig.copy(adGuardUsername = it) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    label = { Text("AdGuard Home username") },
                                    singleLine = true,
                                )
                                SecretField(draftSecrets.adGuardPassword, { draftSecrets = draftSecrets.copy(adGuardPassword = it) }, "AdGuard Home password")
                            }
                            if (hasOpenWrt) {
                                OutlinedTextField(
                                    value = draftConfig.openWrtUsername,
                                    onValueChange = { draftConfig = draftConfig.copy(openWrtUsername = it) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    label = { Text("OpenWrt username") },
                                    singleLine = true,
                                )
                                SecretField(draftSecrets.openWrtPassword, { draftSecrets = draftSecrets.copy(openWrtPassword = it) }, "OpenWrt password (ubus & SSH)")
                            }
                            if (hasArmbian) {
                                OutlinedTextField(
                                    value = draftConfig.armbianSshTarget,
                                    onValueChange = { draftConfig = draftConfig.copy(armbianSshTarget = it) },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    label = { Text("Armbian SSH target (optional)") },
                                    placeholder = { Text("root@192.168.1.10") },
                                    singleLine = true,
                                )
                                SecretField(draftSecrets.armbianSshPassword, { draftSecrets = draftSecrets.copy(armbianSshPassword = it) }, "Armbian SSH password (optional)")
                            }
                        }
                    }

                    3 -> {
                        val endpointCount = listOf(
                            draftConfig.ontUrl,
                            draftConfig.switchUrl,
                            draftConfig.openWrtWebUrl,
                            draftConfig.openWrtUbusUrl,
                            draftConfig.armbianWebUrl,
                            draftConfig.glancesUrl,
                            draftConfig.portainerUrl,
                            draftConfig.piholeUrl,
                            draftConfig.adGuardUrl,
                        ).count { it.isNotBlank() }
                        Text(
                            text = "$endpointCount endpoint(s) ready to save. Pick any background alerts you want to turn on now.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OpsPanel {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                WizardNotifRow(
                                    title = "Docker image updates",
                                    subtitle = "Throttled to at most every 6h.",
                                    checked = draftNotif.dockerUpdatesEnabled,
                                    onCheckedChange = { on -> applyNotifToggle { it.copy(dockerUpdatesEnabled = on) } },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                                WizardNotifRow(
                                    title = "New DHCP devices",
                                    subtitle = "First run records existing MACs silently.",
                                    checked = draftNotif.dhcpNewDeviceEnabled,
                                    onCheckedChange = { on -> applyNotifToggle { it.copy(dhcpNewDeviceEnabled = on) } },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                                WizardNotifRow(
                                    title = "Node offline alerts",
                                    subtitle = "Skipped if all nodes drop together.",
                                    checked = draftNotif.nodeDownEnabled,
                                    onCheckedChange = { on -> applyNotifToggle { it.copy(nodeDownEnabled = on) } },
                                )
                            }
                        }
                        Text(
                            text = "You can enable biometric app lock and configure SSH keys anytime in Settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (step > 0) {
                    OpsOutlinedButton(
                        text = "Back",
                        onClick = { step -= 1 },
                    )
                } else {
                    OpsQuietButton(
                        text = "Cancel",
                        onClick = onDismiss,
                    )
                }
                if (step < WIZARD_STEP_TITLES.lastIndex) {
                    OpsPrimaryButton(
                        text = "Next",
                        onClick = { step += 1 },
                    )
                } else {
                    OpsPrimaryButton(
                        text = "Finish & save",
                        onClick = { vm.completeSetupWizard(draftConfig, draftSecrets, draftNotif) },
                    )
                }
            }
        }
    }
}

@Composable
private fun WizardNotifRow(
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
