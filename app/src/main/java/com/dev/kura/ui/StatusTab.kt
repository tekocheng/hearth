package com.dev.kura.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.kura.data.model.DeviceKind
import com.dev.kura.data.model.DeviceReachability
import com.dev.kura.data.model.SshProfile
import com.dev.kura.data.network.ArmbianSshClient
import com.dev.kura.ui.theme.LocalLabSemanticColors

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StatusTab(
    state: HomelabUiState,
    vm: HomelabViewModel,
) {
    val context = LocalContext.current
    val sem = LocalLabSemanticColors.current
    var activeCmdProfile by remember { mutableStateOf<SshProfile?>(null) }

    val configuredCount = state.devices.count { it.configured }
    val onlineCount = state.devices.count { it.configured && it.online }
    val onlineFraction = if (configuredCount == 0) 0f else onlineCount.toFloat() / configuredCount.toFloat()
    val armbianFallbackUrl = ArmbianSshClient.fallbackUrlFor(SshProfile.ARMBIAN, state.config)
    val openWrtFallbackUrl = ArmbianSshClient.fallbackUrlFor(SshProfile.OPENWRT, state.config)
    val hasArmbianSsh = ArmbianSshClient.hasCredentials(
        state.config.armbianSshAuthMode,
        state.secrets.armbianSshPassword,
        state.secrets.armbianSshPrivateKey,
    ) && (state.config.armbianSshTarget.isNotBlank() || armbianFallbackUrl.isNotBlank())

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Single focal overview readout for the network.
        OpsPanel {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = if (configuredCount == 0) "Not set" else "$onlineCount / $configuredCount",
                            style = tabularStyle(MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp)),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = when {
                                configuredCount == 0 -> "Add device URLs in Settings > Nodes & web UIs"
                                state.reachabilityLoading -> "Checking TCP reachability..."
                                else -> "network nodes responding"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (configuredCount == 0) {
                        OpsPrimaryButton(text = "Settings", onClick = { vm.selectTab(4) })
                    } else {
                        OpsOutlinedButton(text = "Check all", onClick = vm::refreshAll)
                    }
                }
                if (configuredCount > 0) {
                    OpsMeterBar(
                        fraction = onlineFraction,
                        color = if (onlineCount == configuredCount) sem.ok else sem.warning,
                    )
                }
            }
        }

        SectionLabel("Network topology")
        OpsPanel {
            state.devices.forEachIndexed { idx, device ->
                TopologyNodeRow(
                    device = device,
                    isFirst = idx == 0,
                    isLast = idx == state.devices.lastIndex,
                    showCmd = (device.kind == DeviceKind.ARMBIAN &&
                        (state.config.armbianSshTarget.isNotBlank() || armbianFallbackUrl.isNotBlank())) ||
                        (device.kind == DeviceKind.OPENWRT &&
                            (state.config.openWrtSshTarget.isNotBlank() || openWrtFallbackUrl.isNotBlank())),
                    showWeb = device.configured && device.kind != DeviceKind.ARMBIAN,
                    onOpenCmd = {
                        activeCmdProfile = if (device.kind == DeviceKind.OPENWRT) SshProfile.OPENWRT else SshProfile.ARMBIAN
                    },
                    onOpenWeb = {
                        val webUrl = if (device.kind == DeviceKind.OPENWRT) {
                            state.config.openWrtWebUrl.ifBlank { device.url.removeSuffix("/ubus") }
                        } else {
                            device.url
                        }
                        HomelabFormat.openInCustomTab(context, webUrl).onFailure { err ->
                            vm.postNotice(err.message ?: "Unable to open Web UI.")
                        }
                    },
                )
                if (idx < state.devices.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 38.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                    )
                }
            }
        }

        SectionLabel(
            text = "Armbian host",
            trailing = state.glances?.let { g ->
                {
                    Text(
                        text = "API v${g.apiVersion}",
                        style = tabularStyle(MaterialTheme.typography.labelSmall),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )
        OpsPanel(loading = state.glancesLoading || state.rebootingArmbian) {
            when {
                state.config.glancesUrl.isBlank() -> {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Add your Glances URL (port 61208) in Settings > Nodes & web UIs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OpsOutlinedButton(text = "Open Settings", onClick = { vm.selectTab(4) })
                    }
                }
                state.glancesError != null -> {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = state.glancesError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OpsOutlinedButton(text = "Retry", onClick = vm::refreshGlances)
                    }
                }
                state.glances != null -> {
                    val g = state.glances
                    val cpuColor = usageColor(g.cpuPercent)
                    val memColor = usageColor(g.memPercent)
                    val diskColor = usageColor(g.diskPercent)
                    val tempColor = g.tempCelsius?.let { if (it >= 75.0) MaterialTheme.colorScheme.error else if (it >= 65.0) sem.warning else sem.ok }
                        ?: MaterialTheme.colorScheme.onSurfaceVariant

                    Column {
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            TelemetryCell(
                                label = "CPU",
                                value = HomelabFormat.formatPercent(g.cpuPercent),
                                detail = g.cpuCores?.let { "$it cores" } ?: "Host CPU",
                                fraction = (g.cpuPercent / 100.0).toFloat(),
                                accent = cpuColor,
                                modifier = Modifier.weight(1f),
                            )
                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TelemetryCell(
                                label = "RAM",
                                value = HomelabFormat.formatPercent(g.memPercent),
                                detail = if (g.memTotalBytes > 0L) {
                                    "${HomelabFormat.formatBytesGb(g.memUsedBytes)} / ${HomelabFormat.formatBytesGb(g.memTotalBytes)}"
                                } else "Active memory",
                                fraction = (g.memPercent / 100.0).toFloat(),
                                accent = memColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            TelemetryCell(
                                label = "Disk ${g.diskMount}",
                                value = HomelabFormat.formatPercent(g.diskPercent),
                                detail = if (g.diskTotalBytes > 0L) {
                                    "${HomelabFormat.formatBytesGb(g.diskUsedBytes)} / ${HomelabFormat.formatBytesGb(g.diskTotalBytes)}"
                                } else "Primary storage",
                                fraction = (g.diskPercent / 100.0).toFloat(),
                                accent = diskColor,
                                modifier = Modifier.weight(1f),
                            )
                            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TelemetryCell(
                                label = "Temp",
                                value = g.tempCelsius?.let(HomelabFormat::formatTemp) ?: "-",
                                detail = g.tempLabel.ifBlank { "No sensor" },
                                fraction = g.tempCelsius?.let { (it / 90.0).toFloat() },
                                accent = tempColor,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                else -> {
                    Text(
                        text = "Waiting for Glances response...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
            if (hasArmbianSsh) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    OpsQuietButton(
                        text = "Reboot",
                        icon = Icons.Rounded.RestartAlt,
                        color = MaterialTheme.colorScheme.error,
                        enabled = !state.rebootingArmbian,
                        onClick = vm::requestRebootArmbian,
                    )
                }
            }
        }

        SectionLabel(
            text = "OpenWrt router",
            trailing = {
                OpsQuietButton(
                    text = "Details",
                    color = MaterialTheme.colorScheme.primary,
                    onClick = {
                        vm.setNetworkViewMode(NetworkViewMode.OPENWRT)
                        vm.selectTab(2)
                    },
                )
            },
        )
        OpsPanel(loading = state.openWrtLoading) {
            when {
                state.config.openWrtUbusUrl.isBlank() || state.secrets.openWrtPassword.isBlank() -> {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Add your OpenWrt ubus URL and password in Settings > OpenWrt & SSH.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OpsOutlinedButton(text = "Open Settings", onClick = { vm.selectTab(4) })
                    }
                }
                state.openWrtError != null -> {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = state.openWrtError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OpsOutlinedButton(text = "Retry", onClick = vm::refreshOpenWrtOverview)
                    }
                }
                state.openWrtBoard != null -> {
                    val b = state.openWrtBoard
                    val upIfaces = state.openWrtInterfaces.count { it.up }
                    val totalIfaces = state.openWrtInterfaces.size
                    val memPct = b.memUsedPercent ?: 0.0
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = b.model.ifBlank { b.hostname },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            )
                            Text(
                                text = b.release.ifBlank { "OpenWrt" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth()) {
                            CompactStat("RAM", b.memUsedPercent?.let(HomelabFormat::formatPercent) ?: "-", Modifier.weight(1f))
                            CompactStat("Load", b.load1?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "-", Modifier.weight(1f))
                            CompactStat("Uptime", HomelabFormat.formatUptime(b.uptimeSeconds), Modifier.weight(1f))
                            CompactStat("Ifaces", if (totalIfaces > 0) "$upIfaces/$totalIfaces" else "-", Modifier.weight(1f))
                        }
                        b.memUsedPercent?.let {
                            OpsMeterBar(
                                fraction = (it / 100.0).toFloat(),
                                color = usageColor(memPct),
                            )
                        }
                    }
                }
                else -> {
                    Text(
                        text = "Loading OpenWrt status...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        SectionLabel("Active services")
        OpsPanel {
            val dockerRunning = state.containers.count { it.isRunning }
            val dockerState = when {
                state.config.portainerUrl.isBlank() || state.secrets.portainerApiKey.isBlank() -> Triple(MaterialTheme.colorScheme.onSurfaceVariant, "Not configured", false)
                state.dockerError != null -> Triple(MaterialTheme.colorScheme.error, state.dockerError, true)
                state.dockerLoading -> Triple(sem.warning, "Loading...", false)
                else -> Triple(sem.ok, "$dockerRunning/${state.containers.size} containers running · ${state.stacks.size} stacks", false)
            }
            ServiceLinkRow("Docker (Portainer)", dockerState.second, dockerState.first) { vm.selectTab(1) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))

            val piholeState = when {
                state.config.piholeUrl.isBlank() -> Triple(MaterialTheme.colorScheme.onSurfaceVariant, "Not configured", false)
                state.piholeError != null -> Triple(MaterialTheme.colorScheme.error, state.piholeError, true)
                state.piholeLoading -> Triple(sem.warning, "Loading...", false)
                state.pihole != null -> {
                    val p = state.pihole
                    val c = if (p.blockingEnabled) sem.ok else sem.warning
                    val st = if (p.blockingEnabled) "Active" else "Paused/Off"
                    Triple(c, "$st · ${HomelabFormat.formatCount(p.totalQueries)} queries · ${HomelabFormat.formatPercent(p.percentBlocked)}", false)
                }
                else -> Triple(MaterialTheme.colorScheme.onSurfaceVariant, "Waiting...", false)
            }
            ServiceLinkRow("Pi-hole v6 (Personal)", piholeState.second, piholeState.first) { vm.selectTab(2) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))

            val adGuardState = when {
                state.config.adGuardUrl.isBlank() -> Triple(MaterialTheme.colorScheme.onSurfaceVariant, "Not configured", false)
                state.adGuardError != null -> Triple(MaterialTheme.colorScheme.error, state.adGuardError, true)
                state.adGuardLoading -> Triple(sem.warning, "Loading...", false)
                state.adGuard != null -> {
                    val a = state.adGuard
                    val c = if (a.protectionEnabled) sem.ok else sem.warning
                    val st = if (a.protectionEnabled) "Active" else "Paused/Off"
                    Triple(c, "$st · ${HomelabFormat.formatCount(a.totalQueries)} queries · ${HomelabFormat.formatPercent(a.percentBlocked)}", false)
                }
                else -> Triple(MaterialTheme.colorScheme.onSurfaceVariant, "Waiting...", false)
            }
            ServiceLinkRow("AdGuard Home (Family)", adGuardState.second, adGuardState.first) { vm.selectTab(2) }
        }

        Box(modifier = Modifier.height(16.dp + LocalBottomBarPadding.current))
        }
        OpsOverlayProgress(
            visible = state.reachabilityLoading,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }

    activeCmdProfile?.let { profile ->
        val isOpenWrt = profile == SshProfile.OPENWRT
        val commands = quickCommandsFor(profile)
        val fallbackUrl = ArmbianSshClient.fallbackUrlFor(profile, state.config)
        val rawTarget = ArmbianSshClient.rawTargetFor(profile, state.config)
        val authMode = if (isOpenWrt) state.config.openWrtSshAuthMode else state.config.armbianSshAuthMode
        val hasSshCreds = if (isOpenWrt) {
            ArmbianSshClient.hasCredentials(
                authMode,
                state.secrets.openWrtPassword,
                state.secrets.openWrtSshPrivateKey,
            )
        } else {
            ArmbianSshClient.hasCredentials(
                authMode,
                state.secrets.armbianSshPassword,
                state.secrets.armbianSshPrivateKey,
            )
        }
        ModalBottomSheet(
            onDismissRequest = { activeCmdProfile = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "${profile.label} SSH commands",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (hasSshCreds) {
                        "Runs in the built-in SSH terminal (${authMode.label})."
                    } else {
                        "Add credentials in Settings > OpenWrt & SSH, or use an external SSH app."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OpsPanel(modifier = Modifier.weight(1f, fill = false)) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    commands.forEachIndexed { idx, item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    activeCmdProfile = null
                                    if (hasSshCreds) {
                                        vm.openSshTerminal(item.command, profile)
                                    } else {
                                        HomelabFormat.copyToClipboard(context, item.title, item.command)
                                        HomelabFormat.openSshClient(context, rawTarget, fallbackUrl)
                                            .onSuccess {
                                                vm.postNotice("Copied: ${item.title}. Add SSH credentials in Settings > OpenWrt & SSH.")
                                            }
                                            .onFailure { err ->
                                                vm.postNotice("Command copied. ${err.message.orEmpty()}")
                                            }
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Run over SSH",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Text(
                                text = item.command,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (idx < commands.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                    }
                }
                if (hasSshCreds) {
                    OpsPrimaryButton(
                        text = "Open ${profile.label} terminal",
                        icon = Icons.Rounded.Terminal,
                        onClick = {
                            activeCmdProfile = null
                            vm.openSshTerminal(null, profile)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OpsPrimaryButton(
                        text = "Configure SSH credentials",
                        icon = Icons.Rounded.Terminal,
                        onClick = {
                            activeCmdProfile = null
                            vm.selectTab(4)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                OpsQuietButton(
                    text = "Open external SSH app",
                    onClick = {
                        activeCmdProfile = null
                        HomelabFormat.openSshClient(context, rawTarget, fallbackUrl)
                            .onFailure { err -> vm.postNotice(err.message ?: "Unable to open SSH app.") }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun usageColor(percent: Double): Color {
    val sem = LocalLabSemanticColors.current
    return when {
        percent >= 90.0 -> MaterialTheme.colorScheme.error
        percent >= 75.0 -> sem.warning
        else -> MaterialTheme.colorScheme.primary
    }
}

@Composable
private fun TelemetryCell(
    label: String,
    value: String,
    detail: String,
    fraction: Float?,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = tabularStyle(MaterialTheme.typography.titleLarge.copy(fontSize = 21.sp)),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        if (fraction != null) {
            OpsMeterBar(fraction = fraction, color = accent)
        }
        Text(
            text = detail,
            style = tabularStyle(MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp)),
            color = if (fraction != null && fraction >= 0.75f) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TopologyNodeRow(
    device: DeviceReachability,
    isFirst: Boolean,
    isLast: Boolean,
    showCmd: Boolean,
    showWeb: Boolean,
    onOpenCmd: () -> Unit,
    onOpenWeb: () -> Unit,
) {
    val sem = LocalLabSemanticColors.current
    val dotColor = when {
        !device.configured -> MaterialTheme.colorScheme.outline
        device.online -> sem.ok
        else -> MaterialTheme.colorScheme.error
    }
    val statusText = when {
        !device.configured -> "Not set"
        device.online -> device.latencyMs?.let { "${it} ms" } ?: "Online"
        else -> "Offline"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Connected vertical topology rail linking ONT -> Switch -> OpenWrt -> Armbian.
        Box(
            modifier = Modifier
                .width(38.dp)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            if (!isFirst) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .width(1.dp)
                        .fillMaxHeight(0.5f)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
            }
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .width(1.dp)
                        .fillMaxHeight(0.5f)
                        .background(MaterialTheme.colorScheme.outlineVariant),
                )
            }
            OpsStatusDot(color = dotColor)
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 11.dp, horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = device.kind.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (device.configured) "$statusText · ${device.detail}" else "$statusText · ${device.kind.role}",
                style = tabularStyle(MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp)),
                color = if (device.configured && !device.online) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            if (showCmd) {
                OpsQuietButton(
                    text = "Cmd",
                    icon = Icons.Rounded.Terminal,
                    color = MaterialTheme.colorScheme.primary,
                    onClick = onOpenCmd,
                )
            }
            if (showWeb) {
                OpsQuietButton(
                    text = "Web",
                    icon = Icons.Rounded.OpenInBrowser,
                    onClick = onOpenWeb,
                )
            }
        }
    }
}

@Composable
private fun CompactStat(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = tabularStyle(MaterialTheme.typography.bodyMedium),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ServiceLinkRow(
    title: String,
    subtitle: String,
    statusColor: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OpsStatusDot(color = statusColor)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = tabularStyle(MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp)),
                color = if (statusColor == MaterialTheme.colorScheme.error) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}
