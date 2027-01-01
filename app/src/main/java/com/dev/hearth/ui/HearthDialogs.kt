package com.dev.hearth.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dev.hearth.data.model.CriticalityKind
import com.dev.hearth.data.network.SshHostKeyCheck
import com.dev.hearth.ui.theme.LocalLabSemanticColors

@Composable
internal fun ConfirmDialog(
    pending: PendingConfirm,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val (title, body, confirmText, destructive) = when (pending) {
        is PendingConfirm.ContainerAction -> {
            val c = pending.container
            val extra = if (c.criticality != CriticalityKind.NONE) {
                "\nWarning: this is a critical container (${c.criticality.label})."
            } else ""
            val verb = pending.action.path.replaceFirstChar { it.uppercase() }
            DialogSpec(
                "$verb ${c.name}?",
                "Container ${c.name} (${c.image}) will be ${pending.action.path}ed.$extra",
                verb,
                pending.action.path == "stop",
            )
        }
        is PendingConfirm.UpdateContainer -> {
            val c = pending.container
            val notes = buildList {
                add("Image: ${c.image}")
                if (c.composeProject.isNotBlank()) {
                    add("This container belongs to stack ${c.composeProject}. Updating from the Stacks tab is safer so Compose stays in sync.")
                }
                if (c.isLatestTag) {
                    add("Tag uses :latest (not pinned to a specific version).")
                }
                if (c.criticality == CriticalityKind.DNS) {
                    add("DNS note: update Pi-hole and AdGuard Home one at a time, never together.")
                } else if (c.criticality != CriticalityKind.NONE) {
                    add("Warning: critical service (${c.criticality.label}).")
                }
                add("Safe sequence: pull image first, back up old container by renaming, create and start the new one. Automatically rolls back if create/start fails.")
            }
            DialogSpec(
                "Update ${c.name}?",
                notes.joinToString("\n\n"),
                "Pull & recreate",
                c.criticality != CriticalityKind.NONE,
            )
        }
        is PendingConfirm.StackAction -> {
            val s = pending.stack
            val extra = if (s.criticality != CriticalityKind.NONE) {
                "\nWarning: this is a critical stack (${s.criticality.label})."
            } else ""
            val verb = pending.action.path.replaceFirstChar { it.uppercase() }
            DialogSpec(
                "$verb stack ${s.name}?",
                "Stack ${s.name} will be ${pending.action.path}ed via Portainer.$extra",
                verb,
                pending.action.path == "stop",
            )
        }
        is PendingConfirm.UpdateStack -> {
            val s = pending.stack
            val notes = buildList {
                add("Redeploys Compose via Portainer CE API (pullImage=true, prune=false) while keeping all ${s.envCount} environment variables.")
                if (s.criticality == CriticalityKind.DNS) {
                    add("DNS note: update Pi-hole and AdGuard Home one at a time, never together.")
                } else if (s.criticality != CriticalityKind.NONE) {
                    add("Warning: critical stack (${s.criticality.label}).")
                }
            }
            DialogSpec(
                "Update stack ${s.name}?",
                notes.joinToString("\n\n"),
                "Pull & update",
                s.criticality != CriticalityKind.NONE,
            )
        }
        PendingConfirm.PruneDanglingImages -> DialogSpec(
            "Prune dangling images?",
            "Deletes only untagged (<none>) images unused by any container. Running and stopped containers remain untouched.",
            "Prune now",
            false,
        )
        is PendingConfirm.DisablePihole -> DialogSpec(
            "Disable Pi-hole blocking?",
            "Personal DNS blocking will stay off without a timer until you enable it again.",
            "Disable",
            true,
        )
        PendingConfirm.FlushPiholeLogs -> DialogSpec(
            "Clear Pi-hole v6 logs?",
            "Clears the last 24 hours of DNS query history from FTL via POST /api/action/flush/logs. Today's stats reset to zero.",
            "Clear logs",
            true,
        )
        PendingConfirm.RestartPiholeDns -> DialogSpec(
            "Clear Pi-hole v6 cache?",
            "Reloads FTL to flush the RAM DNS cache. DNS may pause briefly.",
            "Clear cache",
            true,
        )
        is PendingConfirm.DisableAdGuard -> DialogSpec(
            "Disable AdGuard Home protection?",
            "Family DNS protection will stay off without a timer until you enable it again.",
            "Disable",
            true,
        )
        PendingConfirm.ClearAdGuardLogs -> DialogSpec(
            "Clear AdGuard Home logs?",
            "Clears the DNS query log via POST /control/querylog_clear. Aggregate stats stay until reset separately.",
            "Clear logs",
            true,
        )
        PendingConfirm.ClearAdGuardCache -> DialogSpec(
            "Clear AdGuard Home cache?",
            "Flushes the internal DNS response cache via POST /control/cache_clear.",
            "Clear cache",
            false,
        )
        PendingConfirm.ResetAdGuardStats -> DialogSpec(
            "Reset AdGuard Home stats?",
            "Wipes all dashboard stats (queries, blocked count, avg latency) via POST /control/stats_reset. This cannot be undone.",
            "Reset stats",
            true,
        )
        is PendingConfirm.ResetSshHostKey -> DialogSpec(
            "Reset SSH host key?",
            "Removes the pinned fingerprint for ${pending.hostPort}. Do this only if the server was reinstalled or its host key changed intentionally.",
            "Reset host key",
            true,
        )
        is PendingConfirm.SaveDhcpPool -> {
            val stateWord = if (pending.enabled) "Enabled" else "Disabled"
            val dnsText = pending.customDnsRaw.trim().ifBlank { "default (router)" }
            val lanWarn = if (!pending.enabled && pending.pool.interfaceName.equals("lan", ignoreCase = true)) {
                "\n\nWarning: disabling DHCP on lan stops new IP assignments on your main LAN."
            } else ""
            DialogSpec(
                "Apply DHCP ${pending.pool.interfaceName}?",
                "Section: ${pending.pool.sectionName}\nStatus: $stateWord\nRange: start ${pending.start}, limit ${pending.limit}\nLease time: ${pending.leaseTime}\nDNS (option 6): $dnsText\n\nUses uci.apply with a 30s automatic rollback guard.$lanWarn",
                "Apply",
                !pending.enabled,
            )
        }
        is PendingConfirm.SaveStaticLease -> {
            val verb = if (pending.sectionName.isNullOrBlank()) "Add" else "Update"
            val hostLabel = pending.name.trim().ifBlank { "(unnamed)" }
            val leaseLabel = pending.leaseTime.trim().ifBlank { "default" }
            DialogSpec(
                "$verb static lease?",
                "Hostname: $hostLabel\nIP: ${pending.ip}\nMAC: ${pending.mac.uppercase()}\nLease time: $leaseLabel\n\nUses uci.apply with a 30s automatic rollback guard.",
                verb,
                false,
            )
        }
        is PendingConfirm.DeleteStaticLease -> {
            val label = pending.lease.name.ifBlank { pending.lease.ip.ifBlank { pending.lease.mac } }
            DialogSpec(
                "Delete static lease $label?",
                "Removes ${pending.lease.ip} (${pending.lease.mac}) from /etc/config/dhcp.\n\nUses uci.apply with a 30s automatic rollback guard.",
                "Delete",
                true,
            )
        }
        is PendingConfirm.SaveSqmQueue -> {
            val stateWord = if (pending.enabled) "Enabled" else "Disabled"
            DialogSpec(
                "Apply SQM ${pending.queue.interfaceName}?",
                "Section: ${pending.queue.sectionName}\nStatus: $stateWord\nDownload: ${pending.downloadKbps} kbit/s\nUpload: ${pending.uploadKbps} kbit/s\n\nUses uci.apply with a 30s automatic rollback guard. Changes are confirmed only if the router responds again.",
                "Apply",
                !pending.enabled,
            )
        }
        is PendingConfirm.ToggleFirewallEntry -> {
            val action = if (pending.enabled) "Enable" else "Disable"
            val isCriticalRule = !pending.enabled && isCriticalFirewallRule(pending.label)
            val warning = if (isCriticalRule) {
                "\n\nWarning: this rule affects SSH, DHCP, DNS, or LAN access. Disabling it can lock you out."
            } else ""
            DialogSpec(
                "$action ${pending.kind}?",
                "${pending.label} (${pending.sectionName}) will be ${action.lowercase()}d.\n\nUses uci.apply with a 30s automatic rollback guard.$warning",
                action,
                !pending.enabled,
            )
        }
        is PendingConfirm.InterfaceAction -> {
            val name = pending.interfaceName
            val isLan = name.equals("lan", ignoreCase = true)
            val note = when {
                isLan && pending.action == InterfacePowerAction.STOP ->
                    "Stopping lan cuts LAN access to OpenWrt and this app until re-enabled from another VLAN or console."
                isLan && pending.action == InterfacePowerAction.RESTART ->
                    "Warning: restarting lan over LAN can drop the connection before the start call completes. Prefer SSH if unsure."
                name.equals("wan", ignoreCase = true) ->
                    "This temporarily disconnects internet (PPPoE) while ${pending.action.label.lowercase()}ing wan."
                else ->
                    "Calls ubus network.interface.$name ${pending.action.label.lowercase()}."
            }
            DialogSpec(
                "${pending.action.label} interface $name?",
                note,
                pending.action.label,
                pending.action == InterfacePowerAction.STOP || isLan,
            )
        }
        PendingConfirm.RebootOpenWrt -> DialogSpec(
            "Reboot OpenWrt?",
            "Calls ubus system.reboot on your router. Internet (PPPoE), DHCP, and LAN access will drop for about 30-60 seconds.",
            "Reboot",
            true,
        )
        PendingConfirm.RebootArmbian -> DialogSpec(
            "Reboot Armbian?",
            "Runs systemctl reboot over SSH on your Armbian host. Docker containers, DNS (Pi-hole / AdGuard), and SSH will drop for about 30-60 seconds.",
            "Reboot",
            true,
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(12.dp),
                colors = if (destructive) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                Text(confirmText)
            }
        },
    )
}

private fun isCriticalFirewallRule(label: String): Boolean {
    val low = label.lowercase()
    return listOf("ssh", "dhcp", "dns", "lan").any { it in low }
}

private data class DialogSpec(
    val title: String,
    val body: String,
    val confirmText: String,
    val destructive: Boolean,
)

@Composable
internal fun TaskProgressDialog(
    progress: TaskProgressState,
    onClose: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val sem = LocalLabSemanticColors.current
    AlertDialog(
        onDismissRequest = { if (!progress.running) onClose() },
        shape = RoundedCornerShape(24.dp),
        containerColor = cs.surfaceContainerLow,
        title = { Text(progress.title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (progress.running) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        strokeCap = StrokeCap.Round,
                    )
                } else {
                    val isOk = progress.succeeded == true
                    OpsTag(
                        label = if (isOk) "Done" else "Failed",
                        color = if (isOk) sem.ok else cs.onErrorContainer,
                        containerColor = if (isOk) sem.okContainer else cs.errorContainer,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = cs.surfaceContainerHigh,
                ) {
                    SelectionContainer {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 80.dp, max = 320.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                        ) {
                            Text(
                                text = progress.lines.joinToString("\n"),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                ),
                                color = cs.onSurface,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose, enabled = !progress.running) {
                Text(if (progress.running) "Running..." else "Close")
            }
        },
    )
}

@Composable
internal fun ContainerLogDialog(
    log: LogDialogState,
    onClose: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onClose,
        shape = RoundedCornerShape(24.dp),
        containerColor = cs.surfaceContainerLow,
        title = { Text("Logs: ${log.containerName}", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    log.loading -> {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            strokeCap = StrokeCap.Round,
                        )
                        Text("Loading last 120 lines...", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    log.error != null -> {
                        Text(
                            text = log.error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.error,
                        )
                    }
                    log.text.isBlank() -> {
                        Text(
                            text = "No log output yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    else -> {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = cs.surfaceContainerHigh,
                        ) {
                            SelectionContainer {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 120.dp, max = 380.dp)
                                        .verticalScroll(rememberScrollState())
                                        .padding(12.dp),
                                ) {
                                    Text(
                                        text = log.text,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.5.sp,
                                        ),
                                        color = cs.onSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text("Close") }
        },
    )
}

@Composable
internal fun SshHostKeyTrustDialog(
    pending: PendingSshTrust,
    onDismiss: () -> Unit,
    onTrust: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    when (val check = pending.check) {
        is SshHostKeyCheck.Unknown -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                shape = RoundedCornerShape(24.dp),
                containerColor = cs.surfaceContainerLow,
                title = {
                    Text(
                        "Trust SSH host key?",
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "First connection to ${pending.targetDisplay}. Verify that this fingerprint matches your server before saving.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = cs.surfaceContainerHigh,
                        ) {
                            SelectionContainer {
                                Text(
                                    text = "${check.serverKey.hostPort}\n${check.serverKey.keyType}\n${check.serverKey.sha256}",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                    ),
                                    color = cs.primary,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                },
                confirmButton = {
                    Button(onClick = onTrust, shape = RoundedCornerShape(12.dp)) {
                        Text("Trust & save")
                    }
                },
            )
        }
        is SshHostKeyCheck.Mismatch -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                shape = RoundedCornerShape(24.dp),
                containerColor = cs.surfaceContainerLow,
                title = {
                    Text(
                        "SSH host key changed",
                        style = MaterialTheme.typography.titleLarge,
                        color = cs.error,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Connection to ${pending.targetDisplay} was blocked because the server fingerprint changed. This happens after a reinstall or a potential interception.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = cs.errorContainer.copy(alpha = 0.65f),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = "Saved:\n${check.expectedKey.keyType} ${check.expectedKey.sha256}\n\nServer now:\n${check.serverKey.keyType} ${check.serverKey.sha256}",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                    ),
                                    color = cs.onErrorContainer,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                        Text(
                            "If you reinstalled the server intentionally, reset its host key in Settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.error,
                            contentColor = cs.onError,
                        ),
                    ) {
                        Text("Close")
                    }
                },
            )
        }
    }
}
