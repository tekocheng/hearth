package com.dev.hearth.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.hearth.data.model.OpenWrtDhcpPool
import com.dev.hearth.data.model.OpenWrtSqmQueue
import com.dev.hearth.data.model.SshProfile
import com.dev.hearth.data.network.OpenWrtUbusClient
import com.dev.hearth.ui.theme.LocalLabSemanticColors

internal data class StaticLeaseDraft(
    val sectionName: String? = null,
    val name: String = "",
    val mac: String = "",
    val ip: String = "",
    val leaseTime: String = "",
    val extraMacs: List<String> = emptyList(),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OpenWrtPanel(
    state: HearthUiState,
    vm: HearthViewModel,
) {
    val cs = MaterialTheme.colorScheme
    val sem = LocalLabSemanticColors.current
    var editingQueue by remember { mutableStateOf<OpenWrtSqmQueue?>(null) }
    var editingDhcpPool by remember { mutableStateOf<OpenWrtDhcpPool?>(null) }
    var editingStaticLease by remember { mutableStateOf<StaticLeaseDraft?>(null) }
    var showAllRules by remember { mutableStateOf(false) }

    if (state.config.openWrtUbusUrl.isBlank() || state.secrets.openWrtPassword.isBlank()) {
        OpsPanel {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "OpenWrt ubus not configured",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Add your OpenWrt ubus URL and password in Settings > OpenWrt & SSH to manage interfaces, DHCP, SQM, and firewall.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
                OpsOutlinedButton(text = "Open Settings", onClick = { vm.selectTab(4) })
            }
        }
        return
    }

    state.openWrtError?.let { err ->
        OpsPanel(modifier = Modifier.padding(bottom = 10.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(err, style = MaterialTheme.typography.bodySmall, color = cs.error)
                OpsOutlinedButton(text = "Retry", onClick = vm::refreshOpenWrtOverview)
            }
        }
    }

    // Secondary sub-section chips visually distinct from the top-level DNS & DHCP / OpenWrt segmented switch.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(top = 2.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OpenWrtSection.entries.forEach { section ->
            HearthFilterChip(
                label = section.label,
                selected = state.openWrtSection == section,
                onClick = { vm.setOpenWrtSection(section) },
            )
        }
    }

    if (state.openWrtSection == OpenWrtSection.SYSTEM) {
        state.openWrtBoard?.let { b ->
            SectionLabel("OpenWrt router", modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
            OpsPanel(loading = state.openWrtBusySection == "system:reboot") {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = b.model.ifBlank { b.hostname },
                                style = MaterialTheme.typography.titleMedium,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = listOfNotNull(
                                    b.release.takeIf { it.isNotBlank() },
                                    b.kernel.takeIf { it.isNotBlank() },
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        b.uptimeSeconds?.let { up ->
                            OpsTag(
                                label = "Up ${HearthFormat.formatUptime(up)}",
                                color = sem.ok,
                                containerColor = sem.okContainer,
                            )
                        }
                    }
                    val metrics = buildList {
                        b.load1?.let { add("Load" to String.format(java.util.Locale.US, "%.2f", it)) }
                        b.memUsedPercent?.let { add("RAM" to HearthFormat.formatPercent(it)) }
                    }
                    if (metrics.isNotEmpty()) {
                        HearthMetricWell(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                                metrics.forEach { (label, value) ->
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(label, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                                        Text(value, style = tabularStyle(MaterialTheme.typography.titleSmall), color = cs.onSurface)
                                    }
                                }
                            }
                        }
                        b.memUsedPercent?.let { pct ->
                            OpsMeterBar(
                                fraction = (pct / 100.0).toFloat(),
                                color = if (pct >= 85.0) sem.warning else cs.primary,
                            )
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        OpsOutlinedButton(
                            text = "Check Tailscale (SSH)",
                            icon = Icons.Rounded.Terminal,
                            onClick = { vm.openSshTerminal("tailscale status", SshProfile.OPENWRT) },
                        )
                        OpsQuietButton(
                            text = "Reboot",
                            icon = Icons.Rounded.RestartAlt,
                            color = cs.error,
                            enabled = state.openWrtBusySection == null,
                            onClick = vm::requestRebootOpenWrt,
                        )
                    }
                }
            }
        }

        SectionLabel(
            text = "Interfaces & VLANs",
            trailing = if (state.openWrtInterfaces.isNotEmpty()) {
                {
                    OpsTag(
                        label = "${state.openWrtInterfaces.count { it.up }}/${state.openWrtInterfaces.size} up",
                        color = cs.onSurfaceVariant,
                        containerColor = cs.surfaceContainerHigh,
                    )
                }
            } else null,
        )
        OpsPanel {
            if (state.openWrtInterfaces.isEmpty()) {
                Text(
                    text = if (state.openWrtLoading) "Loading interfaces..." else "No interface data yet. Tap refresh to retry.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                state.openWrtInterfaces.forEachIndexed { idx, iface ->
                    val isBusy = state.openWrtBusySection == "iface:${iface.name}"
                    Box {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OpsStatusDot(color = if (iface.up) sem.ok else cs.error)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${iface.name} · ${iface.device.ifBlank { "-" }}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val addr = (iface.ipv4Addresses + iface.ipv6Addresses).joinToString(", ")
                                        .ifBlank { "no IP address" }
                                    Text(
                                        text = "${iface.proto.ifBlank { "-" }} · $addr",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.5.sp,
                                        ),
                                        color = cs.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = if (iface.up) HearthFormat.formatUptime(iface.uptimeSeconds) else "Down",
                                    style = tabularStyle(MaterialTheme.typography.labelSmall),
                                    color = if (iface.up) sem.ok else cs.error,
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                if (iface.up) {
                                    OpsQuietButton(
                                        text = "Restart",
                                        icon = Icons.Rounded.RestartAlt,
                                        color = cs.primary,
                                        enabled = state.openWrtBusySection == null,
                                        onClick = { vm.requestInterfaceAction(iface.name, InterfacePowerAction.RESTART) },
                                    )
                                    OpsQuietButton(
                                        text = "Stop",
                                        icon = Icons.Rounded.Stop,
                                        color = cs.error,
                                        enabled = state.openWrtBusySection == null,
                                        onClick = { vm.requestInterfaceAction(iface.name, InterfacePowerAction.STOP) },
                                    )
                                } else {
                                    OpsQuietButton(
                                        text = "Start",
                                        icon = Icons.Rounded.PlayArrow,
                                        color = sem.ok,
                                        enabled = state.openWrtBusySection == null,
                                        onClick = { vm.requestInterfaceAction(iface.name, InterfacePowerAction.START) },
                                    )
                                }
                            }
                        }
                        OpsOverlayProgress(
                            visible = isBusy,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    }
                    if (idx < state.openWrtInterfaces.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = cs.outlineVariant.copy(alpha = 0.45f),
                        )
                    }
                }
            }
        }
    }

    if (state.openWrtSection == OpenWrtSection.DHCP) {
        SectionLabel("DHCP pools", modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
        OpsPanel {
            when {
                state.openWrtDhcpPoolsError != null -> {
                    Text(
                        text = state.openWrtDhcpPoolsError,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                state.openWrtDhcpPools.isEmpty() && state.openWrtLoading -> {
                    Text(
                        text = "Loading DHCP pools...",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                state.openWrtDhcpPools.isEmpty() -> {
                    Text(
                        text = "No DHCP pools found in /etc/config/dhcp.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                else -> {
                    state.openWrtDhcpPools.forEachIndexed { idx, pool ->
                        val isBusy = state.openWrtBusySection == "dhcp:${pool.sectionName}"
                        Box {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = pool.interfaceName,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = cs.onSurface,
                                        )
                                        OpsTag(
                                            label = if (pool.enabled) "Active" else "Off",
                                            color = if (pool.enabled) sem.ok else cs.onSurfaceVariant,
                                            containerColor = if (pool.enabled) sem.okContainer else cs.surfaceContainerHigh,
                                        )
                                    }
                                    val endOffset = pool.start + pool.limit - 1
                                    val dnsLabel = pool.customDns.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "default"
                                    Text(
                                        text = "Pool .${pool.start}-.$endOffset · lease ${pool.leaseTime} · DNS $dnsLabel",
                                        style = tabularStyle(MaterialTheme.typography.bodySmall),
                                        color = cs.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OpsOutlinedButton(
                                    text = if (isBusy) "..." else "Edit",
                                    icon = Icons.Rounded.Edit,
                                    enabled = state.openWrtBusySection == null,
                                    onClick = { editingDhcpPool = pool },
                                )
                            }
                            OpsOverlayProgress(
                                visible = isBusy,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                        if (idx < state.openWrtDhcpPools.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = cs.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                    }
                }
            }
        }

        SectionLabel(
            text = "Static DHCP leases",
            trailing = {
                OpsQuietButton(
                    text = "Add",
                    icon = Icons.Rounded.Add,
                    color = cs.primary,
                    enabled = state.openWrtBusySection == null,
                    onClick = { editingStaticLease = StaticLeaseDraft() },
                )
            },
        )
        OpsPanel {
            when {
                state.openWrtDhcpPoolsError != null -> {
                    Text(
                        text = state.openWrtDhcpPoolsError,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                state.openWrtStaticLeases.isEmpty() && state.openWrtLoading -> {
                    Text(
                        text = "Loading static leases...",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                state.openWrtStaticLeases.isEmpty() -> {
                    Text(
                        text = "No static reservations in /etc/config/dhcp. Tap Add here or Save on any active lease.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                else -> {
                    state.openWrtStaticLeases.forEachIndexed { idx, lease ->
                        val isBusy = state.openWrtBusySection == "host:${lease.sectionName}"
                        Box {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = lease.name.ifBlank { lease.ip.ifBlank { lease.mac } },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val extraMacSuffix = if (lease.extraMacs.isNotEmpty()) " (+${lease.extraMacs.size})" else ""
                                    val leaseSuffix = lease.leaseTime.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                                    Text(
                                        text = "${lease.ip} · ${lease.mac}$extraMacSuffix$leaseSuffix",
                                        style = tabularStyle(
                                            MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.5.sp,
                                            ),
                                        ),
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OpsQuietButton(
                                    text = "Edit",
                                    icon = Icons.Rounded.Edit,
                                    color = cs.primary,
                                    enabled = state.openWrtBusySection == null,
                                    onClick = {
                                        editingStaticLease = StaticLeaseDraft(
                                            sectionName = lease.sectionName,
                                            name = lease.name,
                                            mac = lease.mac,
                                            ip = lease.ip,
                                            leaseTime = lease.leaseTime,
                                            extraMacs = lease.extraMacs,
                                        )
                                    },
                                )
                                IconButton(
                                    onClick = { vm.requestDeleteStaticLease(lease) },
                                    enabled = state.openWrtBusySection == null,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .semantics { contentDescription = "Delete static lease" },
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = null,
                                        tint = if (state.openWrtBusySection == null) cs.error
                                        else cs.onSurfaceVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.size(19.dp),
                                    )
                                }
                            }
                            OpsOverlayProgress(
                                visible = isBusy,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                        if (idx < state.openWrtStaticLeases.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = cs.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                    }
                }
            }
        }
    }

    if (state.openWrtSection == OpenWrtSection.RULES) {
        SectionLabel("SQM bandwidth", modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
        OpsPanel {
            when {
                state.openWrtSqmError != null -> {
                    Text(
                        text = state.openWrtSqmError,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                state.openWrtSqm.isEmpty() && state.openWrtLoading -> {
                    Text(
                        text = "Loading SQM queues...",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                state.openWrtSqm.isEmpty() -> {
                    Text(
                        text = "No SQM queues found in /etc/config/sqm.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                else -> {
                    state.openWrtSqm.forEachIndexed { idx, q ->
                        val isBusy = state.openWrtBusySection == q.sectionName
                        Box {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = q.interfaceName.ifBlank { q.sectionName },
                                            style = MaterialTheme.typography.titleSmall,
                                            color = cs.onSurface,
                                        )
                                        OpsTag(
                                            label = if (q.enabled) "Active" else "Off",
                                            color = if (q.enabled) sem.ok else cs.onSurfaceVariant,
                                            containerColor = if (q.enabled) sem.okContainer else cs.surfaceContainerHigh,
                                        )
                                    }
                                    Text(
                                        text = "DL ${formatKbps(q.downloadKbps)} · UL ${formatKbps(q.uploadKbps)} · ${q.qdisc.ifBlank { "cake" }}",
                                        style = tabularStyle(MaterialTheme.typography.bodySmall),
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OpsOutlinedButton(
                                    text = if (isBusy) "..." else "Edit",
                                    icon = Icons.Rounded.Edit,
                                    enabled = state.openWrtBusySection == null,
                                    onClick = { editingQueue = q },
                                )
                            }
                            OpsOverlayProgress(
                                visible = isBusy,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                        if (idx < state.openWrtSqm.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = cs.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                    }
                }
            }
        }

        val fw = state.openWrtFirewall
        SectionLabel(
            text = "Firewall",
            trailing = fw?.let {
                {
                    OpsTag(
                        label = "${it.zones.size} zones · ${it.rules.size} rules",
                        color = cs.onSurfaceVariant,
                        containerColor = cs.surfaceContainerHigh,
                    )
                }
            },
        )
        if (fw == null) {
            OpsPanel {
                Text(
                    text = when {
                        state.openWrtFirewallError != null -> state.openWrtFirewallError
                        state.openWrtLoading -> "Loading firewall config..."
                        else -> "Firewall config unavailable."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.openWrtFirewallError != null) cs.error else cs.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            if (fw.zones.isNotEmpty()) {
                OpsPanel {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Zones", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            fw.zones.forEach { z ->
                                val masqNote = if (z.masq) " · MASQ" else ""
                                val isWan = z.name == "wan"
                                OpsTag(
                                    label = "${z.name} (${z.input}/${z.output}/${z.forward}$masqNote)",
                                    color = if (isWan) sem.warning else cs.onPrimaryContainer,
                                    containerColor = if (isWan) sem.warningContainer else cs.primaryContainer,
                                )
                            }
                        }
                    }
                }
            }

            if (fw.redirects.isNotEmpty()) {
                Box(modifier = Modifier.height(10.dp))
                OpsPanel {
                    Text(
                        text = "Port forwards",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                    )
                    fw.redirects.forEachIndexed { idx, redir ->
                        val isBusy = state.openWrtBusySection == redir.sectionName
                        Box {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        redir.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val mapping = "${redir.src}:${redir.srcDport} -> ${redir.destIp}:${redir.destPort.ifBlank { redir.srcDport }}"
                                    Text(
                                        text = listOfNotNull(redir.proto.takeIf { it.isNotBlank() }, mapping).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.5.sp,
                                        ),
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Switch(
                                    checked = redir.enabled,
                                    enabled = state.openWrtBusySection == null,
                                    onCheckedChange = { checked ->
                                        vm.requestToggleFirewallEntry(redir.sectionName, redir.name, "Port forward", checked)
                                    },
                                )
                            }
                            OpsOverlayProgress(
                                visible = isBusy,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                        if (idx < fw.redirects.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = cs.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                    }
                }
            }

            if (fw.rules.isNotEmpty()) {
                val visibleRules = if (showAllRules) fw.rules else fw.rules.take(8)
                Box(modifier = Modifier.height(10.dp))
                OpsPanel {
                    Text(
                        text = "Traffic rules",
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                    )
                    visibleRules.forEachIndexed { idx, rule ->
                        val isBusy = state.openWrtBusySection == rule.sectionName
                        Box {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = rule.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        val isAccept = rule.target.equals("ACCEPT", true)
                                        OpsTag(
                                            label = rule.target,
                                            color = if (isAccept) sem.ok else sem.warning,
                                            containerColor = if (isAccept) sem.okContainer else sem.warningContainer,
                                        )
                                    }
                                    val routeLabel = when {
                                        rule.src.isNotBlank() && rule.dest.isNotBlank() -> "${rule.src} -> ${rule.dest}"
                                        rule.src.isNotBlank() -> "from ${rule.src}"
                                        rule.dest.isNotBlank() -> "to ${rule.dest}"
                                        else -> null
                                    }
                                    val flow = listOfNotNull(
                                        routeLabel,
                                        rule.proto.takeIf { it.isNotBlank() },
                                        rule.destPort.takeIf { it.isNotBlank() }?.let { "port $it" },
                                    ).joinToString(" · ").ifBlank { "general rule" }
                                    Text(
                                        text = flow,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.5.sp,
                                        ),
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Switch(
                                    checked = rule.enabled,
                                    enabled = state.openWrtBusySection == null,
                                    onCheckedChange = { checked ->
                                        vm.requestToggleFirewallEntry(rule.sectionName, rule.name, "Firewall rule", checked)
                                    },
                                )
                            }
                            OpsOverlayProgress(
                                visible = isBusy,
                                modifier = Modifier.align(Alignment.TopCenter),
                            )
                        }
                        if (idx < visibleRules.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                color = cs.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                    }
                    if (fw.rules.size > 8) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = cs.outlineVariant.copy(alpha = 0.45f),
                        )
                        OpsQuietButton(
                            text = if (showAllRules) "Show fewer" else "Show all (${fw.rules.size})",
                            color = cs.primary,
                            onClick = { showAllRules = !showAllRules },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
    Box(modifier = Modifier.height(16.dp + LocalBottomBarPadding.current))

    editingDhcpPool?.let { pool ->
        DhcpPoolEditSheet(
            pool = pool,
            onDismiss = { editingDhcpPool = null },
            onSave = { enabled, start, limit, leaseTime, customDns ->
                editingDhcpPool = null
                vm.requestSaveDhcpPool(pool, enabled, start, limit, leaseTime, customDns)
            },
        )
    }

    editingStaticLease?.let { draft ->
        StaticLeaseEditSheet(
            draft = draft,
            onDismiss = { editingStaticLease = null },
            onSave = { name, mac, ip, leaseTime ->
                val section = draft.sectionName
                val extras = draft.extraMacs
                editingStaticLease = null
                vm.requestSaveStaticLease(section, name, mac, ip, leaseTime, extras)
            },
        )
    }

    editingQueue?.let { queue ->
        SqmEditSheet(
            queue = queue,
            onDismiss = { editingQueue = null },
            onSave = { enabled, dl, ul ->
                editingQueue = null
                vm.requestSaveSqmQueue(queue, enabled, dl, ul)
            },
        )
    }
}

private fun formatKbps(kbps: Int): String =
    if (kbps >= 1000) String.format(java.util.Locale.US, "%.1f Mbps", kbps / 1000.0)
    else "$kbps kbps"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DhcpPoolEditSheet(
    pool: OpenWrtDhcpPool,
    onDismiss: () -> Unit,
    onSave: (enabled: Boolean, start: Int, limit: Int, leaseTime: String, customDnsRaw: String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var enabled by remember(pool) { mutableStateOf(pool.enabled) }
    var startText by remember(pool) { mutableStateOf(pool.start.toString()) }
    var limitText by remember(pool) { mutableStateOf(pool.limit.toString()) }
    var leaseText by remember(pool) { mutableStateOf(pool.leaseTime) }
    var dnsText by remember(pool) { mutableStateOf(pool.customDns.joinToString(", ")) }
    val startVal = startText.trim().toIntOrNull()
    val limitVal = limitText.trim().toIntOrNull()
    val cleanLease = leaseText.trim().lowercase(java.util.Locale.ROOT)
    val leaseOk = Regex("""^(infinite|[1-9][0-9]*[smhd])$""").matches(cleanLease)
    val dnsValid = remember(dnsText) {
        runCatching {
            OpenWrtUbusClient.buildUpdatedDhcpOptions(emptyList(), dnsText)
        }.isSuccess
    }
    val rangeOverflow = startVal != null && limitVal != null && startVal + limitVal - 1 > 254
    val isValid = startVal != null && startVal in 1..65535 &&
        limitVal != null && limitVal in 1..65535 &&
        leaseOk && dnsValid

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = cs.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Edit DHCP ${pool.interfaceName}",
                style = MaterialTheme.typography.titleLarge,
            )
            if (pool.rawDhcpOptions.any { !it.startsWith("6,") }) {
                Text(
                    text = "Other dhcp_option entries are preserved when updating DNS.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Enable DHCP server", style = MaterialTheme.typography.titleSmall)
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it.filter(Char::isDigit) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    label = { Text("Start") },
                    isError = startText.isNotBlank() && (startVal == null || startVal !in 1..65535),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = limitText,
                    onValueChange = { limitText = it.filter(Char::isDigit) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    label = { Text("Limit") },
                    isError = limitText.isNotBlank() && (limitVal == null || limitVal !in 1..65535),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                )
            }
            if (rangeOverflow && startVal != null && limitVal != null) {
                Text(
                    text = "Note: start + limit exceeds .254 on a /24 subnet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalLabSemanticColors.current.warning,
                )
            }
            OutlinedTextField(
                value = leaseText,
                onValueChange = { leaseText = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("Lease time") },
                placeholder = { Text("12h") },
                supportingText = { Text("Example: 30m, 12h, 1d, or infinite") },
                isError = leaseText.isNotBlank() && !leaseOk,
                singleLine = true,
            )
            OutlinedTextField(
                value = dnsText,
                onValueChange = { dnsText = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("Custom DNS (option 6)") },
                placeholder = { Text("192.168.1.10") },
                supportingText = { Text("Comma-separated IPs. Leave blank for router default.") },
                isError = dnsText.isNotBlank() && !dnsValid,
                singleLine = true,
            )
            OpsPrimaryButton(
                text = "Apply (30s rollback)",
                enabled = isValid,
                onClick = {
                    if (startVal != null && limitVal != null) {
                        onSave(enabled, startVal, limitVal, cleanLease, dnsText)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SqmEditSheet(
    queue: OpenWrtSqmQueue,
    onDismiss: () -> Unit,
    onSave: (enabled: Boolean, downloadKbps: Int, uploadKbps: Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var enabled by remember(queue) { mutableStateOf(queue.enabled) }
    var dlText by remember(queue) { mutableStateOf(queue.downloadKbps.toString()) }
    var ulText by remember(queue) { mutableStateOf(queue.uploadKbps.toString()) }
    val dlVal = dlText.trim().toIntOrNull()
    val ulVal = ulText.trim().toIntOrNull()
    val isValid = dlVal != null && ulVal != null && dlVal in 0..10_000_000 && ulVal in 0..10_000_000

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = cs.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Edit SQM ${queue.interfaceName}",
                style = MaterialTheme.typography.titleLarge,
            )
            if (queue.interfaceName.startsWith("br-lan")) {
                Text(
                    text = "Note: on LAN/VLAN interfaces (${queue.interfaceName}), download/upload directions are from the router side (reversed from client perspective).",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Enable SQM queue", style = MaterialTheme.typography.titleSmall)
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            OutlinedTextField(
                value = dlText,
                onValueChange = { dlText = it.filter(Char::isDigit) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("Download (kbit/s)") },
                supportingText = { dlVal?.let { Text(formatKbps(it)) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
            OutlinedTextField(
                value = ulText,
                onValueChange = { ulText = it.filter(Char::isDigit) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("Upload (kbit/s)") },
                supportingText = { ulVal?.let { Text(formatKbps(it)) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
            OpsPrimaryButton(
                text = "Apply (30s rollback)",
                enabled = isValid,
                onClick = {
                    if (dlVal != null && ulVal != null) onSave(enabled, dlVal, ulVal)
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StaticLeaseEditSheet(
    draft: StaticLeaseDraft,
    onDismiss: () -> Unit,
    onSave: (name: String, mac: String, ip: String, leaseTime: String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var nameText by remember(draft) { mutableStateOf(draft.name) }
    var macText by remember(draft) { mutableStateOf(draft.mac) }
    var ipText by remember(draft) { mutableStateOf(draft.ip) }
    var leaseText by remember(draft) { mutableStateOf(draft.leaseTime) }
    val cleanName = nameText.trim()
    val cleanLease = leaseText.trim().lowercase(java.util.Locale.ROOT)
    val nameOk = cleanName.isEmpty() || Regex("""^[a-zA-Z0-9][a-zA-Z0-9._-]{0,62}$""").matches(cleanName)
    val macOk = remember(macText) { runCatching { OpenWrtUbusClient.normalizeAndValidateMac(macText) }.isSuccess }
    val ipOk = remember(ipText) { OpenWrtUbusClient.isValidIpv4(ipText) }
    val leaseOk = cleanLease.isEmpty() || Regex("""^(infinite|[1-9][0-9]*[smhd])$""").matches(cleanLease)
    val isValid = nameOk && macOk && ipOk && leaseOk

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = cs.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (draft.sectionName.isNullOrBlank()) "Add static DHCP lease" else "Edit static DHCP lease",
                style = MaterialTheme.typography.titleLarge,
            )
            OutlinedTextField(
                value = nameText,
                onValueChange = { nameText = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("Hostname (optional)") },
                placeholder = { Text("server-lan") },
                isError = !nameOk,
                singleLine = true,
            )
            OutlinedTextField(
                value = macText,
                onValueChange = { macText = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("MAC address") },
                placeholder = { Text("AA:BB:CC:DD:EE:01") },
                isError = macText.isNotBlank() && !macOk,
                singleLine = true,
            )
            if (draft.extraMacs.isNotEmpty()) {
                Text(
                    text = "Additional MACs preserved on save: ${draft.extraMacs.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = ipText,
                onValueChange = { ipText = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("IPv4 address") },
                placeholder = { Text("192.168.1.50") },
                isError = ipText.isNotBlank() && !ipOk,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                singleLine = true,
            )
            OutlinedTextField(
                value = leaseText,
                onValueChange = { leaseText = it },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                label = { Text("Lease time (optional)") },
                placeholder = { Text("12h") },
                supportingText = { Text("Leave blank for default, or use 30m, 12h, 1d, or infinite") },
                isError = !leaseOk,
                singleLine = true,
            )
            OpsPrimaryButton(
                text = "Apply (30s rollback)",
                enabled = isValid,
                onClick = { onSave(cleanName, macText.trim(), ipText.trim(), cleanLease) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
