package com.dev.hearth.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.hearth.ui.theme.LocalLabSemanticColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetworkTab(
    state: HearthUiState,
    vm: HearthViewModel,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val sem = LocalLabSemanticColors.current
    var pinningLease by remember { mutableStateOf<StaticLeaseDraft?>(null) }

    val shortcuts = remember(state.config) {
        listOf(
            "ONT Huawei" to state.config.ontUrl,
            "Ruijie eWeb" to state.config.switchUrl,
            "OpenWrt LuCI" to state.config.openWrtWebUrl,
            "Glances" to state.config.glancesUrl,
            "Portainer" to state.config.portainerUrl,
            "Pi-hole v6" to state.config.piholeUrl,
            "AdGuard Home" to state.config.adGuardUrl,
        ).filter { it.second.isNotBlank() }
    }

    val staticLeaseByMac = remember(state.openWrtStaticLeases) {
        buildMap {
            state.openWrtStaticLeases.forEach { staticLease ->
                if (staticLease.mac.isNotBlank()) put(staticLease.mac.lowercase(), staticLease)
                staticLease.extraMacs.forEach { extra ->
                    if (extra.isNotBlank()) put(extra.lowercase(), staticLease)
                }
            }
        }
    }
    val filteredLeases = remember(state.dhcpLeases, state.dhcpQuery) {
        val q = state.dhcpQuery.trim().lowercase()
        if (q.isEmpty()) state.dhcpLeases
        else state.dhcpLeases.filter {
            it.hostname.lowercase().contains(q) ||
                it.ipAddress.lowercase().contains(q) ||
                it.macAddress.lowercase().contains(q)
        }
    }

    val dnsScroll = rememberScrollState()
    val openWrtScroll = rememberScrollState()

    Column(modifier = Modifier.fillMaxSize()) {
        OpsSegmentedSwitch(
            items = NetworkViewMode.entries,
            selectedItem = state.networkViewMode,
            labelOf = { it.label },
            onSelect = vm::setNetworkViewMode,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )

        AnimatedContent(
            targetState = state.networkViewMode,
            transitionSpec = {
                val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { (it * 0.08f * dir).toInt() } +
                    fadeIn(tween(180)))
                    .togetherWith(
                        slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { (-it * 0.06f * dir).toInt() } +
                            fadeOut(tween(120)),
                    )
                    .using(SizeTransform(clip = false))
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            label = "network_view_mode",
        ) { mode ->
            if (mode == NetworkViewMode.OPENWRT) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(openWrtScroll)
                            .padding(horizontal = 16.dp),
                    ) {
                        OpenWrtPanel(state = state, vm = vm)
                    }
                    OpsOverlayProgress(
                        visible = state.openWrtLoading,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(dnsScroll)
                        .padding(horizontal = 16.dp),
                ) {
                    SectionLabel("DNS resolvers", modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        DnsControlPanel(
                            title = "Pi-hole v6",
                            audience = "Personal",
                            configured = state.config.piholeUrl.isNotBlank(),
                            loading = state.piholeLoading,
                            busyAction = state.piholeBusyAction,
                            error = state.piholeError,
                            blockingEnabled = state.pihole?.blockingEnabled,
                            blockedPercent = state.pihole?.percentBlocked,
                            statusText = state.pihole?.let { p ->
                                when {
                                    p.blockingEnabled -> "Active"
                                    p.timerSeconds != null && p.timerSeconds > 0L -> "Paused ${HearthFormat.formatLeaseDuration(p.timerSeconds)}"
                                    else -> "Disabled"
                                }
                            },
                            metrics = state.pihole?.let { p ->
                                listOf(
                                    "Queries" to HearthFormat.formatCount(p.totalQueries),
                                    "Blocked" to HearthFormat.formatCount(p.blockedQueries),
                                    "Clients" to p.activeClients.toString(),
                                    "Gravity" to HearthFormat.formatCount(p.domainsBlocked),
                                )
                            }.orEmpty(),
                            updateLabel = "Update gravity",
                            clearLogLabel = "Clear logs",
                            onOpenSettings = { vm.selectTab(4) },
                            onRetry = vm::refreshPihole,
                            onEnable = vm::requestPiholeEnable,
                            onPause5m = { vm.requestPiholeDisable(timerSeconds = 300) },
                            onDisable = { vm.requestPiholeDisable(timerSeconds = null) },
                            onUpdateLists = vm::requestPiholeGravityUpdate,
                            onClearCache = vm::requestPiholeClearCache,
                            onClearLogs = vm::requestPiholeFlushLogs,
                        )

                        DnsControlPanel(
                            title = "AdGuard Home",
                            audience = "Family",
                            configured = state.config.adGuardUrl.isNotBlank(),
                            loading = state.adGuardLoading,
                            busyAction = state.adGuardBusyAction,
                            error = state.adGuardError,
                            blockingEnabled = state.adGuard?.protectionEnabled,
                            blockedPercent = state.adGuard?.percentBlocked,
                            statusText = state.adGuard?.let { a ->
                                when {
                                    a.protectionEnabled -> "Active"
                                    a.disabledDurationMs > 0L -> "Paused ${HearthFormat.formatLeaseDuration(a.disabledDurationMs / 1000L)}"
                                    else -> "Disabled"
                                }
                            },
                            metrics = state.adGuard?.let { a ->
                                listOf(
                                    "Queries" to HearthFormat.formatCount(a.totalQueries),
                                    "Blocked" to HearthFormat.formatCount(a.blockedQueries),
                                    "Avg" to HearthFormat.formatMs(a.avgProcessingMs),
                                    "Version" to a.version.ifBlank { "-" },
                                )
                            }.orEmpty(),
                            updateLabel = "Update filters",
                            clearLogLabel = "Clear logs",
                            onOpenSettings = { vm.selectTab(4) },
                            onRetry = vm::refreshAdGuard,
                            onEnable = vm::requestAdGuardEnable,
                            onPause5m = { vm.requestAdGuardDisable(durationMs = 300_000L) },
                            onDisable = { vm.requestAdGuardDisable(durationMs = null) },
                            onUpdateLists = vm::requestAdGuardFilterUpdate,
                            onClearCache = vm::requestAdGuardClearCache,
                            onClearLogs = vm::requestAdGuardClearLogs,
                            onResetStats = vm::requestAdGuardResetStats,
                        )
                    }

                    SectionLabel(
                        text = "Active DHCP leases",
                        trailing = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (state.dhcpLeases.isNotEmpty()) {
                                    OpsTag(
                                        label = "${state.dhcpLeases.size} clients",
                                        color = cs.onSurfaceVariant,
                                        containerColor = cs.surfaceContainerHigh,
                                    )
                                }
                                if (state.config.openWrtUbusUrl.isNotBlank() && state.secrets.openWrtPassword.isNotBlank()) {
                                    OpsQuietButton(
                                        text = "Edit DHCP",
                                        icon = Icons.Rounded.Edit,
                                        color = cs.primary,
                                        onClick = {
                                            vm.setOpenWrtSection(OpenWrtSection.DHCP)
                                            vm.setNetworkViewMode(NetworkViewMode.OPENWRT)
                                        },
                                    )
                                }
                            }
                        },
                    )

                    OpsPanel(loading = state.dhcpLoading) {
                        if (state.config.openWrtUbusUrl.isBlank() || state.secrets.openWrtPassword.isBlank()) {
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
                        } else {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                state.dhcpError?.let { err ->
                                    Text(err, style = MaterialTheme.typography.bodySmall, color = cs.error)
                                    OpsOutlinedButton(text = "Retry", onClick = vm::refreshDhcp)
                                }
                                HearthSearchField(
                                    value = state.dhcpQuery,
                                    onValueChange = vm::setDhcpQuery,
                                    placeholder = "Search hostname, IP, or MAC",
                                )
                            }
                            if (!state.dhcpLoading && state.dhcpError == null && filteredLeases.isEmpty()) {
                                Text(
                                    text = if (state.dhcpLeases.isEmpty()) "No active DHCP leases."
                                    else "No leases match your search.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                )
                            } else {
                                filteredLeases.forEachIndexed { idx, lease ->
                                    if (idx > 0) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            color = cs.outlineVariant.copy(alpha = 0.45f),
                                        )
                                    }
                                    val existingStatic = staticLeaseByMac[lease.macAddress.lowercase()]
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(end = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = lease.hostname,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = cs.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Text(
                                                text = HearthFormat.formatLeaseDuration(lease.expiresSeconds),
                                                style = tabularStyle(MaterialTheme.typography.labelSmall),
                                                color = if (lease.expiresSeconds == null || lease.expiresSeconds > 0L) sem.ok
                                                else cs.onSurfaceVariant,
                                                maxLines = 1,
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "${lease.ipAddress} · ${lease.macAddress}",
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.5.sp,
                                                ),
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            OpsQuietButton(
                                                text = if (existingStatic != null) "Edit" else "Save",
                                                icon = if (existingStatic != null) Icons.Rounded.Edit else Icons.Rounded.Save,
                                                color = cs.primary,
                                                enabled = state.openWrtBusySection == null,
                                                onClick = {
                                                    pinningLease = if (existingStatic != null) {
                                                        StaticLeaseDraft(
                                                            sectionName = existingStatic.sectionName,
                                                            name = existingStatic.name,
                                                            mac = existingStatic.mac,
                                                            ip = existingStatic.ip,
                                                            leaseTime = existingStatic.leaseTime,
                                                            extraMacs = existingStatic.extraMacs,
                                                        )
                                                    } else {
                                                        StaticLeaseDraft(
                                                            name = lease.hostname.takeUnless { it == "(no hostname)" }.orEmpty(),
                                                            mac = lease.macAddress,
                                                            ip = lease.ipAddress,
                                                        )
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (shortcuts.isNotEmpty()) {
                        SectionLabel("Direct web UIs")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            shortcuts.forEach { (label, url) ->
                                OpsOutlinedButton(
                                    text = label,
                                    icon = Icons.Rounded.OpenInBrowser,
                                    onClick = {
                                        HearthFormat.openInCustomTab(context, url).onFailure { err ->
                                            vm.postNotice(err.message ?: "Failed to open URL.")
                                        }
                                    },
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.height(16.dp + LocalBottomBarPadding.current))
                }
            }
        }
    }

    pinningLease?.let { draft ->
        StaticLeaseEditSheet(
            draft = draft,
            onDismiss = { pinningLease = null },
            onSave = { name, mac, ip, leaseTime ->
                val section = draft.sectionName
                val extras = draft.extraMacs
                pinningLease = null
                vm.requestSaveStaticLease(section, name, mac, ip, leaseTime, extras)
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DnsControlPanel(
    title: String,
    audience: String,
    configured: Boolean,
    loading: Boolean,
    busyAction: String?,
    error: String?,
    blockingEnabled: Boolean?,
    blockedPercent: Double?,
    statusText: String?,
    metrics: List<Pair<String, String>>,
    updateLabel: String,
    clearLogLabel: String,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
    onEnable: () -> Unit,
    onPause5m: () -> Unit,
    onDisable: () -> Unit,
    onUpdateLists: () -> Unit,
    onClearCache: () -> Unit,
    onClearLogs: () -> Unit,
    onResetStats: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val sem = LocalLabSemanticColors.current
    val isBusy = busyAction != null
    var menuExpanded by remember { mutableStateOf(false) }

    OpsPanel(loading = loading || isBusy) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "· $audience",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (statusText != null) {
                        val isOk = !isBusy && blockingEnabled == true
                        OpsTag(
                            label = busyAction ?: statusText,
                            color = if (isOk) sem.ok else sem.warning,
                            containerColor = if (isOk) sem.okContainer else sem.warningContainer,
                        )
                    }
                    if (metrics.isNotEmpty()) {
                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                enabled = !isBusy,
                                modifier = Modifier
                                    .size(44.dp)
                                    .semantics { contentDescription = "$title maintenance actions" },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                if (blockingEnabled == true) {
                                    DropdownMenuItem(
                                        text = { Text("Disable blocking", color = cs.error) },
                                        leadingIcon = {
                                            Icon(Icons.Rounded.Block, contentDescription = null, tint = cs.error)
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onDisable()
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Clear cache") },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, tint = cs.onSurfaceVariant)
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onClearCache()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(clearLogLabel, color = cs.error) },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null, tint = cs.error)
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onClearLogs()
                                    },
                                )
                                if (onResetStats != null) {
                                    DropdownMenuItem(
                                        text = { Text("Reset stats", color = cs.error) },
                                        leadingIcon = {
                                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, tint = cs.error)
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onResetStats()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            when {
                !configured -> {
                    Text(
                        text = "URL is not set in Settings > DNS servers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    OpsOutlinedButton(text = "Open Settings", onClick = onOpenSettings)
                }
                error != null -> {
                    Text(error, style = MaterialTheme.typography.bodySmall, color = cs.error)
                    OpsOutlinedButton(text = "Retry", onClick = onRetry)
                }
                metrics.isNotEmpty() -> {
                    Column(
                        modifier = Modifier.padding(end = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Text(
                                text = HearthFormat.formatPercent(blockedPercent ?: 0.0),
                                style = tabularStyle(MaterialTheme.typography.headlineMedium),
                                color = cs.onSurface,
                            )
                            Text(
                                text = "queries blocked",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                        OpsMeterBar(
                            fraction = ((blockedPercent ?: 0.0) / 100.0).toFloat(),
                            color = if (blockingEnabled == true) cs.primary else sem.warning,
                        )
                        HearthMetricWell(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                metrics.forEach { (label, value) ->
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                        Text(
                                            text = value,
                                            style = tabularStyle(MaterialTheme.typography.titleSmall),
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    // Keep only daily primary controls visible; destructive maintenance lives in the overflow menu.
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (blockingEnabled == true) {
                            OpsOutlinedButton(
                                text = "Pause 5m",
                                icon = Icons.Rounded.Pause,
                                enabled = !isBusy,
                                onClick = onPause5m,
                            )
                        } else {
                            OpsPrimaryButton(
                                text = "Enable",
                                icon = Icons.Rounded.PlayArrow,
                                enabled = !isBusy,
                                onClick = onEnable,
                            )
                        }
                        OpsOutlinedButton(
                            text = updateLabel,
                            icon = Icons.Rounded.Sync,
                            enabled = !isBusy,
                            onClick = onUpdateLists,
                        )
                    }
                }
            }
        }
    }
}
