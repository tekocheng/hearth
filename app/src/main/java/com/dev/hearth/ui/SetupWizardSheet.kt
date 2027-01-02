package com.dev.hearth.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import com.dev.hearth.data.model.NotificationSettings
import com.dev.hearth.data.network.HearthMonitorWorker

private val WIZARD_STEP_TITLES = listOf(
    "Scan LAN",
    "Endpoints",
    "Credentials",
    "Alerts & save",
)

@OptIn(ExperimentalMaterial3Api::class)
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
                        LanDiscoveryContent(
                            state = state,
                            extraSubnet = extraSubnet,
                            onExtraSubnetChange = { extraSubnet = it },
                            currentConfig = draftConfig,
                            onScan = { vm.startLanScan(extraSubnet) },
                            onCancel = vm::cancelLanScan,
                            onFillEmpty = { updated, _ -> draftConfig = updated },
                            onUseCandidate = { cand -> draftConfig = vm.applyCandidateToConfig(draftConfig, cand) },
                            vm = vm,
                            showNetworkHint = false,
                            showDetail = false,
                            markAdded = true,
                        )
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
                                SettingsToggleRow(
                                    title = "Docker image updates",
                                    subtitle = "Throttled to at most every 6h.",
                                    checked = draftNotif.dockerUpdatesEnabled,
                                    onCheckedChange = { on -> applyNotifToggle { it.copy(dockerUpdatesEnabled = on) } },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                                SettingsToggleRow(
                                    title = "New DHCP devices",
                                    subtitle = "First run records existing MACs silently.",
                                    checked = draftNotif.dhcpNewDeviceEnabled,
                                    onCheckedChange = { on -> applyNotifToggle { it.copy(dhcpNewDeviceEnabled = on) } },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                                SettingsToggleRow(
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
