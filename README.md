# Hearth (`com.dev.hearth`)

Personal Android app (Kotlin + Jetpack Compose Material 3, minimalist homeserver icon) for monitoring and managing a home network directly over LAN/Tailscale without an extra backend server.

## Features (5 Tabs)
- **Status:** TCP reachability and latency checks for Huawei ONT, Ruijie `RG-ES208GC` switch, OpenWrt, and Armbian; Armbian host telemetry via **Glances** (`v5`/`v4`/`v3`, CPU/RAM/disk/temp); **OpenWrt** dashboard card (RAM/load/uptime/interfaces/SQM); quick `Cmd` sheets for Armbian and OpenWrt; active service shortcuts.
- **Docker (Portainer CE REST API):** `Stacks` and `Containers` views, Start/Stop/Restart, stack updates (`pullImage=true`, `prune=false`, preserving all `env` vars), OCI/Docker Hub digest update checks, disk usage (`system/df`) and dangling image pruning, last 120 log lines (multiplexed Docker stream), and safe Pull + Recreate with automatic rollback. Self-updating `portainer` is blocked (use the Watchtower SSH command).
- **Network (`DNS & DHCP | OpenWrt`):** separate controls for **Pi-hole v6** (personal DNS: pause/disable/enable, `Update gravity`, `Clear cache` via `restartdns`, `Clear logs`), **AdGuard Home** (family DNS: pause/disable/enable, `Update filters`, `Clear cache`, `Clear logs`, `Reset stats`), **OpenWrt DHCP leases** (`ubus` `luci-rpc.getDHCPLeases`, with `Edit DHCP` shortcut and 1-tap `Save` to create/edit static reservations), and the **OpenWrt** panel (board info, VLAN/PPPoE/Tailscale interfaces with IPv4/IPv6 display and **Start/Stop/Restart** controls including safety warnings for `lan` and `wan`, **DHCP pool** editor with custom DNS option `6` preservation, **Static DHCP leases** add/edit/delete, **SQM** queue editor, and **Firewall** zones/port forwards/traffic rules using `uci.apply` 30s rollback + `uci.confirm`, reverting staged edits if apply fails).
- **Terminal:** built-in SSH client (`mwiede/jsch` + `bcprov-jdk18on`) with **`Armbian | OpenWrt`** profiles, **Password** or **OpenSSH private key** auth (Ed25519/RSA/ECDSA), **TOFU** host key pinning, cursor-aware ANSI buffer (`\r\n` and `apt` status lines), persisted command history (max 30), quick commands, soft keys, and a Foreground Service (`SshKeepAliveService`) so sessions survive app switching and rotation.
- **Settings:** 4-step **Setup wizard** (auto-opened once when unconfigured, skippable, reopenable anytime), parallel `/24` LAN service discovery (`LanScanner`), static URLs, secrets encrypted in Android Keystore AES-256-GCM (`allowBackup="false"`), live per-service connection tests, optional **App lock** (`BiometricPrompt` biometrics/device screen lock, `Now | 1m | 5m` auto-lock, `FLAG_SECURE` screenshot/recents blocking), opt-in background **WorkManager notifications** (3 separate channels: Docker image updates throttled to 6h, new OpenWrt DHCP MACs with silent baseline, and node-offline transitions that ignore full off-LAN disconnects), System/Light/Dark themes, and Material You toggle.

## Security & Limits
- Plaintext `http://` is restricted in `LabHttp` to private/local hosts (RFC1918, loopback, link-local, Tailscale `100.64.0.0/10`, IPv6 ULA, or `.lan`/`.home.arpa`/`.local`/`.ts.net`). Public hosts require `https://`.
- First-run **GitHub owner gate** (`GitHubAccessGate`) checks a user-supplied fine-grained PAT against `https://api.github.com/user` (`id == 48650357`, `followRedirects = false`) before opening Setup Wizard or the main UI; the token is discarded immediately and never written to disk. (Client-side gates cannot stop someone from decompiling and patching a public APK, and no server secrets are bundled in the APK.)
- Sensitive headers (`Authorization`, `X-API-Key`, `X-FTL-SID`, `X-FTL-CSRF`, `Cookie`) are stripped automatically on cross-origin redirects.
- `RG-ES208GC` exposes no official SNMP or local API, so it supports TCP reachability and Custom Tabs only.
- The built-in terminal is designed for line-oriented and interactive prompts (`armbian-upgrade`, `apt`, `docker`); full-screen ncurses apps (`htop`, `vim`, `armbian-config`) are better run in an external SSH client.

## Build & Test
Builds run on GitHub Actions (`.github/workflows/build-android.yml`) using `HEARTH_KEYSTORE_BASE64`, `HEARTH_KEYSTORE_PASSWORD`, `HEARTH_KEY_ALIAS`, and `HEARTH_KEY_PASSWORD` secrets.

Local builds require Android SDK (`compileSdk = 37`), JDK 21+, and Gradle 9.7+:
```bash
gradle testDebugUnitTest lintDebug assembleRelease
```
Release builds require either the `HEARTH_*` signing env vars or `signing/signing.properties` (git-ignored) and fail fast if neither is present.
