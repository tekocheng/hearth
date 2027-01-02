package com.dev.hearth.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dev.hearth.data.model.SshProfile
import com.dev.hearth.data.model.TerminalStyle
import com.dev.hearth.data.model.TerminalStyledRun
import com.dev.hearth.data.network.ArmbianSshClient
import com.dev.hearth.data.network.SshSessionHub
import com.dev.hearth.data.storage.HearthStore
import com.dev.hearth.ui.theme.LocalLabSemanticColors
import com.dev.hearth.ui.theme.resolveTerminalAnsiColor

internal data class QuickCommand(
    val title: String,
    val note: String,
    val command: String,
    val requiresConfirm: Boolean = false,
)

private val PASSWORD_PROMPT_REGEX = Regex("""(?i)(password|passphrase|pin)[^:\n]*:\s*$""")

internal fun isPasswordPromptActive(output: String): Boolean {
    val lastLine = output.lineSequence().lastOrNull { it.isNotBlank() } ?: return false
    return PASSWORD_PROMPT_REGEX.containsMatchIn(lastLine)
}

internal val ARMBIAN_COMMANDS = listOf(
    QuickCommand(
        title = "Upgrade Armbian",
        note = "Runs the official Armbian updater (interactive, requires confirmation over SSH).",
        command = "armbian-upgrade",
        requiresConfirm = true,
    ),
    QuickCommand(
        title = "Update apt packages",
        note = "Refreshes Debian/Armbian package lists and upgrades installed packages.",
        command = "sudo apt update && sudo apt upgrade -y",
        requiresConfirm = true,
    ),
    QuickCommand(
        title = "Update Portainer (Watchtower)",
        note = "One-shot helper container to replace the Portainer image.",
        command = "docker run --rm -v /var/run/docker.sock:/var/run/docker.sock nickfedor/watchtower --run-once --cleanup portainer",
        requiresConfirm = true,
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
        requiresConfirm = true,
    ),
    QuickCommand(
        title = "Dump ubus interfaces",
        note = "Shows live status for all VLAN, PPPoE, and Tailscale interfaces.",
        command = "ubus call network.interface dump",
    ),
)

internal fun quickCommandsFor(profile: SshProfile): List<QuickCommand> =
    if (profile == SshProfile.OPENWRT) OPENWRT_COMMANDS else ARMBIAN_COMMANDS

private fun buildTerminalAnnotatedString(
    runs: List<TerminalStyledRun>,
    defaultFg: Color,
    defaultBg: Color,
    isDark: Boolean,
): AnnotatedString = buildAnnotatedString {
    for (run in runs) {
        val s = run.style
        if (s == TerminalStyle.DEFAULT) {
            append(run.text)
            continue
        }
        val fgCode = if (s.bold && s.fg in 0..7) s.fg + 8 else s.fg
        val rawFg = if (fgCode != TerminalStyle.DEFAULT_COLOR) resolveTerminalAnsiColor(fgCode, isDark) else Color.Unspecified
        val rawBg = if (s.bg != TerminalStyle.DEFAULT_COLOR) resolveTerminalAnsiColor(s.bg, isDark) else Color.Unspecified
        val fg = if (s.inverse) {
            if (rawBg != Color.Unspecified) rawBg else defaultBg
        } else {
            rawFg
        }
        val bg = if (s.inverse) {
            if (rawFg != Color.Unspecified) rawFg else defaultFg
        } else {
            rawBg
        }
        val finalFg = if (s.dim) {
            (if (fg != Color.Unspecified) fg else defaultFg).copy(alpha = 0.68f)
        } else {
            fg
        }
        withStyle(
            SpanStyle(
                color = finalFg,
                background = bg,
                fontWeight = if (s.bold) FontWeight.Bold else null,
                fontStyle = if (s.italic) FontStyle.Italic else null,
                textDecoration = if (s.underline) TextDecoration.Underline else null,
            ),
        ) {
            append(run.text)
        }
    }
}

private fun isBatteryRestricted(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    return pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TerminalTab(
    state: HearthUiState,
    vm: HearthViewModel,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cs = MaterialTheme.colorScheme
    val sem = LocalLabSemanticColors.current
    val isDarkTerminal = cs.background.luminance() < 0.5f
    val terminalCanvas = if (isDarkTerminal) cs.surfaceContainerLowest else cs.surface
    // Observe SshSessionHub locally so high-frequency PTY output never recomposes sibling tabs.
    val sshState by SshSessionHub.state.collectAsState()
    val ssh = sshState
    var input by remember { mutableStateOf("") }
    var showHistorySheet by remember { mutableStateOf(false) }
    var showQuickSheet by remember { mutableStateOf(false) }
    // Keep one stable MutableState so pointerInput(Unit) never writes into an orphaned state after the first zoom.
    var fontSizeSp by remember { mutableFloatStateOf(state.terminalFontSizeSp) }
    var pinching by remember { mutableStateOf(false) }
    LaunchedEffect(state.terminalFontSizeSp) {
        if (!pinching) fontSizeSp = state.terminalFontSizeSp
    }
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
        ssh.awaitingTrust -> "Verifying host key" to sem.warning
        ssh.connecting -> "Connecting" to sem.warning
        ssh.connected -> "Connected" to sem.ok
        ssh.error != null -> "Failed" to cs.error
        else -> "Disconnected" to cs.onSurfaceVariant
    }

    val maskingPassword = remember(ssh.output) { isPasswordPromptActive(ssh.output) }

    fun submitInput(cmd: String) {
        if (!ssh.connected) return
        vm.sendSshLine(cmd, recordHistory = !maskingPassword)
        input = ""
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(terminalCanvas)
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.background),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OpsStatusDot(color = statusColor, size = 8.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = ssh.targetLabel.ifBlank { resolvedTarget ?: "${activeProfile.label} Terminal" },
                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor,
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OpsIconButton(
                        icon = Icons.Rounded.History,
                        contentDescription = "Command history",
                        onClick = { showHistorySheet = true },
                    )
                    OpsIconButton(
                        icon = Icons.Rounded.Bolt,
                        contentDescription = "Quick commands",
                        onClick = { showQuickSheet = true },
                    )
                    if (ssh.connected || ssh.connecting) {
                        OpsQuietButton(
                            text = "Stop",
                            color = cs.error,
                            onClick = vm::disconnectSshTerminal,
                        )
                    }
                }
            }
            if (!ssh.connected && !ssh.connecting) {
                OpsSegmentedSwitch(
                    items = SshProfile.entries,
                    selectedItem = activeProfile,
                    labelOf = { it.label },
                    onSelect = vm::selectSshProfile,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth()) {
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
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier.widthIn(max = 320.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            HearthIconBadge(
                                icon = Icons.Rounded.Terminal,
                                containerColor = cs.primaryContainer,
                                iconTint = cs.onPrimaryContainer,
                                size = 56.dp,
                                iconSize = 26.dp,
                                cornerRadius = 18.dp,
                            )
                            Text(
                                text = resolvedTarget ?: "${activeProfile.label} SSH",
                                style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
                                color = cs.onBackground,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = when {
                                    ssh.error != null -> ssh.error
                                    !hasSshCreds || resolvedTarget == null -> "Configure SSH credentials in Settings > OpenWrt & SSH."
                                    else -> "Ready for an interactive shell. Use the top bar for command history and quick commands."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (ssh.error != null) cs.error else cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                if (!hasSshCreds || resolvedTarget == null) {
                                    OpsPrimaryButton(
                                        text = "Open Settings",
                                        onClick = { vm.selectTab(4) },
                                    )
                                } else {
                                    OpsPrimaryButton(
                                        text = "Connect",
                                        onClick = { connectWithNotif(null) },
                                    )
                                }
                                OpsOutlinedButton(
                                    text = "External SSH",
                                    onClick = {
                                        HearthFormat.openSshClient(context, rawSshTarget, fallbackUrl)
                                            .onFailure { err -> vm.postNotice(err.message ?: "Failed to open SSH app.") }
                                    },
                                )
                            }
                            if (batteryRestricted) {
                                OpsQuietButton(
                                    text = "Disable battery optimization",
                                    color = sem.warning,
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }.onFailure {
                                            vm.postNotice("Open App Info > Hearth > Battery > Unrestricted.")
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                ssh.awaitingTrust && ssh.output.isEmpty() -> {
                    Text(
                        text = "Waiting for SSH host key verification...",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = sem.warning,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                ssh.connecting && ssh.output.isEmpty() -> {
                    Text(
                        text = "Connecting to ${ssh.targetLabel}...",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                else -> {
                    // Soft-wrap inside verticalScroll; two-finger pinch adjusts font size without blocking scroll or copy.
                    val renderedOutput = remember(ssh.styledOutput, ssh.output, cs.onBackground, terminalCanvas, isDarkTerminal) {
                        if (ssh.styledOutput.isNotEmpty()) {
                            buildTerminalAnnotatedString(ssh.styledOutput, cs.onBackground, terminalCanvas, isDarkTerminal)
                        } else {
                            AnnotatedString(ssh.output.ifEmpty { "Session open. Waiting for output..." })
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    var wasPinching = false
                                    do {
                                        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                                        val pressedCount = event.changes.count { it.pressed }
                                        if (pressedCount >= 2 || wasPinching) {
                                            if (pressedCount >= 2) {
                                                val zoom = event.calculateZoom()
                                                if (zoom.isFinite() && zoom != 1f) {
                                                    wasPinching = true
                                                    pinching = true
                                                    fontSizeSp = (fontSizeSp * zoom).coerceIn(
                                                        HearthStore.MIN_TERMINAL_FONT_SP,
                                                        HearthStore.MAX_TERMINAL_FONT_SP,
                                                    )
                                                }
                                            }
                                            if (wasPinching) {
                                                event.changes.forEach { if (it.pressed) it.consume() }
                                            }
                                        }
                                    } while (event.changes.any { it.pressed })
                                    if (wasPinching) {
                                        pinching = false
                                        val snapped = kotlin.math.round(
                                            fontSizeSp.coerceIn(
                                                HearthStore.MIN_TERMINAL_FONT_SP,
                                                HearthStore.MAX_TERMINAL_FONT_SP,
                                            ) * 2f,
                                        ) / 2f
                                        fontSizeSp = snapped
                                        vm.setTerminalFontSizeSp(snapped)
                                    }
                                }
                            },
                    ) {
                        SelectionContainer {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(vScroll)
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                            ) {
                                Text(
                                    text = renderedOutput,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = fontSizeSp.sp,
                                        lineHeight = (fontSizeSp * 1.45f).sp,
                                    ),
                                    color = cs.onBackground,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        if (pinching) {
                            Surface(
                                color = cs.surfaceContainerHigh,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(12.dp),
                            ) {
                                Text(
                                    text = String.format(java.util.Locale.US, "%.1f sp", fontSizeSp),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = cs.onSurface,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (ssh.error != null && ssh.output.isNotEmpty()) {
            Surface(color = cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = ssh.error,
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    OpsQuietButton(
                        text = "Reconnect",
                        color = cs.onErrorContainer,
                        onClick = { connectWithNotif(null) },
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(cs.background)
                .padding(top = 6.dp, bottom = 8.dp + LocalBottomBarPadding.current),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    enabled = ssh.connected,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                    singleLine = true,
                    placeholder = {
                        Text(
                            when {
                                !ssh.connected -> "Connect SSH to type"
                                maskingPassword -> "Enter password (hidden)"
                                else -> "Type command"
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = cs.onSurfaceVariant,
                        )
                    },
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        color = cs.onSurface,
                    ),
                    visualTransformation = if (maskingPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Send,
                        autoCorrectEnabled = !maskingPassword,
                        keyboardType = if (maskingPassword) KeyboardType.Password else KeyboardType.Text,
                    ),
                    keyboardActions = KeyboardActions(onSend = { submitInput(input) }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = cs.primary,
                        unfocusedBorderColor = Color.Transparent,
                        disabledBorderColor = Color.Transparent,
                        focusedContainerColor = cs.surface,
                        unfocusedContainerColor = cs.surfaceContainerHigh,
                        disabledContainerColor = cs.surfaceContainerHigh.copy(alpha = 0.55f),
                        cursorColor = cs.primary,
                        focusedTextColor = cs.onSurface,
                        unfocusedTextColor = cs.onSurface,
                        disabledTextColor = cs.onSurfaceVariant,
                    ),
                )
                Surface(
                    onClick = { submitInput(input) },
                    enabled = ssh.connected,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = "Send SSH command" },
                    shape = RoundedCornerShape(14.dp),
                    color = if (ssh.connected) cs.primary else cs.surfaceContainerHigh,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = null,
                            tint = if (ssh.connected) cs.onPrimary else cs.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }

    if (showHistorySheet) {
        ModalBottomSheet(
            onDismissRequest = { showHistorySheet = false },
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Command history", style = MaterialTheme.typography.titleLarge)
                    if (state.sshHistory.isNotEmpty()) {
                        OpsQuietButton(
                            text = "Clear all",
                            color = cs.error,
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
                        color = cs.onSurfaceVariant,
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
                                        .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = cmd,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 6.dp),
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
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = cs.primary)
                                    }
                                    IconButton(
                                        onClick = { vm.removeSshHistoryItem(cmd) },
                                        modifier = Modifier
                                            .size(44.dp)
                                            .semantics { contentDescription = "Remove $cmd" },
                                    ) {
                                        Icon(Icons.Rounded.Close, contentDescription = null, tint = cs.onSurfaceVariant, modifier = Modifier.size(17.dp))
                                    }
                                }
                                if (idx < state.sshHistory.lastIndex) {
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
        }
    }

    if (showQuickSheet) {
        QuickCommandsSheet(
            title = "${activeProfile.label} quick commands",
            commands = quickCommands,
            onRunCommand = { item ->
                if (ssh.connected) vm.sendSshLine(item.command, recordHistory = true)
                else connectWithNotif(item.command)
            },
            onOpenExternalSsh = {
                HearthFormat.openSshClient(context, rawSshTarget, fallbackUrl)
                    .onFailure { err -> vm.postNotice(err.message ?: "Failed to open SSH app.") }
            },
            onDismiss = { showQuickSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickCommandsSheet(
    title: String,
    commands: List<QuickCommand>,
    onRunCommand: (QuickCommand) -> Unit,
    onOpenExternalSsh: () -> Unit,
    onDismiss: () -> Unit,
    subtitle: String? = null,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    var pendingConfirm by remember { mutableStateOf<QuickCommand?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                Text(title, style = MaterialTheme.typography.titleLarge)
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            OpsPanel(modifier = Modifier.weight(1f, fill = false)) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    commands.forEachIndexed { idx, item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (item.requiresConfirm) {
                                        pendingConfirm = item
                                    } else {
                                        onDismiss()
                                        onRunCommand(item)
                                    }
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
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
                            Text(item.note, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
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
            if (!primaryActionLabel.isNullOrBlank() && onPrimaryAction != null) {
                OpsPrimaryButton(
                    text = primaryActionLabel,
                    icon = Icons.Rounded.Terminal,
                    onClick = {
                        onDismiss()
                        onPrimaryAction()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OpsQuietButton(
                text = "Open external SSH app",
                icon = Icons.Rounded.Terminal,
                onClick = {
                    onDismiss()
                    onOpenExternalSsh()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    pendingConfirm?.let { cmd ->
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = { Text("Run ${cmd.title}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = cmd.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = cs.surfaceContainerLow,
                    ) {
                        Text(
                            text = cmd.command,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                            ),
                            color = cs.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
            },
            confirmButton = {
                OpsPrimaryButton(
                    text = "Run",
                    onClick = {
                        pendingConfirm = null
                        onDismiss()
                        onRunCommand(cmd)
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.defaultMinSize(minHeight = 44.dp, minWidth = 44.dp),
        shape = RoundedCornerShape(10.dp),
        color = cs.surfaceContainerHigh,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                ),
                color = if (enabled) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.45f),
            )
        }
    }
}
