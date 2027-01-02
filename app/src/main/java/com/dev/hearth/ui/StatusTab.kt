package com.dev.hearth.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.hearth.data.model.DeviceKind
import com.dev.hearth.data.model.DeviceReachability
import com.dev.hearth.data.model.ImageUpdateStatus
import com.dev.hearth.data.model.SshProfile
import com.dev.hearth.data.network.ArmbianSshClient
import com.dev.hearth.ui.theme.LocalLabSemanticColors

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StatusTab(
    state: HearthUiState,
    vm: HearthViewModel,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val sem = LocalLabSemanticColors.current
    var activeCmdProfile by remember { mutableStateOf<SshProfile?>(null) }

    val configuredCount = state.devices.count { it.configured }
    val onlineCount = state.devices.count { it.configured && it.online }
    val onlineFraction = if (configuredCount == 0) 0f else onlineCount.toFloat() / configuredCount.toFloat()
    val allOnline = configuredCount > 0 && onlineCount == configuredCount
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            // Single focal hero summary for the entire homelab.
            val heroBg = if (allOnline || configuredCount == 0) cs.primaryContainer else cs.surface
            val heroFg = if (allOnline || configuredCount == 0) cs.onPrimaryContainer else cs.onSurface
            val heroMuted = if (allOnline || configuredCount == 0) {
                cs.onPrimaryContainer.copy(alpha = 0.78f)
            } else {
                cs.onSurfaceVariant
            }
            OpsPanel(
                containerColor = heroBg,
                cornerRadius = 24.dp,
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = when {
                                    configuredCount == 0 -> "Ready to connect"
                                    state.reachabilityLoading -> "Checking nodes..."
                                    allOnline -> "All systems responding"
                                    else -> "${configuredCount - onlineCount} node(s) unreachable"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = heroMuted,
                            )
                            Text(
                                text = if (configuredCount == 0) "0 nodes" else "$onlineCount / $configuredCount",
                                style = tabularStyle(MaterialTheme.typography.headlineLarge),
                                color = heroFg,
                            )
                        }
                        if (configuredCount == 0) {
                            OpsPrimaryButton(
                                text = "Setup",
                                onClick = vm::openSetupWizard,
                            )
                        } else {
                            OpsPrimaryButton(
                                text = "Check all",
                                containerColor = if (allOnline) cs.surface else cs.primary,
                                contentColor = if (allOnline) cs.onSurface else cs.onPrimary,
                                onClick = vm::refreshAll,
                            )
                        }
                    }
                    if (configuredCount > 0) {
                        OpsMeterBar(
                            fraction = onlineFraction,
                            color = if (allOnline) cs.primary else sem.warning,
                            trackColor = if (allOnline) cs.onPrimaryContainer.copy(alpha = 0.14f) else cs.surfaceContainerHighest,
                            height = 7.dp,
                        )
                    } else {
                        Text(
                            text = "Run the setup wizard or add device URLs in Settings > Nodes & web UIs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = heroMuted,
                        )
                    }
                }
            }

            SectionLabel("Network topology")
            OpsPanel {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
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
                                HearthFormat.openInCustomTab(context, webUrl).onFailure { err ->
                                    vm.postNotice(err.message ?: "Unable to open Web UI.")
                                }
                            },
                        )
                        if (idx < state.devices.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 46.dp, end = 16.dp),
                                color = cs.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                    }
                }
            }

            SectionLabel(
                text = "Armbian host",
                trailing = state.glances?.let { g ->
                    {
                        OpsTag(
                            label = "Glances v${g.apiVersion}",
                            color = cs.onSurfaceVariant,
                            containerColor = cs.surfaceContainerHigh,
                        )
                    }
                },
            )
            OpsPanel(loading = state.glancesLoading || state.rebootingArmbian) {
                when {
                    state.config.glancesUrl.isBlank() -> {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Add your Glances URL (port 61208) in Settings > Nodes & web UIs to view live CPU, RAM, storage, and temperature.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            OpsOutlinedButton(text = "Open Settings", onClick = { vm.selectTab(4) })
                        }
                    }
                    state.glancesError != null -> {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = state.glancesError,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.error,
                            )
                            OpsOutlinedButton(text = "Retry", onClick = vm::refreshGlances)
                        }
                    }
                    state.glances != null -> {
                        val g = state.glances
                        val cpuColor = usageColor(g.cpuPercent)
                        val memColor = usageColor(g.memPercent)
                        val diskColor = usageColor(g.diskPercent)
                        val tempColor = g.tempCelsius?.let {
                            when {
                                it >= 75.0 -> cs.error
                                it >= 65.0 -> sem.warning
                                else -> sem.ok
                            }
                        } ?: cs.onSurfaceVariant

                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TelemetryTile(
                                    label = "CPU",
                                    value = HearthFormat.formatPercent(g.cpuPercent),
                                    detail = g.cpuCores?.let { "$it cores" } ?: "Host CPU",
                                    fraction = (g.cpuPercent / 100.0).toFloat(),
                                    accent = cpuColor,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                                TelemetryTile(
                                    label = "Memory",
                                    value = HearthFormat.formatPercent(g.memPercent),
                                    detail = if (g.memTotalBytes > 0L) {
                                        "${HearthFormat.formatBytesGb(g.memUsedBytes)} / ${HearthFormat.formatBytesGb(g.memTotalBytes)}"
                                    } else {
                                        "Active memory"
                                    },
                                    fraction = (g.memPercent / 100.0).toFloat(),
                                    accent = memColor,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                TelemetryTile(
                                    label = "Disk ${g.diskMount}",
                                    value = HearthFormat.formatPercent(g.diskPercent),
                                    detail = if (g.diskTotalBytes > 0L) {
                                        "${HearthFormat.formatBytesGb(g.diskUsedBytes)} / ${HearthFormat.formatBytesGb(g.diskTotalBytes)}"
                                    } else {
                                        "Primary storage"
                                    },
                                    fraction = (g.diskPercent / 100.0).toFloat(),
                                    accent = diskColor,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                                TelemetryTile(
                                    label = "Temperature",
                                    value = g.tempCelsius?.let(HearthFormat::formatTemp) ?: "-",
                                    detail = g.tempLabel.ifBlank { "No sensor" },
                                    fraction = g.tempCelsius?.let { (it / 90.0).toFloat() },
                                    accent = tempColor,
                                    modifier = Modifier.weight(1f).fillMaxHeight(),
                                )
                            }
                        }
                    }
                    else -> {
                        Text(
                            text = "Waiting for Glances response...",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                if (hasArmbianSsh) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        OpsQuietButton(
                            text = if (state.rebootingArmbian) "Rebooting..." else "Reboot host",
                            icon = Icons.Rounded.RestartAlt,
                            color = cs.error,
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
                        text = "Manage",
                        color = cs.primary,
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
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Add your OpenWrt ubus URL and password in Settings > OpenWrt & SSH.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            OpsOutlinedButton(text = "Open Settings", onClick = { vm.selectTab(4) })
                        }
                    }
                    state.openWrtError != null -> {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = state.openWrtError,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.error,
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
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = b.model.ifBlank { b.hostname },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                OpsTag(
                                    label = b.release.ifBlank { "OpenWrt" },
                                    color = cs.onSurfaceVariant,
                                    containerColor = cs.surfaceContainerHigh,
                                )
                            }
                            HearthMetricWell(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CompactStat("RAM", b.memUsedPercent?.let(HearthFormat::formatPercent) ?: "-", Modifier.weight(1f))
                                    CompactStat("Load", b.load1?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "-", Modifier.weight(1f))
                                    CompactStat("Uptime", HearthFormat.formatUptime(b.uptimeSeconds), Modifier.weight(1f))
                                    CompactStat("Ifaces", if (totalIfaces > 0) "$upIfaces/$totalIfaces" else "-", Modifier.weight(1f))
                                }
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
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            SectionLabel("Active services")
            OpsPanel {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    val dockerRunning = state.containers.count { it.isRunning }
                    val dockerUpdateCount = if (state.containers.isNotEmpty()) {
                        state.containers.count { state.imageUpdates[it.id]?.status == ImageUpdateStatus.UPDATE_AVAILABLE }
                    } else {
                        state.imageUpdates.values.count { it.status == ImageUpdateStatus.UPDATE_AVAILABLE }
                    }
                    val dockerState = when {
                        state.config.portainerUrl.isBlank() || state.secrets.portainerApiKey.isBlank() ->
                            Triple(cs.onSurfaceVariant, "Not configured", false)
                        state.dockerError != null -> Triple(cs.error, state.dockerError, true)
                        state.dockerLoading -> Triple(sem.warning, "Loading...", false)
                        else -> Triple(sem.ok, "$dockerRunning/${state.containers.size} containers running · ${state.stacks.size} stacks", false)
                    }
                    ServiceLinkRow(
                        title = "Docker (Portainer)",
                        subtitle = dockerState.second,
                        statusColor = dockerState.first,
                        badge = if (dockerUpdateCount > 0) "$dockerUpdateCount ${if (dockerUpdateCount == 1) "update" else "updates"}" else null,
                    ) { vm.selectTab(1) }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = cs.outlineVariant.copy(alpha = 0.45f),
                    )

                    val piholeState = when {
                        state.config.piholeUrl.isBlank() -> Triple(cs.onSurfaceVariant, "Not configured", false)
                        state.piholeError != null -> Triple(cs.error, state.piholeError, true)
                        state.piholeLoading -> Triple(sem.warning, "Loading...", false)
                        state.pihole != null -> {
                            val p = state.pihole
                            val c = if (p.blockingEnabled) sem.ok else sem.warning
                            val st = if (p.blockingEnabled) "Active" else "Paused"
                            Triple(c, "$st · ${HearthFormat.formatCount(p.totalQueries)} queries · ${HearthFormat.formatPercent(p.percentBlocked)}", false)
                        }
                        else -> Triple(cs.onSurfaceVariant, "Waiting...", false)
                    }
                    ServiceLinkRow("Pi-hole v6 (Personal)", piholeState.second, piholeState.first) { vm.selectTab(2) }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = cs.outlineVariant.copy(alpha = 0.45f),
                    )

                    val adGuardState = when {
                        state.config.adGuardUrl.isBlank() -> Triple(cs.onSurfaceVariant, "Not configured", false)
                        state.adGuardError != null -> Triple(cs.error, state.adGuardError, true)
                        state.adGuardLoading -> Triple(sem.warning, "Loading...", false)
                        state.adGuard != null -> {
                            val a = state.adGuard
                            val c = if (a.protectionEnabled) sem.ok else sem.warning
                            val st = if (a.protectionEnabled) "Active" else "Paused"
                            Triple(c, "$st · ${HearthFormat.formatCount(a.totalQueries)} queries · ${HearthFormat.formatPercent(a.percentBlocked)}", false)
                        }
                        else -> Triple(cs.onSurfaceVariant, "Waiting...", false)
                    }
                    ServiceLinkRow("AdGuard Home (Family)", adGuardState.second, adGuardState.first) { vm.selectTab(2) }
                }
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
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = cs.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 18.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "${profile.label} SSH commands",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = if (hasSshCreds) {
                            "Runs in the built-in SSH terminal (${authMode.label})."
                        } else {
                            "Add credentials in Settings > OpenWrt & SSH, or use an external SSH app."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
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
                                            HearthFormat.copyToClipboard(context, item.title, item.command)
                                            HearthFormat.openSshClient(context, rawTarget, fallbackUrl)
                                                .onSuccess {
                                                    vm.postNotice("Copied: ${item.title}. Add SSH credentials in Settings > OpenWrt & SSH.")
                                                }
                                                .onFailure { err ->
                                                    vm.postNotice("Command copied. ${err.message.orEmpty()}")
                                                }
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 13.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = "Run over SSH",
                                        tint = cs.primary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = cs.surfaceContainerLow,
                                ) {
                                    Text(
                                        text = item.command,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.5.sp,
                                        ),
                                        color = cs.primary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                                Text(
                                    text = item.note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            if (idx < commands.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = cs.outlineVariant.copy(alpha = 0.45f),
                                )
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
                        HearthFormat.openSshClient(context, rawTarget, fallbackUrl)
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
private fun TelemetryTile(
    label: String,
    value: String,
    detail: String,
    fraction: Float?,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    HearthMetricWell(
        modifier = modifier,
        contentPadding = PaddingValues(13.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = tabularStyle(MaterialTheme.typography.headlineSmall),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        if (fraction != null) {
            OpsMeterBar(fraction = fraction, color = accent, height = 5.dp)
        }
        Text(
            text = detail,
            style = tabularStyle(MaterialTheme.typography.labelSmall),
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
    val cs = MaterialTheme.colorScheme
    val dotColor = when {
        !device.configured -> cs.outline
        device.online -> sem.ok
        else -> cs.error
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
        // Connected vertical topology spine linking ONT -> Switch -> OpenWrt -> Armbian.
        Box(
            modifier = Modifier
                .width(46.dp)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            if (!isFirst) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .width(2.dp)
                        .fillMaxHeight(0.5f)
                        .background(cs.outlineVariant.copy(alpha = 0.7f)),
                )
            }
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .width(2.dp)
                        .fillMaxHeight(0.5f)
                        .background(cs.outlineVariant.copy(alpha = 0.7f)),
                )
            }
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(dotColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                OpsStatusDot(color = dotColor, size = 8.dp)
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 13.dp, horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = device.kind.label,
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (device.configured) "$statusText · ${device.detail}" else "$statusText · ${device.kind.role}",
                style = tabularStyle(MaterialTheme.typography.bodySmall),
                color = if (device.configured && !device.online) cs.error else cs.onSurfaceVariant,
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
                    color = cs.primary,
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
            style = tabularStyle(MaterialTheme.typography.titleSmall),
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
    badge: String? = null,
    onClick: () -> Unit,
) {
    val sem = LocalLabSemanticColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OpsStatusDot(color = statusColor, size = 8.dp)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = tabularStyle(MaterialTheme.typography.bodySmall),
                color = if (statusColor == MaterialTheme.colorScheme.error) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (badge != null) {
            OpsTag(
                label = badge,
                color = sem.warning,
                containerColor = sem.warningContainer,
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
