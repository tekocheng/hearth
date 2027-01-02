package com.dev.hearth.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

enum class ThemePreference(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

data class NotificationSettings(
    val dockerUpdatesEnabled: Boolean = false,
    val dhcpNewDeviceEnabled: Boolean = false,
    val nodeDownEnabled: Boolean = false,
    val intervalMinutes: Int = 60,
) {
    val anyEnabled: Boolean
        get() = dockerUpdatesEnabled || dhcpNewDeviceEnabled || nodeDownEnabled
}

data class AppLockSettings(
    val enabled: Boolean = false,
    val autoLockSeconds: Int = 0,
    val blockScreenshots: Boolean = true,
)

enum class SshAuthMode(val label: String) {
    PASSWORD("Password"),
    OPENSSH_KEY("OpenSSH Key"),
}

enum class SshProfile(val label: String) {
    ARMBIAN("Armbian"),
    OPENWRT("OpenWrt"),
}

data class SshKnownHost(
    val hostPort: String,
    val keyType: String,
    val sha256: String,
)

data class TerminalStyle(
    // -1 = default, 0..255 = xterm 256-color index, or RGB_FLAG | 0xRRGGBB for 24-bit truecolor.
    val fg: Int = DEFAULT_COLOR,
    val bg: Int = DEFAULT_COLOR,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val inverse: Boolean = false,
) {
    companion object {
        const val DEFAULT_COLOR = -1
        const val RGB_FLAG = 0x01000000
        val DEFAULT = TerminalStyle()
    }
}

data class TerminalStyledRun(
    val text: String,
    val style: TerminalStyle,
)

data class SshTerminalState(
    val targetLabel: String = "",
    val initialCommand: String? = null,
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val awaitingTrust: Boolean = false,
    val output: String = "",
    val styledOutput: List<TerminalStyledRun> = emptyList(),
    val error: String? = null,
)

enum class DeviceKind(val label: String, val role: String) {
    ONT("ONT Huawei", "Internet source"),
    SWITCH("Ruijie RG-ES208GC", "VLAN switch"),
    OPENWRT("OpenWrt", "DHCP & firewall"),
    ARMBIAN("Armbian", "DNS & Docker host"),
}

enum class CriticalityKind(val label: String, val blocksSelfUpdate: Boolean) {
    NONE("", false),
    PORTAINER("Portainer", true),
    DNS("DNS", false),
    PROXY("Proxy", false),
    VPN("VPN", false),
}

data class DeviceEndpointConfig(
    val ontUrl: String = "",
    val switchUrl: String = "",
    val openWrtWebUrl: String = "",
    val armbianWebUrl: String = "",
    val armbianSshTarget: String = "",
    val armbianSshAuthMode: SshAuthMode = SshAuthMode.PASSWORD,
    val glancesUrl: String = "",
    val portainerUrl: String = "",
    val portainerEndpointId: Int? = null,
    val piholeUrl: String = "",
    val adGuardUrl: String = "",
    val openWrtUbusUrl: String = "",
    val openWrtSshTarget: String = "",
    val openWrtSshAuthMode: SshAuthMode = SshAuthMode.PASSWORD,
    val adGuardUsername: String = "",
    val openWrtUsername: String = "root",
) {
    fun hasAnyEndpoint(): Boolean = listOf(
        ontUrl,
        switchUrl,
        openWrtWebUrl,
        openWrtUbusUrl,
        armbianWebUrl,
        glancesUrl,
        portainerUrl,
        piholeUrl,
        adGuardUrl,
    ).any { it.isNotBlank() }
}

enum class ImageUpdateStatus {
    UNKNOWN,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    ERROR,
}

data class ImageUpdateInfo(
    val status: ImageUpdateStatus,
    val localDigest: String = "",
    val remoteDigest: String = "",
    val message: String = "",
)

data class GlancesSummary(
    val apiVersion: Int,
    val cpuPercent: Double,
    val cpuCores: Int? = null,
    val memPercent: Double,
    val memUsedBytes: Long,
    val memTotalBytes: Long,
    val diskPercent: Double,
    val diskUsedBytes: Long,
    val diskTotalBytes: Long,
    val diskMount: String,
    val tempCelsius: Double?,
    val tempLabel: String,
)

data class HearthSecrets(
    val portainerApiKey: String = "",
    val piholePassword: String = "",
    val adGuardPassword: String = "",
    val openWrtPassword: String = "",
    val armbianSshPassword: String = "",
    val armbianSshPrivateKey: String = "",
    val armbianSshKeyPassphrase: String = "",
    val openWrtSshPrivateKey: String = "",
    val openWrtSshKeyPassphrase: String = "",
)

data class DeviceReachability(
    val kind: DeviceKind,
    val url: String,
    val configured: Boolean,
    val online: Boolean,
    val latencyMs: Long? = null,
    val detail: String = "",
)

data class PortainerEndpointInfo(
    val id: Int,
    val name: String,
)

data class DockerContainerItem(
    val id: String,
    val name: String,
    val image: String,
    val state: String,
    val statusText: String,
    val composeProject: String,
    val criticality: CriticalityKind,
    val publicTcpPorts: List<Int> = emptyList(),
) {
    val isRunning: Boolean get() = state.equals("running", ignoreCase = true)
    val isLatestTag: Boolean get() {
        val afterSlash = image.substringAfterLast('/')
        return !afterSlash.contains('@') && (!afterSlash.contains(':') || afterSlash.endsWith(":latest"))
    }
    val preferredWebPort: Int? get() = publicTcpPorts.firstOrNull { it in WEB_CANDIDATE_PORTS }
        ?: publicTcpPorts.firstOrNull { it !in NON_WEB_PORTS }

    companion object {
        private val WEB_CANDIDATE_PORTS = setOf(80, 443, 3000, 8080, 8081, 8082, 8085, 8443, 9000, 9443, 61208)
        private val NON_WEB_PORTS = setOf(22, 53, 5353, 5355, 8000)
    }
}

data class DockerDiskSummary(
    val totalImages: Int,
    val unusedImages: Int,
    val totalBytes: Long,
    val reclaimableBytes: Long,
)

data class DockerStackItem(
    val id: Int,
    val name: String,
    val endpointId: Int,
    val statusCode: Int,
    val statusLabel: String,
    val envCount: Int,
    val criticality: CriticalityKind,
) {
    val isActive: Boolean get() = statusCode == 1
}

data class PiholeSummary(
    val blockingEnabled: Boolean,
    val timerSeconds: Long?,
    val totalQueries: Long,
    val blockedQueries: Long,
    val percentBlocked: Double,
    val activeClients: Int,
    val domainsBlocked: Long,
)

data class AdGuardSummary(
    val version: String,
    val running: Boolean,
    val protectionEnabled: Boolean,
    val disabledDurationMs: Long,
    val totalQueries: Long,
    val blockedQueries: Long,
    val percentBlocked: Double,
    val avgProcessingMs: Double,
)

data class DhcpLeaseItem(
    val hostname: String,
    val ipAddress: String,
    val macAddress: String,
    val expiresSeconds: Long?,
)

data class OpenWrtBoardInfo(
    val hostname: String,
    val model: String,
    val kernel: String,
    val release: String,
    val uptimeSeconds: Long?,
    val load1: Double?,
    val memUsedPercent: Double?,
)

data class OpenWrtInterfaceInfo(
    val name: String,
    val up: Boolean,
    val proto: String,
    val device: String,
    val ipv4Addresses: List<String>,
    val ipv6Addresses: List<String> = emptyList(),
    val uptimeSeconds: Long?,
)

data class OpenWrtSqmQueue(
    val sectionName: String,
    val enabled: Boolean,
    val interfaceName: String,
    val downloadKbps: Int,
    val uploadKbps: Int,
    val qdisc: String,
    val script: String,
)

data class OpenWrtDhcpPool(
    val sectionName: String,
    val interfaceName: String,
    val enabled: Boolean,
    val start: Int,
    val limit: Int,
    val leaseTime: String,
    val customDns: List<String> = emptyList(),
    val rawDhcpOptions: List<String> = emptyList(),
)

data class OpenWrtStaticLease(
    val sectionName: String,
    val name: String,
    val mac: String,
    val ip: String,
    val leaseTime: String = "",
    val extraMacs: List<String> = emptyList(),
)

data class OpenWrtDhcpConfig(
    val pools: List<OpenWrtDhcpPool> = emptyList(),
    val staticLeases: List<OpenWrtStaticLease> = emptyList(),
)

data class OpenWrtFirewallZone(
    val name: String,
    val input: String,
    val output: String,
    val forward: String,
    val masq: Boolean,
)

data class OpenWrtFirewallRule(
    val sectionName: String,
    val name: String,
    val enabled: Boolean,
    val src: String,
    val dest: String,
    val proto: String,
    val destPort: String,
    val target: String,
)

data class OpenWrtFirewallRedirect(
    val sectionName: String,
    val name: String,
    val enabled: Boolean,
    val src: String,
    val srcDport: String,
    val dest: String,
    val destIp: String,
    val destPort: String,
    val proto: String,
)

data class OpenWrtFirewallSnapshot(
    val zones: List<OpenWrtFirewallZone> = emptyList(),
    val rules: List<OpenWrtFirewallRule> = emptyList(),
    val redirects: List<OpenWrtFirewallRedirect> = emptyList(),
)

enum class DiscoveryTarget(val label: String) {
    ONT("ONT Huawei"),
    SWITCH("Ruijie RG-ES208GC"),
    OPENWRT_WEB("OpenWrt LuCI"),
    OPENWRT_UBUS("OpenWrt ubus"),
    PORTAINER("Portainer"),
    GLANCES("Glances"),
    PIHOLE("Pi-hole v6"),
    ADGUARD("AdGuard Home"),
}

data class DiscoveryCandidate(
    val target: DiscoveryTarget,
    val url: String,
    val detail: String,
)

data class NetworkHint(
    val localIpv4: String? = null,
    val subnetPrefix: String? = null,
    val gatewayIpv4: String? = null,
    val dnsServers: List<String> = emptyList(),
)

@Serializable
data class PortainerEndpointDto(
    @SerialName("Id") val id: Int = 0,
    @SerialName("Name") val name: String = "",
)

@Serializable
data class DockerPortDto(
    @SerialName("PublicPort") val publicPort: Int? = null,
    @SerialName("Type") val type: String = "",
)

@Serializable
data class DockerContainerDto(
    @SerialName("Id") val id: String = "",
    @SerialName("Names") val names: List<String> = emptyList(),
    @SerialName("Image") val image: String = "",
    @SerialName("State") val state: String = "",
    @SerialName("Status") val status: String = "",
    @SerialName("Labels") val labels: Map<String, String> = emptyMap(),
    @SerialName("Ports") val ports: List<DockerPortDto> = emptyList(),
)

@Serializable
data class StackEnvDto(
    val name: String = "",
    val value: String = "",
)

@Serializable
data class PortainerStackDto(
    @SerialName("Id") val id: Int = 0,
    @SerialName("Name") val name: String = "",
    @SerialName("EndpointId") val endpointId: Int = 0,
    @SerialName("Status") val status: Int = 0,
    @SerialName("Env") val env: List<StackEnvDto> = emptyList(),
)

@Serializable
data class PortainerStackFileDto(
    @SerialName("StackFileContent") val stackFileContent: String = "",
)

@Serializable
data class PiholeAuthResponse(
    val session: PiholeSessionDto = PiholeSessionDto(),
)

@Serializable
data class PiholeSessionDto(
    val valid: Boolean = false,
    val totp: Boolean = false,
    val sid: String? = null,
    val csrf: String? = null,
    val validity: Long = 0L,
    val message: String? = null,
)

@Serializable
data class PiholeStatsResponse(
    val queries: PiholeQueriesDto = PiholeQueriesDto(),
    val clients: PiholeClientsDto = PiholeClientsDto(),
    val gravity: PiholeGravityDto = PiholeGravityDto(),
)

@Serializable
data class PiholeQueriesDto(
    val total: Long = 0L,
    val blocked: Long = 0L,
    @SerialName("percent_blocked") val percentBlocked: Double = 0.0,
)

@Serializable
data class PiholeClientsDto(
    val active: Int = 0,
    val total: Int = 0,
)

@Serializable
data class PiholeGravityDto(
    @SerialName("domains_being_blocked") val domainsBeingBlocked: Long = 0L,
)

@Serializable
data class AdGuardStatusDto(
    val version: String = "",
    @SerialName("protection_enabled") val protectionEnabled: Boolean = false,
    @SerialName("protection_disabled_duration") val protectionDisabledDuration: Long = 0L,
    val running: Boolean = false,
)

@Serializable
data class AdGuardStatsDto(
    @SerialName("num_dns_queries") val numDnsQueries: Long = 0L,
    @SerialName("num_blocked_filtering") val numBlockedFiltering: Long = 0L,
    @SerialName("num_replaced_safebrowsing") val numReplacedSafebrowsing: Long = 0L,
    @SerialName("num_replaced_parental") val numReplacedParental: Long = 0L,
    @SerialName("avg_processing_time") val avgProcessingTime: Double = 0.0,
)

@Serializable
data class OpenWrtDhcpLeaseDto(
    val expires: Long? = null,
    val macaddr: String = "",
    val ipaddr: String = "",
    val hostname: String? = null,
)

@Serializable
data class HearthBackupEnvelope(
    val format: String = "",
    val version: Int = 0,
    val kdf: String = "",
    val iterations: Int = 0,
    val salt: String = "",
    val iv: String = "",
    val ciphertext: String = "",
)

@Serializable
data class BackupConfigDto(
    val ontUrl: String = "",
    val switchUrl: String = "",
    val openWrtWebUrl: String = "",
    val armbianWebUrl: String = "",
    val armbianSshTarget: String = "",
    val armbianSshAuthMode: String = SshAuthMode.PASSWORD.name,
    val glancesUrl: String = "",
    val portainerUrl: String = "",
    val portainerEndpointId: Int? = null,
    val piholeUrl: String = "",
    val adGuardUrl: String = "",
    val openWrtUbusUrl: String = "",
    val openWrtSshTarget: String = "",
    val openWrtSshAuthMode: String = SshAuthMode.PASSWORD.name,
    val adGuardUsername: String = "",
    val openWrtUsername: String = "root",
)

@Serializable
data class BackupSecretsDto(
    val portainerApiKey: String = "",
    val piholePassword: String = "",
    val adGuardPassword: String = "",
    val openWrtPassword: String = "",
    val armbianSshPassword: String = "",
    val armbianSshPrivateKey: String = "",
    val armbianSshKeyPassphrase: String = "",
    val openWrtSshPrivateKey: String = "",
    val openWrtSshKeyPassphrase: String = "",
)

@Serializable
data class BackupNotificationsDto(
    val dockerUpdatesEnabled: Boolean = false,
    val dhcpNewDeviceEnabled: Boolean = false,
    val nodeDownEnabled: Boolean = false,
    val intervalMinutes: Int = 60,
)

@Serializable
data class BackupAppLockDto(
    val enabled: Boolean = false,
    val autoLockSeconds: Int = 0,
    val blockScreenshots: Boolean = true,
)

@Serializable
data class BackupKnownHostDto(
    val hostPort: String = "",
    val keyType: String = "",
    val sha256: String = "",
)

@Serializable
data class HearthBackupPayload(
    val config: BackupConfigDto = BackupConfigDto(),
    val secrets: BackupSecretsDto = BackupSecretsDto(),
    val themePreference: String = ThemePreference.SYSTEM.name,
    val dynamicColor: Boolean = false,
    val terminalFontSizeSp: Float = 11.5f,
    val notifications: BackupNotificationsDto = BackupNotificationsDto(),
    val appLock: BackupAppLockDto = BackupAppLockDto(),
    val knownHosts: List<BackupKnownHostDto> = emptyList(),
    val sshHistory: List<String> = emptyList(),
)

@Serializable
data class CachedImageUpdateDto(
    val s: String = "",
    val l: String = "",
    val r: String = "",
    val m: String = "",
)

@Serializable
data class CachedDockerUpdatesEnvelope(
    val ep: Int = 0,
    val items: Map<String, CachedImageUpdateDto> = emptyMap(),
)
