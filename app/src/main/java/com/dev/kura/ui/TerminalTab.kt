package com.dev.kura.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dev.kura.data.model.SshProfile
import com.dev.kura.data.network.ArmbianSshClient
import com.dev.kura.data.network.SshSessionHub

internal data class QuickCommand(val title: String, val note: String, val command: String)

internal val ARMBIAN_COMMANDS = listOf(
    QuickCommand(
        title = "Upgrade Armbian",
        note = "Runs the official Armbian updater (interactive, requires confirmation over SSH).",
        command = "armbian-upgrade",
    ),
    QuickCommand(
        title = "Update apt packages",
        note = "Refreshes Debian/Armbian package lists and upgrades installed packages.",
        command = "sudo apt update && sudo apt upgrade -y",
    ),
    QuickCommand(
        title = "Update Portainer (Watchtower)",
        note = "One-shot helper container to replace the Portainer image.",
        command = "docker run --rm -v /var/run/docker.sock:/var/run/docker.sock nickfedor/watchtower --run-once --cleanup portainer",
    ),
    QuickCommand(
        title = "Check disk usage on /",
        note = "Lists the 10 largest directories on eMMC without modifying files.",
        command = "du -xh --max-depth=1 / | sort -hr | head -n 10",
    ),
    QuickCommand(
        title = "Docker disk & containers",
        note = "Summary of images, volumes, and running containers.",
        command = "docker system df && docker ps --format 'table {{.Names}}\\t{{.Status}}'",
    ),
    QuickCommand(
        title = "Tailscale status",
        note = "Shows Tailscale peer status on Armbian.",
        command = "tailscale status",
    ),
)

internal val OPENWRT_COMMANDS = listOf(
    QuickCommand(
        title = "Tailscale status",
        note = "Shows Tailscale peer status on OpenWrt.",
        command = "tailscale status",
    ),
    QuickCommand(
        title = "Show SQM config",
        note = "Displays active CAKE queues from /etc/config/sqm.",
        command = "uci show sqm",
    ),
    QuickCommand(
        title = "Queue stats (tc)",
        note = "Inspects packet and drop counters on CAKE qdiscs.",
        command = "tc -s qdisc show",
    ),
    QuickCommand(
        title = "Recent system logs",
        note = "Shows the last 50 lines from OpenWrt logread.",
        command = "logread | tail -n 50",
    ),
    QuickCommand(
        title = "Update apk index",
        note = "Refreshes OpenWrt package lists (apk, not opkg).",
        command = "apk update",
    ),
    QuickCommand(
        title = "Dump ubus interfaces",
        note = "Shows live status for all VLAN, PPPoE, and Tailscale interfaces.",
        command = "ubus call network.interface dump",
    ),
)

internal fun quickCommandsFor(profile: SshProfile): List<QuickCommand> =
    if (profile == SshProfile.OPENWRT) OPENWRT_COMMANDS else ARMBIAN_COMMANDS

private val TERM_BG = Color(0xFF0B0E11)
private val TERM_BAR = Color(0xFF13181D)
private val TERM_BORDER = Color(0xFF28323B)
private val TERM_TEXT = Color(0xFFE6ECEB)
private val TERM_MUTED = Color(0xFF9AA8B5)
private val TERM_TEAL = Color(0xFF2FA6A0)
private val TERM_OK = Color(0xFF56C28E)
private val TERM_WARN = Color(0xFFE3B34C)
private val TERM_ERR = Color(0xFFE87A7A)

private fun isBatteryRestricted(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    return pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TerminalTab(
    state: HomelabUiState,
    vm: HomelabViewModel,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Observe SshSessionHub locally so high-frequency PTY output never recomposes sibling tabs.
    val sshState by SshSessionHub.state.collectAsState()
    val ssh = sshState
    var input by remember { mutableStateOf("") }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showQuickSheet by remember { mutableStateOf(false) }
    val vScroll = rememberScrollState()

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {}
    var batteryRestricted by remember(context) { mutableStateOf(isBatteryRestricted(context)) }
    // Re-check after returning from Android battery optimization settings.
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                batteryRestricted = isBatteryRestricted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun connectWithNotif(initialCmd: String?, profile: SshProfile = state.activeSshProfile) {
        requestNotifPermissionIfNeeded()
        vm.openSshTerminal(initialCmd, profile)
    }

    val activeProfile = state.activeSshProfile
    val quickCommands = quickCommandsFor(activeProfile)
    val fallbackUrl = ArmbianSshClient.fallbackUrlFor(activeProfile, state.config)
    val rawSshTarget = ArmbianSshClient.rawTargetFor(activeProfile, state.config)
    val endpoint = remember(activeProfile, state.config, state.secrets) {
        runCatching { ArmbianSshClient.resolveEndpoint(activeProfile, state.config, state.secrets) }.getOrNull()
    }
    val resolvedTarget = endpoint?.first?.display
    val hasSshCreds = endpoint?.second?.let {
        ArmbianSshClient.hasCredentials(it.authMode, it.password, it.privateKey)
    } ?: false

    LaunchedEffect(ssh.output.length) {
        vScroll.scrollTo(vScroll.maxValue)
    }

    val (statusLabel, statusColor) = when {
        ssh.awaitingTrust -> "Verifying" to TERM_WARN
        ssh.connecting -> "Connecting" to TERM_WARN
        ssh.connected -> "Connected" to TERM_OK
        ssh.error != null -> "Failed" to TERM_ERR
        else -> "Disconnected" to TERM_MUTED
    }

    fun submitInput(cmd: String) {
        if (!ssh.connected) return
        vm.sendSshLine(cmd, recordHistory = true)
        input = ""
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TERM_BG)
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TERM_BAR)
                .padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = ssh.targetLabel.ifBlank { resolvedTarget ?: "${activeProfile.label} Terminal" },
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                    fontWeight = FontWeight.SemiBold,
                    color = TERM_TEXT,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { showHistorySheet = true },
                    modifier = Modifier
                        .size(44.dp)
                        .semantics { contentDescription = "Command history" },
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, tint = TERM_TEXT)
                }
                IconButton(
                    onClick = { showQuickSheet = true },
                    modifier = Modifier
                        .size(44.dp)
                        .semantics { contentDescription = "Quick commands" },
                ) {
                    Icon(Icons.Rounded.Bolt, contentDescription = null, tint = TERM_TEXT)
                }
                if (ssh.connected || ssh.connecting) {
                    TerminalBarAction("Disconnect", TERM_ERR) { vm.disconnectSshTerminal() }
                } else {
                    TerminalBarAction("Connect", TERM_TEAL, enabled = hasSshCreds && resolvedTarget != null) {
                        connectWithNotif(null)
                    }
                }
            }
        }
        if (!ssh.connected && !ssh.connecting) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TERM_BAR)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                OpsSegmentedSwitch(
                    items = SshProfile.entries,
                    selectedItem = activeProfile,
                    labelOf = { it.label },
                    onSelect = vm::selectSshProfile,
                    containerColor = TERM_BG,
                    indicatorColor = Color(0xFF173535),
                    selectedTextColor = Color(0xFFA0E4E0),
                    unselectedTextColor = TERM_MUTED,
                    borderColor = TERM_BORDER,
                )
            }
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = TERM_BORDER)
            OpsOverlayProgress(
                visible = ssh.connecting,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                !ssh.connected && !ssh.connecting && !ssh.awaitingTrust && ssh.output.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (ssh.error != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = TERM_BAR,
                                border = BorderStroke(1.dp, TERM_ERR.copy(alpha = 0.6f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = ssh.error,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = TERM_ERR,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                        if (!hasSshCreds || resolvedTarget == null) {
                            Text(
                                text = "Configure the ${activeProfile.label} SSH target and password or OpenSSH key in Settings to open a session here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TERM_MUTED,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TerminalBarAction("Open Settings", TERM_TEAL, filled = true) { vm.selectTab(4) }
                                TerminalBarAction("External SSH app", TERM_TEXT) {
                                    HomelabFormat.openSshClient(context, rawSshTarget, fallbackUrl)
                                        .onFailure { err -> vm.postNotice(err.message ?: "Failed to open SSH app.") }
                                }
                            }
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                TerminalBarAction("Connect $resolvedTarget", TERM_TEAL, filled = true) {
                                    connectWithNotif(null)
                                }
                                TerminalBarAction("External SSH app", TERM_MUTED) {
                                    HomelabFormat.openSshClient(context, rawSshTarget, fallbackUrl)
                                        .onFailure { err -> vm.postNotice(err.message ?: "Failed to open SSH app.") }
                                }
                            }
                        }

                        if (batteryRestricted) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = TERM_BAR,
                                border = BorderStroke(1.dp, TERM_WARN.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                                )
                                            }.onFailure {
                                                vm.postNotice("Open App Info > Hearth > Battery > Unrestricted.")
                                            }
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Battery optimization is active. Set it to Unrestricted so SSH stays alive in background.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TERM_WARN,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    )
                                    Text(
                                        text = "Open",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = TERM_TEXT,
                                    )
                                }
                            }
                        }

                        if (state.sshHistory.isNotEmpty()) {
                            Text(
                                text = "Command history (${state.sshHistory.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = TERM_MUTED,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = TERM_BAR,
                                border = BorderStroke(1.dp, TERM_BORDER),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column {
                                    state.sshHistory.take(5).forEachIndexed { idx, cmd ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable(enabled = hasSshCreds && resolvedTarget != null) {
                                                    connectWithNotif(cmd)
                                                }
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = cmd,
                                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                                color = TERM_TEXT,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                                            )
                                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = TERM_TEAL, modifier = Modifier.size(16.dp))
                                        }
                                        if (idx < state.sshHistory.take(5).lastIndex) {
                                            HorizontalDivider(color = TERM_BORDER)
                                        }
                                    }
                                }
                            }
                        }

                        Text(
                            text = "${activeProfile.label} quick commands",
                            style = MaterialTheme.typography.labelMedium,
                            color = TERM_MUTED,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = TERM_BAR,
                            border = BorderStroke(1.dp, TERM_BORDER),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column {
                                quickCommands.forEachIndexed { idx, item ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                if (hasSshCreds && resolvedTarget != null) {
                                                    connectWithNotif(item.command)
                                                } else {
                                                    HomelabFormat.copyToClipboard(context, item.title, item.command)
                                                    vm.postNotice("Copied: ${item.title}. Configure SSH credentials in Settings.")
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = TERM_TEXT,
                                        )
                                        Text(
                                            text = item.command,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                            color = TERM_TEAL,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (idx < quickCommands.lastIndex) {
                                        HorizontalDivider(color = TERM_BORDER)
                                    }
                                }
                            }
                        }
                    }
                }
                ssh.awaitingTrust && ssh.output.isEmpty() -> {
                    Text(
                        text = "Waiting for SSH host key verification...",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = TERM_WARN,
                        modifier = Modifier.padding(14.dp),
                    )
                }
                ssh.connecting && ssh.output.isEmpty() -> {
                    Text(
                        text = "Connecting to ${ssh.targetLabel}...",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = TERM_MUTED,
                        modifier = Modifier.padding(14.dp),
                    )
                }
                else -> {
                    // Soft-wrap inside verticalScroll so long apt/dpkg lines remain fully visible on narrow screens.
                    SelectionContainer {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(vScroll)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = ssh.output.ifEmpty { "Session open. Waiting for output..." },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                ),
                                color = TERM_TEXT,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        if (ssh.error != null && ssh.output.isNotEmpty()) {
            Surface(color = TERM_BAR, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = ssh.error,
                        style = MaterialTheme.typography.labelSmall,
                        color = TERM_ERR,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TerminalBarAction("Reconnect", TERM_TEAL) { connectWithNotif(ssh.initialCommand) }
                }
            }
        }

        HorizontalDivider(color = TERM_BORDER)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TERM_BAR)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TerminalKey("Ctrl+C", ssh.connected) { vm.sendSshRaw(byteArrayOf(0x03)) }
            TerminalKey("Tab", ssh.connected) { vm.sendSshRaw(byteArrayOf(0x09)) }
            TerminalKey("Up", ssh.connected) { vm.sendSshRaw("\u001b[A".toByteArray(Charsets.US_ASCII)) }
            TerminalKey("Down", ssh.connected) { vm.sendSshRaw("\u001b[B".toByteArray(Charsets.US_ASCII)) }
            TerminalKey("y", ssh.connected) { vm.sendSshLine("y", recordHistory = false) }
            TerminalKey("n", ssh.connected) { vm.sendSshLine("n", recordHistory = false) }
            TerminalKey("Enter", ssh.connected) { vm.sendSshRaw(byteArrayOf(0x0D)) }
            TerminalKey("Clear", ssh.output.isNotEmpty()) { vm.clearSshOutput() }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TERM_BAR)
                .padding(start = 10.dp, end = 6.dp, top = 2.dp, bottom = 8.dp + LocalBottomBarPadding.current),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                enabled = ssh.connected,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                singleLine = true,
                placeholder = {
                    Text(
                        if (ssh.connected) "Type command and send" else "Connect SSH to type",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = TERM_MUTED,
                    )
                },
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    color = TERM_TEXT,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submitInput(input) }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = TERM_TEAL,
                    unfocusedBorderColor = TERM_BORDER,
                    disabledBorderColor = TERM_BORDER.copy(alpha = 0.5f),
                    focusedContainerColor = TERM_BG,
                    unfocusedContainerColor = TERM_BG,
                    disabledContainerColor = TERM_BG,
                    cursorColor = TERM_TEAL,
                    focusedTextColor = TERM_TEXT,
                    unfocusedTextColor = TERM_TEXT,
                    disabledTextColor = TERM_MUTED,
                ),
            )
            IconButton(
                onClick = { submitInput(input) },
                enabled = ssh.connected,
                modifier = Modifier
                    .size(44.dp)
                    .semantics { contentDescription = "Send SSH command" },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = null,
                    tint = if (ssh.connected) TERM_TEAL else TERM_MUTED.copy(alpha = 0.5f),
                )
            }
        }
    }

    if (showHistorySheet) {
        ModalBottomSheet(onDismissRequest = { showHistorySheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Command history", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (state.sshHistory.isNotEmpty()) {
                        OpsQuietButton(
                            text = "Clear all",
                            color = MaterialTheme.colorScheme.error,
                            onClick = {
                                vm.clearSshHistory()
                                showHistorySheet = false
                            },
                        )
                    }
                }
                if (state.sshHistory.isEmpty()) {
                    Text(
                        text = "No saved commands yet. Commands sent from Terminal appear here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    OpsPanel {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            state.sshHistory.forEachIndexed { idx, cmd ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            input = cmd
                                            showHistorySheet = false
                                        }
                                        .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = cmd,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 4.dp),
                                    )
                                    IconButton(
                                        onClick = {
                                            showHistorySheet = false
                                            if (ssh.connected) vm.sendSshLine(cmd, recordHistory = true)
                                            else connectWithNotif(cmd)
                                        },
                                        modifier = Modifier
                                            .size(44.dp)
                                            .semantics { contentDescription = "Run $cmd" },
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                    IconButton(
                                        onClick = { vm.removeSshHistoryItem(cmd) },
                                        modifier = Modifier
                                            .size(44.dp)
                                            .semantics { contentDescription = "Remove $cmd" },
                                    ) {
                                        Icon(Icons.Rounded.Close, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                                    }
                                }
                                if (idx < state.sshHistory.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showQuickSheet) {
        ModalBottomSheet(onDismissRequest = { showQuickSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("${activeProfile.label} quick commands", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OpsPanel {
                    quickCommands.forEachIndexed { idx, item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showQuickSheet = false
                                    if (ssh.connected) vm.sendSshLine(item.command, recordHistory = true)
                                    else connectWithNotif(item.command)
                                }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(item.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                item.command,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(item.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (idx < quickCommands.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
                OpsQuietButton(
                    text = "Open external SSH app",
                    icon = Icons.Rounded.Terminal,
                    onClick = {
                        showQuickSheet = false
                        HomelabFormat.openSshClient(context, rawSshTarget, fallbackUrl)
                            .onFailure { err -> vm.postNotice(err.message ?: "Failed to open SSH app.") }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun TerminalBarAction(
    label: String,
    accent: Color,
    enabled: Boolean = true,
    filled: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 44.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = if (filled && enabled) accent else TERM_BG,
            border = BorderStroke(1.dp, if (enabled) accent.copy(alpha = 0.65f) else TERM_BORDER),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                fontWeight = FontWeight.SemiBold,
                color = when {
                    !enabled -> TERM_MUTED.copy(alpha = 0.5f)
                    filled -> TERM_BG
                    else -> accent
                },
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun TerminalKey(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 44.dp, minWidth = 44.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = TERM_BG,
            border = BorderStroke(1.dp, TERM_BORDER),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                ),
                color = if (enabled) TERM_TEXT else TERM_MUTED.copy(alpha = 0.5f),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
    }
}
