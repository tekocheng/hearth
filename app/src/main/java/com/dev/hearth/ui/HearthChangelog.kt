package com.dev.hearth.ui

data class ChangelogRelease(
    val version: String,
    val date: String,
    val changes: List<String>,
)

object HearthChangelog {
    val releases: List<ChangelogRelease> = listOf(
        ChangelogRelease(
            version = "1.0.1",
            date = "2027-01-02",
            changes = listOf(
                "Docker update count badges on the bottom bar, Status row, and Docker summary card, with a 1-tap Updates filter chip.",
                "Cached per-endpoint Docker update checks across app restarts and WorkManager background scans.",
                "Automatic stale update re-check (1 hour) on launch and resume, with endpoint switch guards and a 5-minute error cooldown.",
                "Warm Hearth (Ember & Stone) tonal surfaces, typography scale, and WCAG AA contrast across Light, Dark, and Material You themes.",
                "Hardened OpenWrt ubus rollback/interface safety, IPv6 HTTP guard, registry redirects, Portainer log/recreate edge cases, and SSH session/password handling.",
                "Fixed Terminal pinch-to-zoom, App Lock SAF picker flow, system bar contrast on theme overrides, and added in-app changelog under Settings > About.",
            ),
        ),
        ChangelogRelease(
            version = "1.0.0",
            date = "2027-01-01",
            changes = listOf(
                "Status tab with LAN/Tailscale node reachability, Glances telemetry, OpenWrt summary, quick commands, and confirmed host reboots.",
                "Docker tab backed by Portainer CE for stacks, containers, logs, OCI/Docker Hub update checks, safe pull + recreate, and image pruning.",
                "Network tab with Pi-hole v6 and AdGuard Home controls plus OpenWrt interfaces, DHCP pool, static leases, SQM, and firewall with 30s rollback.",
                "Terminal tab with built-in SSH (password and OpenSSH key auth), TOFU host-key pinning, ANSI colors, pinch-to-zoom font sizing, and keep-alive service.",
                "Settings hub with 4-step Setup wizard, LAN discovery, Keystore AES-256-GCM vault, Biometric app lock, WorkManager alerts, and encrypted SAF backup/restore.",
                "First-run GitHub owner verification gate and package rename to com.dev.hearth.",
            ),
        ),
    )

    val latestVersion: String
        get() = releases.firstOrNull()?.version.orEmpty()

    internal fun matchesInstalledVersion(entryVersion: String, installedVersionName: String): Boolean {
        val normalizedEntry = entryVersion.trim().removePrefix("v")
        val normalizedInstalled = installedVersionName.trim().removePrefix("v").substringBefore('-')
        return normalizedEntry.isNotEmpty() && normalizedEntry == normalizedInstalled
    }
}
