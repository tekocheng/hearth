# Hearth

[![Latest Release](https://img.shields.io/github/v/release/tekocheng/hearth?style=flat-square&label=release&color=A63D16)](https://github.com/tekocheng/hearth/releases/latest)
![Android API 26+](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-57524C?style=flat-square)
![Kotlin + Compose M3](https://img.shields.io/badge/Kotlin-Compose%20M3-16653E?style=flat-square)
![Package](https://img.shields.io/badge/package-com.dev.hearth-57524C?style=flat-square)

Personal Android app for monitoring and managing a home network over LAN or Tailscale, talking directly to each device without a middleman server.

Built with Kotlin and Jetpack Compose Material 3 using the Warm Hearth (Ember & Stone) tonal design system, with optional Material You dynamic color and System, Light, or Dark themes.

## Supported stack

| Target | Protocol / API | Capabilities |
| :--- | :--- | :--- |
| **OpenWrt router** | JSON-RPC `ubus` + SSH | System metrics, interface start/stop/restart, active & static DHCP leases, DHCP pool, SQM, firewall rules with 30s rollback guard, confirmed reboot |
| **Armbian host** | Glances (`v5`/`v4`/`v3`) + SSH | CPU, RAM, disk, and temperature telemetry, interactive SSH terminal, quick commands, confirmed reboot |
| **Docker / Portainer CE** | Portainer REST + OCI/Docker Hub | Stack and container lifecycle, digest update checks, stack redeploys preserving env vars, safe pull + recreate with rollback, log streaming, dangling image prune |
| **Pi-hole v6** | Pi-hole v6 REST API | Personal DNS pause/disable/enable, gravity update, cache flush (`restartdns`), log clearing |
| **AdGuard Home** | AdGuard Home REST API | Family DNS pause/disable/enable, filter update, cache flush, log clearing, stats reset |
| **ONT & Ruijie `RG-ES208GC`** | TCP probe + Custom Tabs | Reachability and latency checks, quick launch to local web UI |

## Features

Hearth is organized into five swipeable tabs synchronized with a floating tonal bottom bar.

### Status
- TCP reachability and latency probes for the Huawei ONT, Ruijie `RG-ES208GC` switch, OpenWrt router, and Armbian host.
- Live Armbian host metrics from Glances (`v5`, `v4`, or `v3`): CPU load, memory usage, disk usage, and temperature.
- OpenWrt summary card showing RAM, load average, uptime, active interfaces, and SQM state.
- Quick command sheets for Armbian and OpenWrt, active service shortcuts, and confirmed reboot actions (`ubus system.reboot` for OpenWrt and `systemctl reboot` over SSH for Armbian).

### Docker
- Switch between `Stacks` and `Containers` views backed by the Portainer CE API.
- Start, stop, and restart containers, or view the last 120 lines of multiplexed Docker logs.
- Check OCI and Docker Hub image digests for updates, showing update actions only when an update is actually available.
- Update stacks (`pullImage=true`, `prune=false`) while preserving all environment variables, or pull and recreate single containers with automatic rollback (protected under `NonCancellable`).
- Inspect Docker disk usage (`system/df`) and prune dangling images. Self-updating `portainer` is blocked in-app; use the Watchtower SSH command instead.

### Network
Split into `DNS & DHCP` and `OpenWrt` views:
- **Pi-hole v6 (personal DNS):** pause, disable, or enable blocking, trigger gravity updates, clear DNS cache via `restartdns`, and clear query logs. Concurrent logins are serialized to avoid duplicate sessions.
- **AdGuard Home (family DNS):** pause, disable, or enable protection, update filters, clear cache and query logs, and reset statistics.
- **DHCP leases:** read active leases from `luci-rpc.getDHCPLeases`, jump to the DHCP editor, or tap `Save` to pin an active client as a static reservation.
- **OpenWrt panel (`System`, `DHCP`, `SQM & FW`):**
  - Board details, VLAN/PPPoE/Tailscale interface states (IPv4 and IPv6), and start/stop/restart controls with safety confirmations for `lan` and `wan`.
  - DHCP pool editor that preserves custom DNS option `6`, plus static lease add, edit (preserving multi-MAC lists), and delete.
  - SQM queue editor and firewall zones, port forwards, and traffic rules backed by `uci.apply` (30s rollback) and `uci.confirm`, reverting staged edits if apply fails.
  - Automatic `ubus` relogin on JSON-RPC `-32002` session expiration.

### Terminal
- Built-in SSH client (`mwiede/jsch` + `bcprov-jdk18on`) with separate `Armbian` and `OpenWrt` profiles.
- Password or OpenSSH private key authentication (Ed25519, RSA, ECDSA) with TOFU host-key pinning and strict keyboard-interactive prompt checks.
- Cursor-aware ANSI buffer supporting 16-color, 256-color, truecolor, bold, dim, italic, underline, and inverse SGR styles, plus `\r\n` carriage updates (`apt`, `docker`).
- Two-finger pinch-to-zoom font sizing (`8` to `18 sp`, persisted), command history (up to 30 entries), quick command chips, and soft keys.
- Persistent foreground service (`SshKeepAliveService`) that keeps active SSH sessions alive across app switching and rotation.

### Settings
- **Setup wizard:** four-step onboarding (LAN scan, endpoints, credentials, alerts) that opens once on first run and can be reopened anytime.
- **LAN discovery:** parallel `/24` subnet scanner (`LanScanner`) with live per-service connection tests.
- **Notifications:** opt-in WorkManager monitoring with three separate channels (Docker image updates throttled to 6h, new OpenWrt DHCP MACs with a silent first-run baseline, and node-offline transitions that ignore full off-LAN drops) and tap-to-tab deep links.
- **App lock:** optional `BiometricPrompt` lock (biometrics or device screen lock), configurable `Now` / `1m` / `5m` auto-lock delay, and `FLAG_SECURE` to block screenshots and recents previews.
- **Encrypted backup & restore:** export and import configuration, Keystore secrets, preferences, terminal font size, SSH known hosts, and SSH history through Android SAF.

## Security & backup

- **Local-only plaintext HTTP:** `LabHttp` allows `http://` only for RFC1918 addresses, loopback, link-local, Tailscale (`100.64.0.0/10`), IPv6 ULA, and `.lan`, `.home.arpa`, `.local`, or `.ts.net` hostnames. Public hosts require `https://`.
- **Redirect isolation:** sensitive headers (`Authorization`, `X-API-Key`, `X-FTL-SID`, `X-FTL-CSRF`, `Cookie`) are stripped automatically on cross-origin redirects.
- **On-device secret vault:** credentials are encrypted with Android Keystore AES-256-GCM, and `android:allowBackup="false"` keeps app data out of Android cloud backups.
- **Encrypted backup format (`hearth-backup` v1):** uses `PBKDF2WithHmacSHA256` (120,000 iterations, minimum 8-character passphrase) and `AES-256-GCM` with AAD bound to version and iteration count. Restores enforce a 2 MB limit, validate every field before persisting, clear stale sessions, and exclude owner verification state.
- **First-run GitHub owner gate:** verifies a user-supplied fine-grained PAT against `https://api.github.com/user` (`id == 48650357`, `followRedirects = false`) before opening the Setup wizard or main UI. The token is discarded immediately after the check and never written to disk. Because this is a client-side gate in an open APK, it does not replace server-side access control, and no secrets are bundled in the APK.

## Known limits

- The Ruijie `RG-ES208GC` switch has no local API or SNMP interface, so Hearth handles it with TCP reachability probes and Custom Tabs only.
- The built-in SSH terminal targets line-oriented workflows and interactive prompts (`apt`, `armbian-upgrade`, `docker`). Full-screen ncurses tools (`htop`, `vim`, `armbian-config`) work better in a dedicated SSH client.
- Self-updating the `portainer` container through its own API is blocked to prevent breaking the active control plane.

## Build & CI

### Requirements
- Android SDK (`compileSdk = 37`, `minSdk = 26`, `targetSdk = 35`)
- JDK 21+ (compiled to Java 17 bytecode)
- Gradle 9.7.1

### Local build and tests
```bash
gradle testDebugUnitTest lintDebug assembleRelease
```

Release signing fails fast unless one of the following is present:
- Environment variables: `HEARTH_KEYSTORE_FILE`, `HEARTH_KEYSTORE_PASSWORD`, `HEARTH_KEY_ALIAS`, `HEARTH_KEY_PASSWORD`
- Local git-ignored file: `signing/signing.properties`

### GitHub Actions
[.github/workflows/build-android.yml](.github/workflows/build-android.yml) delegates verification, release signing, APK packaging (`hearth-v{version}-release.apk`), per-APK checksums, and older CI prerelease pruning to `tekocheng/android-ci@v1`.

Builds run on `v*` version tags or manual `workflow_dispatch` (regular pushes to `main` do not trigger APK builds), using repository secrets `HEARTH_KEYSTORE_BASE64`, `HEARTH_KEYSTORE_PASSWORD`, `HEARTH_KEY_ALIAS`, and `HEARTH_KEY_PASSWORD`.
