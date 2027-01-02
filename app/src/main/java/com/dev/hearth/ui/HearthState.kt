package com.dev.hearth.ui

import com.dev.hearth.data.model.AdGuardSummary
import com.dev.hearth.data.model.AppLockSettings
import com.dev.hearth.data.model.DeviceEndpointConfig
import com.dev.hearth.data.model.DeviceKind
import com.dev.hearth.data.model.DeviceReachability
import com.dev.hearth.data.model.DhcpLeaseItem
import com.dev.hearth.data.model.DiscoveryCandidate
import com.dev.hearth.data.model.DockerContainerItem
import com.dev.hearth.data.model.DockerDiskSummary
import com.dev.hearth.data.model.DockerStackItem
import com.dev.hearth.data.model.GlancesSummary
import com.dev.hearth.data.model.HearthSecrets
import com.dev.hearth.data.model.ImageUpdateInfo
import com.dev.hearth.data.model.NetworkHint
import com.dev.hearth.data.model.NotificationSettings
import com.dev.hearth.data.model.OpenWrtBoardInfo
import com.dev.hearth.data.model.OpenWrtDhcpPool
import com.dev.hearth.data.model.OpenWrtFirewallSnapshot
import com.dev.hearth.data.model.OpenWrtInterfaceInfo
import com.dev.hearth.data.model.OpenWrtSqmQueue
import com.dev.hearth.data.model.OpenWrtStaticLease
import com.dev.hearth.data.model.PiholeSummary
import com.dev.hearth.data.model.PortainerEndpointInfo
import com.dev.hearth.data.model.SshKnownHost
import com.dev.hearth.data.model.SshProfile
import com.dev.hearth.data.model.SshTerminalState
import com.dev.hearth.data.model.ThemePreference
import com.dev.hearth.data.network.ContainerPowerAction
import com.dev.hearth.data.network.SshHostKeyCheck

enum class DockerViewMode(val label: String) {
    STACKS("Stacks"),
    CONTAINERS("Containers"),
}

enum class NetworkViewMode(val label: String) {
    DNS_DHCP("DNS & DHCP"),
    OPENWRT("OpenWrt"),
}

enum class OpenWrtSection(val label: String) {
    SYSTEM("System"),
    DHCP("DHCP"),
    RULES("SQM & FW"),
}

enum class DockerFilter(val label: String) {
    ALL("All"),
    UPDATES("Updates"),
    RUNNING("Running"),
    STOPPED("Stopped"),
    CRITICAL("Critical"),
}

enum class InterfacePowerAction(val label: String) {
    START("Start"),
    STOP("Stop"),
    RESTART("Restart"),
}

sealed interface PendingConfirm {
    data class ContainerAction(
        val container: DockerContainerItem,
        val action: ContainerPowerAction,
    ) : PendingConfirm

    data class UpdateContainer(val container: DockerContainerItem) : PendingConfirm

    data class StackAction(
        val stack: DockerStackItem,
        val action: ContainerPowerAction,
    ) : PendingConfirm

    data class UpdateStack(val stack: DockerStackItem) : PendingConfirm

    data object PruneDanglingImages : PendingConfirm

    data class DisablePihole(val timerSeconds: Int?) : PendingConfirm

    data object FlushPiholeLogs : PendingConfirm

    data object RestartPiholeDns : PendingConfirm

    data class DisableAdGuard(val durationMs: Long?) : PendingConfirm

    data object ClearAdGuardLogs : PendingConfirm

    data object ClearAdGuardCache : PendingConfirm

    data object ResetAdGuardStats : PendingConfirm

    data class ResetSshHostKey(val hostPort: String) : PendingConfirm

    data class SaveDhcpPool(
        val pool: OpenWrtDhcpPool,
        val enabled: Boolean,
        val start: Int,
        val limit: Int,
        val leaseTime: String,
        val customDnsRaw: String,
    ) : PendingConfirm

    data class SaveStaticLease(
        val sectionName: String?,
        val name: String,
        val mac: String,
        val ip: String,
        val leaseTime: String,
        val extraMacs: List<String> = emptyList(),
    ) : PendingConfirm

    data class DeleteStaticLease(
        val lease: OpenWrtStaticLease,
    ) : PendingConfirm

    data class SaveSqmQueue(
        val queue: OpenWrtSqmQueue,
        val enabled: Boolean,
        val downloadKbps: Int,
        val uploadKbps: Int,
    ) : PendingConfirm

    data class ToggleFirewallEntry(
        val sectionName: String,
        val label: String,
        val kind: String,
        val enabled: Boolean,
    ) : PendingConfirm

    data class InterfaceAction(
        val interfaceName: String,
        val action: InterfacePowerAction,
    ) : PendingConfirm

    data object RebootOpenWrt : PendingConfirm

    data object RebootArmbian : PendingConfirm
}

data class PendingSshTrust(
    val check: SshHostKeyCheck,
    val targetDisplay: String,
    val retryKind: String,
)

data class TaskProgressState(
    val title: String,
    val running: Boolean,
    val lines: List<String>,
    val succeeded: Boolean? = null,
)

data class LogDialogState(
    val containerName: String,
    val loading: Boolean,
    val text: String,
    val error: String? = null,
)

data class HearthUiState(
    val selectedTab: Int = 0,
    val config: DeviceEndpointConfig = DeviceEndpointConfig(),
    val secrets: HearthSecrets = HearthSecrets(),
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val dynamicColor: Boolean = false,
    val terminalFontSizeSp: Float = 11.5f,
    val notificationSettings: NotificationSettings = NotificationSettings(),
    val ownerVerified: Boolean = false,
    val ownerVerifyBusy: Boolean = false,
    val ownerVerifyError: String? = null,
    val appLockSettings: AppLockSettings = AppLockSettings(),
    val isAppLocked: Boolean = false,
    val appLockError: String? = null,
    val showSetupWizard: Boolean = false,
    val settingsRevision: Int = 0,
    val devices: List<DeviceReachability> = DeviceKind.entries.map {
        DeviceReachability(it, "", configured = false, online = false, detail = "URL not set")
    },
    val reachabilityLoading: Boolean = false,
    val endpoints: List<PortainerEndpointInfo> = emptyList(),
    val activeEndpointId: Int? = null,
    val dockerViewMode: DockerViewMode = DockerViewMode.STACKS,
    val stacks: List<DockerStackItem> = emptyList(),
    val stacksError: String? = null,
    val busyStackIds: Set<Int> = emptySet(),
    val busyContainerIds: Set<String> = emptySet(),
    val containers: List<DockerContainerItem> = emptyList(),
    val dockerLoading: Boolean = false,
    val dockerError: String? = null,
    val diskSummary: DockerDiskSummary? = null,
    val pruningImages: Boolean = false,
    val imageUpdates: Map<String, ImageUpdateInfo> = emptyMap(),
    val checkingUpdates: Boolean = false,
    val updateCheckStatus: String = "",
    val dockerQuery: String = "",
    val dockerFilter: DockerFilter = DockerFilter.ALL,
    val glances: GlancesSummary? = null,
    val glancesLoading: Boolean = false,
    val glancesError: String? = null,
    val pihole: PiholeSummary? = null,
    val piholeLoading: Boolean = false,
    val piholeBusyAction: String? = null,
    val piholeError: String? = null,
    val adGuard: AdGuardSummary? = null,
    val adGuardLoading: Boolean = false,
    val adGuardBusyAction: String? = null,
    val adGuardError: String? = null,
    val dhcpLeases: List<DhcpLeaseItem> = emptyList(),
    val dhcpLoading: Boolean = false,
    val dhcpError: String? = null,
    val dhcpQuery: String = "",
    val networkViewMode: NetworkViewMode = NetworkViewMode.DNS_DHCP,
    val openWrtSection: OpenWrtSection = OpenWrtSection.SYSTEM,
    val openWrtBoard: OpenWrtBoardInfo? = null,
    val openWrtInterfaces: List<OpenWrtInterfaceInfo> = emptyList(),
    val openWrtDhcpPools: List<OpenWrtDhcpPool> = emptyList(),
    val openWrtStaticLeases: List<OpenWrtStaticLease> = emptyList(),
    val openWrtDhcpPoolsError: String? = null,
    val openWrtSqm: List<OpenWrtSqmQueue> = emptyList(),
    val openWrtSqmError: String? = null,
    val openWrtFirewall: OpenWrtFirewallSnapshot? = null,
    val openWrtFirewallError: String? = null,
    val openWrtLoading: Boolean = false,
    val openWrtBusySection: String? = null,
    val rebootingArmbian: Boolean = false,
    val openWrtError: String? = null,
    val testingKey: String? = null,
    val testResults: Map<String, String> = emptyMap(),
    val backupBusy: Boolean = false,
    val scanning: Boolean = false,
    val scanStatus: String = "",
    val scanError: String? = null,
    val scanHint: NetworkHint = NetworkHint(),
    val scanCandidates: List<DiscoveryCandidate> = emptyList(),
    val pendingConfirm: PendingConfirm? = null,
    val taskProgress: TaskProgressState? = null,
    val logDialog: LogDialogState? = null,
    val sshKnownHosts: Map<String, SshKnownHost> = emptyMap(),
    val sshHistory: List<String> = emptyList(),
    val activeSshProfile: SshProfile = SshProfile.ARMBIAN,
    val sshTerminal: SshTerminalState = SshTerminalState(),
    val pendingSshTrust: PendingSshTrust? = null,
    val noticeMessage: String? = null,
)
