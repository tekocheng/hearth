package com.dev.hearth.ui

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dev.hearth.data.model.AppLockSettings
import com.dev.hearth.data.model.DeviceEndpointConfig
import com.dev.hearth.data.model.DeviceKind
import com.dev.hearth.data.model.DiscoveryCandidate
import com.dev.hearth.data.model.DiscoveryTarget
import com.dev.hearth.data.model.DockerContainerItem
import com.dev.hearth.data.model.DockerStackItem
import com.dev.hearth.data.model.HearthSecrets
import com.dev.hearth.data.model.ImageUpdateInfo
import com.dev.hearth.data.model.ImageUpdateStatus
import com.dev.hearth.data.model.NetworkHint
import com.dev.hearth.data.model.NotificationSettings
import com.dev.hearth.data.model.OpenWrtDhcpPool
import com.dev.hearth.data.model.OpenWrtSqmQueue
import com.dev.hearth.data.model.OpenWrtStaticLease
import com.dev.hearth.data.model.SshProfile
import com.dev.hearth.data.model.ThemePreference
import com.dev.hearth.data.network.AdGuardClient
import com.dev.hearth.data.network.ArmbianSshClient
import com.dev.hearth.data.network.ContainerPowerAction
import com.dev.hearth.data.network.GitHubAccessGate
import com.dev.hearth.data.network.GlancesClient
import com.dev.hearth.data.network.HearthMonitorScheduler
import com.dev.hearth.data.network.HostKeyTrustRequiredException
import com.dev.hearth.data.network.LabHttp
import com.dev.hearth.data.network.LanScanner
import com.dev.hearth.data.network.OpenWrtUbusClient
import com.dev.hearth.data.network.PiholeV6Client
import com.dev.hearth.data.network.PortainerClient
import com.dev.hearth.data.network.ReachabilityChecker
import com.dev.hearth.data.network.RegistryUpdateChecker
import com.dev.hearth.data.network.SshHostKeyCheck
import com.dev.hearth.data.network.SshSessionHub
import com.dev.hearth.data.storage.HearthBackupCodec
import com.dev.hearth.data.storage.HearthBackupData
import com.dev.hearth.data.storage.HearthStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

class HearthViewModel(app: Application) : AndroidViewModel(app) {
    private val store = HearthStore(app)
    private val portainer = PortainerClient()
    private val glancesClient = GlancesClient()
    private val pihole = PiholeV6Client()
    private val adGuard = AdGuardClient()
    private val openWrt = OpenWrtUbusClient()
    private val sshClient = ArmbianSshClient()
    private var pendingSshTestKey: String? = null
    private var pendingSshTestArgs: Pair<DeviceEndpointConfig, HearthSecrets>? = null
    private var scanJob: Job? = null
    private var dockerJob: Job? = null
    private var reachabilityJob: Job? = null
    private var logJob: Job? = null
    private val serviceRefreshJobs = mutableMapOf<String, Job>()
    private var updateCheckJob: Job? = null
    private var lastFailedUpdateCheckMs: Long = 0L
    private var deployingPollJob: Job? = null
    private var deployingPollCount: Int = 0
    private var appBackgroundedAtMs: Long = 0L

    private val initialConfig = store.getConfig()
    private val initialLockSettings = store.getAppLockSettings()
    private val initialOwnerVerified = store.isOwnerVerified()
    private val initialCachedDockerUpdates =
        store.getCachedDockerUpdates(initialConfig.portainerEndpointId)?.second.orEmpty()

    private val _uiState = MutableStateFlow(
        HearthUiState(
            config = initialConfig,
            secrets = store.getSecrets(),
            sshKnownHosts = store.getKnownHosts(),
            sshHistory = store.getSshHistory(),
            sshTerminal = SshSessionHub.state.value.copy(output = "", styledOutput = emptyList()),
            themePreference = store.getThemePreference(),
            dynamicColor = store.isDynamicColorEnabled(),
            terminalFontSizeSp = store.getTerminalFontSizeSp(),
            notificationSettings = store.getNotificationSettings(),
            ownerVerified = initialOwnerVerified,
            appLockSettings = initialLockSettings,
            isAppLocked = initialLockSettings.enabled,
            showSetupWizard = !store.hasCompletedWizard() && !initialConfig.hasAnyEndpoint(),
            imageUpdates = initialCachedDockerUpdates,
            updateCheckStatus = formatUpdateCheckSummary(initialCachedDockerUpdates, 0),
        ),
    )
    val uiState: StateFlow<HearthUiState> = _uiState.asStateFlow()

    private val openWrtActions = OpenWrtActions(
        openWrt = openWrt,
        uiState = _uiState,
        scope = viewModelScope,
        postNotice = ::postNotice,
    )

    init {
        SshSessionHub.bindContext(app)
        HearthMonitorScheduler.syncSchedule(app, _uiState.value.notificationSettings)
        viewModelScope.launch {
            // Strip high-frequency PTY output so streaming bytes only recompose TerminalTab.
            SshSessionHub.state.collect { ssh ->
                val slim = ssh.copy(output = "", styledOutput = emptyList())
                _uiState.update { cur ->
                    if (cur.sshTerminal == slim) cur else cur.copy(sshTerminal = slim)
                }
            }
        }
        if (initialOwnerVerified) refreshAll()
    }

    fun verifyOwnerToken(rawToken: String) {
        if (_uiState.value.ownerVerifyBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(ownerVerifyBusy = true, ownerVerifyError = null) }
            try {
                val login = GitHubAccessGate.verifyToken(rawToken)
                store.setOwnerVerified(true)
                _uiState.update {
                    it.copy(
                        ownerVerified = true,
                        ownerVerifyBusy = false,
                        ownerVerifyError = null,
                        noticeMessage = "Verified as @$login.",
                    )
                }
                refreshAll()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        ownerVerifyBusy = false,
                        ownerVerifyError = err.message ?: "Verification failed.",
                    )
                }
            }
        }
    }

    fun selectTab(index: Int) {
        if (index in 0..4) {
            _uiState.update { it.copy(selectedTab = index) }
        }
    }

    fun clearNotice() {
        _uiState.update { it.copy(noticeMessage = null) }
    }

    fun postNotice(message: String) {
        _uiState.update { it.copy(noticeMessage = message) }
    }

    fun setThemePreference(mode: ThemePreference) {
        store.setThemePreference(mode)
        _uiState.update { it.copy(themePreference = mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        store.setDynamicColorEnabled(enabled)
        _uiState.update { it.copy(dynamicColor = enabled) }
    }

    fun setTerminalFontSizeSp(sp: Float) {
        val clamped = sp.takeIf { it.isFinite() }
            ?.coerceIn(HearthStore.MIN_TERMINAL_FONT_SP, HearthStore.MAX_TERMINAL_FONT_SP)
            ?: HearthStore.DEFAULT_TERMINAL_FONT_SP
        val snapped = kotlin.math.round(clamped * 2f) / 2f
        store.setTerminalFontSizeSp(snapped)
        _uiState.update { it.copy(terminalFontSizeSp = snapped) }
    }

    fun exportBackup(resolver: ContentResolver, uri: Uri, passphrase: String) {
        if (_uiState.value.backupBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(backupBusy = true) }
            try {
                val byteCount = withContext(Dispatchers.IO) {
                    val data = HearthBackupData(
                        config = store.getConfig(),
                        secrets = store.getSecrets(),
                        themePreference = store.getThemePreference(),
                        dynamicColor = store.isDynamicColorEnabled(),
                        terminalFontSizeSp = store.getTerminalFontSizeSp(),
                        notificationSettings = store.getNotificationSettings(),
                        appLockSettings = store.getAppLockSettings(),
                        knownHosts = store.getKnownHosts(),
                        sshHistory = store.getSshHistory(),
                    )
                    val encrypted = HearthBackupCodec.encryptBackup(data, passphrase)
                    val out = resolver.openOutputStream(uri, "wt")
                        ?: throw java.io.IOException("Unable to open destination file for writing.")
                    out.use { it.write(encrypted) }
                    encrypted.size
                }
                val kb = ((byteCount + 1023) / 1024).coerceAtLeast(1)
                postNotice("Encrypted backup saved ($kb KB). Keep your passphrase safe.")
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: "Failed to export backup.")
            } finally {
                _uiState.update { it.copy(backupBusy = false) }
            }
        }
    }

    fun restoreBackup(resolver: ContentResolver, uri: Uri, passphrase: String) {
        if (_uiState.value.backupBusy) return
        val prevPiholeUrl = _uiState.value.config.piholeUrl
        viewModelScope.launch {
            _uiState.update { it.copy(backupBusy = true) }
            try {
                val (restored, vaultOk, lockDisabledOnDevice) = withContext(Dispatchers.IO) {
                    val raw = resolver.openInputStream(uri)?.use { stream ->
                        LabHttp.readBytesWithLimit(stream, HearthBackupCodec.MAX_BACKUP_BYTES.toLong(), "Backup file")
                    } ?: throw java.io.IOException("Unable to open selected backup file.")
                    val data = HearthBackupCodec.decryptBackup(raw, passphrase)
                    val canAuth = AppLockHelper.canAuthenticate(getApplication())
                    val clampedLock = if (data.appLockSettings.enabled && !canAuth) {
                        data.appLockSettings.copy(enabled = false)
                    } else {
                        data.appLockSettings
                    }
                    val lockClamped = data.appLockSettings.enabled && !canAuth
                    val adjusted = data.copy(appLockSettings = clampedLock)
                    store.saveConfig(adjusted.config)
                    val savedVault = store.saveSecrets(adjusted.secrets)
                    store.setThemePreference(adjusted.themePreference)
                    store.setDynamicColorEnabled(adjusted.dynamicColor)
                    store.setTerminalFontSizeSp(adjusted.terminalFontSizeSp)
                    store.saveNotificationSettings(adjusted.notificationSettings)
                    store.saveAppLockSettings(adjusted.appLockSettings)
                    store.saveKnownHosts(adjusted.knownHosts)
                    store.saveSshHistory(adjusted.sshHistory)
                    if (adjusted.config.hasAnyEndpoint()) {
                        store.setCompletedWizard(true)
                    }
                    val persistedSecrets = if (savedVault) adjusted.secrets else store.getSecrets()
                    Triple(adjusted.copy(secrets = persistedSecrets), savedVault, lockClamped)
                }
                invalidateServiceSessions(prevPiholeUrl)
                resetPortainerJobsAndCache()
                cancelNonDockerRefreshJobs()
                if (!restored.appLockSettings.enabled) appBackgroundedAtMs = 0L
                HearthMonitorScheduler.syncSchedule(getApplication(), restored.notificationSettings)
                _uiState.update {
                    it.copy(
                        config = restored.config,
                        secrets = restored.secrets,
                        themePreference = restored.themePreference,
                        dynamicColor = restored.dynamicColor,
                        terminalFontSizeSp = restored.terminalFontSizeSp,
                        notificationSettings = restored.notificationSettings,
                        appLockSettings = restored.appLockSettings,
                        isAppLocked = if (restored.appLockSettings.enabled) it.isAppLocked else false,
                        sshKnownHosts = restored.knownHosts,
                        sshHistory = restored.sshHistory,
                        activeEndpointId = restored.config.portainerEndpointId,
                        endpoints = emptyList(),
                        stacks = emptyList(),
                        containers = emptyList(),
                        diskSummary = null,
                        imageUpdates = emptyMap(),
                        stacksError = null,
                        dockerError = null,
                        updateCheckStatus = "",
                        glances = null,
                        glancesError = null,
                        pihole = null,
                        piholeError = null,
                        adGuard = null,
                        adGuardError = null,
                        dhcpLeases = emptyList(),
                        dhcpError = null,
                        openWrtBoard = null,
                        openWrtInterfaces = emptyList(),
                        openWrtDhcpPools = emptyList(),
                        openWrtStaticLeases = emptyList(),
                        openWrtDhcpPoolsError = null,
                        openWrtSqm = emptyList(),
                        openWrtSqmError = null,
                        openWrtFirewall = null,
                        openWrtFirewallError = null,
                        openWrtError = null,
                        settingsRevision = it.settingsRevision + 1,
                        testResults = emptyMap(),
                        noticeMessage = when {
                            !vaultOk -> "Settings restored, but encrypting secrets in Android Keystore failed."
                            lockDisabledOnDevice -> "Backup restored (App lock disabled because this phone has no screen lock)."
                            else -> "Backup restored. Refreshing services..."
                        },
                    )
                }
                refreshAll()
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: "Failed to restore backup.")
            } finally {
                _uiState.update { it.copy(backupBusy = false) }
            }
        }
    }

    fun updateNotificationSettings(settings: NotificationSettings) {
        store.saveNotificationSettings(settings)
        _uiState.update { it.copy(notificationSettings = settings) }
        HearthMonitorScheduler.syncSchedule(getApplication(), settings)
    }

    fun onAppBackground(nowMs: Long) {
        if (_uiState.value.appLockSettings.enabled && !_uiState.value.isAppLocked) {
            appBackgroundedAtMs = nowMs
        }
    }

    fun onAppForeground(nowMs: Long) {
        val lock = _uiState.value.appLockSettings
        val relock = AppLockHelper.shouldRelock(
            enabled = lock.enabled,
            backgroundedAtMs = appBackgroundedAtMs,
            nowMs = nowMs,
            autoLockSeconds = lock.autoLockSeconds,
        )
        appBackgroundedAtMs = 0L
        if (relock) {
            _uiState.update { it.copy(isAppLocked = true, appLockError = null) }
        } else if (_uiState.value.ownerVerified && !_uiState.value.isAppLocked) {
            syncDockerUpdatesOnResume()
        }
    }

    fun unlockApp() {
        appBackgroundedAtMs = 0L
        _uiState.update { it.copy(isAppLocked = false, appLockError = null) }
        if (_uiState.value.ownerVerified) {
            syncDockerUpdatesOnResume()
        }
    }

    private fun syncDockerUpdatesOnResume() {
        val state = _uiState.value
        if (state.config.portainerUrl.isBlank() || state.secrets.portainerApiKey.isBlank()) return
        val epId = state.activeEndpointId ?: state.config.portainerEndpointId
        val cached = store.getCachedDockerUpdates(epId)?.second.orEmpty()
        if (!state.checkingUpdates && cached.isNotEmpty()) {
            _uiState.update { cur ->
                val synced = if (cur.containers.isNotEmpty()) {
                    cached.filterKeys { id -> cur.containers.any { c -> c.id == id } }
                } else {
                    cached
                }
                if (synced == cur.imageUpdates) {
                    cur
                } else {
                    cur.copy(
                        imageUpdates = synced,
                        updateCheckStatus = formatUpdateCheckSummary(synced, cur.containers.size),
                    )
                }
            }
        }
        val lastCheck = store.getLastUiDockerCheckMs()
        if (
            shouldAutoCheckDockerUpdates(
                lastCheckMs = lastCheck,
                nowMs = System.currentTimeMillis(),
                hasCachedResults = cached.isNotEmpty(),
                lastFailedMs = lastFailedUpdateCheckMs,
            ) &&
            dockerJob?.isActive != true &&
            !_uiState.value.checkingUpdates
        ) {
            refreshDocker(autoCheckIfStale = true)
        }
    }

    fun setAppLockError(message: String?) {
        _uiState.update { it.copy(appLockError = message) }
    }

    fun updateAppLockSettings(settings: AppLockSettings) {
        store.saveAppLockSettings(settings)
        if (!settings.enabled) appBackgroundedAtMs = 0L
        _uiState.update {
            it.copy(
                appLockSettings = settings,
                isAppLocked = if (settings.enabled) it.isAppLocked else false,
                appLockError = if (settings.enabled) it.appLockError else null,
            )
        }
    }

    fun openSetupWizard() {
        _uiState.update { it.copy(showSetupWizard = true) }
    }

    fun dismissSetupWizard(markCompleted: Boolean = true) {
        cancelLanScan()
        if (markCompleted) store.setCompletedWizard(true)
        _uiState.update { it.copy(showSetupWizard = false) }
    }

    fun completeSetupWizard(
        config: DeviceEndpointConfig,
        secrets: HearthSecrets,
        notifications: NotificationSettings,
    ) {
        cancelLanScan()
        store.setCompletedWizard(true)
        _uiState.update { it.copy(showSetupWizard = false) }
        // Persist URLs and secrets before scheduling WorkManager so the first tick sees saved endpoints.
        saveSettings(config, secrets) {
            updateNotificationSettings(notifications)
        }
    }

    fun setDockerViewMode(mode: DockerViewMode) {
        _uiState.update { it.copy(dockerViewMode = mode) }
    }

    fun setDockerQuery(query: String) {
        _uiState.update { it.copy(dockerQuery = query) }
    }

    fun setDockerFilter(filter: DockerFilter) {
        _uiState.update { it.copy(dockerFilter = filter) }
    }

    fun setDhcpQuery(query: String) {
        _uiState.update { it.copy(dhcpQuery = query) }
    }

    fun setNetworkViewMode(mode: NetworkViewMode) {
        _uiState.update { it.copy(networkViewMode = mode) }
        if (mode == NetworkViewMode.OPENWRT && _uiState.value.openWrtBoard == null) {
            refreshOpenWrtOverview()
        }
    }

    fun setOpenWrtSection(section: OpenWrtSection) {
        _uiState.update { it.copy(openWrtSection = section) }
    }

    fun selectSshProfile(profile: SshProfile) {
        _uiState.update { it.copy(activeSshProfile = profile) }
    }

    private fun invalidateServiceSessions(prevPiholeUrl: String) {
        openWrt.clearSession()
        // Bump generation synchronously before launching DELETE so overlapping refreshes cannot restore a stale sid.
        val prevPiholeSession = pihole.invalidateSessionSync()
        if (prevPiholeSession != null && prevPiholeUrl.isNotBlank()) {
            viewModelScope.launch {
                runCatching { pihole.deleteRawSession(prevPiholeUrl, prevPiholeSession.first, prevPiholeSession.second) }
            }
        }
    }

    private fun resetPortainerJobsAndCache() {
        dockerJob?.cancel()
        dockerJob = null
        updateCheckJob?.cancel()
        updateCheckJob = null
        lastFailedUpdateCheckMs = 0L
        deployingPollJob?.cancel()
        deployingPollJob = null
        deployingPollCount = 0
        store.clearCachedDockerUpdates()
    }

    private fun cancelNonDockerRefreshJobs() {
        reachabilityJob?.cancel()
        reachabilityJob = null
        logJob?.cancel()
        logJob = null
        serviceRefreshJobs.values.forEach { it.cancel() }
        serviceRefreshJobs.clear()
        openWrtActions.cancelRefresh()
    }

    fun selectPortainerEndpoint(endpointId: Int) {
        resetPortainerJobsAndCache()
        val cfg = _uiState.value.config.copy(portainerEndpointId = endpointId)
        store.saveConfig(cfg)
        _uiState.update {
            it.copy(
                config = cfg,
                activeEndpointId = endpointId,
                stacks = emptyList(),
                containers = emptyList(),
                imageUpdates = emptyMap(),
                diskSummary = null,
                stacksError = null,
                dockerError = null,
                updateCheckStatus = "",
            )
        }
        refreshDocker()
    }

    fun saveSettings(
        config: DeviceEndpointConfig,
        secrets: HearthSecrets,
        onPersisted: (() -> Unit)? = null,
    ) {
        val prevConfig = _uiState.value.config
        val prevSecrets = _uiState.value.secrets
        val prevPiholeUrl = prevConfig.piholeUrl
        val portainerTargetChanged = prevConfig.portainerUrl.trim() != config.portainerUrl.trim() ||
            prevSecrets.portainerApiKey != secrets.portainerApiKey ||
            prevConfig.portainerEndpointId != config.portainerEndpointId
        val glancesChanged = prevConfig.glancesUrl.trim() != config.glancesUrl.trim()
        val piholeChanged = prevConfig.piholeUrl.trim() != config.piholeUrl.trim() ||
            prevSecrets.piholePassword != secrets.piholePassword
        val adGuardChanged = prevConfig.adGuardUrl.trim() != config.adGuardUrl.trim() ||
            prevConfig.adGuardUsername.trim() != config.adGuardUsername.trim() ||
            prevSecrets.adGuardPassword != secrets.adGuardPassword
        val openWrtChanged = prevConfig.openWrtUbusUrl.trim() != config.openWrtUbusUrl.trim() ||
            prevConfig.openWrtUsername.trim() != config.openWrtUsername.trim() ||
            prevSecrets.openWrtPassword != secrets.openWrtPassword

        invalidateServiceSessions(prevPiholeUrl)
        if (portainerTargetChanged) resetPortainerJobsAndCache()
        if (glancesChanged) serviceRefreshJobs.remove("glances")?.cancel()
        if (piholeChanged) serviceRefreshJobs.remove("pihole")?.cancel()
        if (adGuardChanged) serviceRefreshJobs.remove("adguard")?.cancel()
        if (openWrtChanged) {
            serviceRefreshJobs.remove("dhcp")?.cancel()
            openWrtActions.cancelRefresh()
        }

        viewModelScope.launch {
            val (vaultOk, persistedSecrets) = withContext(Dispatchers.IO) {
                store.saveConfig(config)
                val ok = store.saveSecrets(secrets)
                ok to if (ok) secrets else store.getSecrets()
            }
            _uiState.update {
                var next = it.copy(
                    config = config,
                    secrets = persistedSecrets,
                    activeEndpointId = config.portainerEndpointId ?: if (portainerTargetChanged) null else it.activeEndpointId,
                    settingsRevision = it.settingsRevision + 1,
                    testResults = emptyMap(),
                    noticeMessage = if (vaultOk) {
                        "Settings saved. Secrets encrypted in Android Keystore."
                    } else {
                        "URLs saved, but encrypting secrets in Android Keystore failed."
                    },
                )
                if (portainerTargetChanged) {
                    next = next.copy(
                        endpoints = emptyList(),
                        stacks = emptyList(),
                        containers = emptyList(),
                        diskSummary = null,
                        imageUpdates = emptyMap(),
                        stacksError = null,
                        dockerError = null,
                        updateCheckStatus = "",
                    )
                }
                if (glancesChanged) next = next.copy(glances = null, glancesError = null)
                if (piholeChanged) next = next.copy(pihole = null, piholeError = null)
                if (adGuardChanged) next = next.copy(adGuard = null, adGuardError = null)
                if (openWrtChanged) {
                    next = next.copy(
                        dhcpLeases = emptyList(),
                        dhcpError = null,
                        openWrtBoard = null,
                        openWrtInterfaces = emptyList(),
                        openWrtDhcpPools = emptyList(),
                        openWrtStaticLeases = emptyList(),
                        openWrtDhcpPoolsError = null,
                        openWrtSqm = emptyList(),
                        openWrtSqmError = null,
                        openWrtFirewall = null,
                        openWrtFirewallError = null,
                        openWrtError = null,
                    )
                }
                next
            }
            onPersisted?.invoke()
            refreshAll()
        }
    }

    fun refreshAll() {
        refreshReachability()
        refreshGlances()
        refreshDocker()
        refreshPihole()
        refreshAdGuard()
        refreshDhcp()
        refreshOpenWrtOverview()
    }

    private fun <T> launchRefresh(
        key: String,
        setLoading: (HearthUiState) -> HearthUiState,
        onSuccess: (HearthUiState, T) -> HearthUiState,
        onFailure: (HearthUiState, String) -> HearthUiState,
        fallbackError: String,
        block: suspend () -> T,
    ) {
        serviceRefreshJobs.remove(key)?.cancel()
        val job = viewModelScope.launch {
            val myJob = coroutineContext[Job]
            _uiState.update(setLoading)
            try {
                val result = block()
                if (serviceRefreshJobs[key] === myJob) {
                    _uiState.update { onSuccess(it, result) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (serviceRefreshJobs[key] === myJob) {
                    _uiState.update { onFailure(it, err.message ?: fallbackError) }
                }
            }
        }
        serviceRefreshJobs[key] = job
        job.invokeOnCompletion {
            if (serviceRefreshJobs[key] === job) serviceRefreshJobs.remove(key)
        }
    }

    fun refreshGlances() {
        val url = _uiState.value.config.glancesUrl
        if (url.isBlank()) {
            serviceRefreshJobs.remove("glances")?.cancel()
            _uiState.update { it.copy(glances = null, glancesLoading = false, glancesError = null) }
            return
        }
        launchRefresh(
            key = "glances",
            setLoading = { it.copy(glancesLoading = true, glancesError = null) },
            onSuccess = { cur, summary -> cur.copy(glances = summary, glancesLoading = false, glancesError = null) },
            onFailure = { cur, msg -> cur.copy(glancesLoading = false, glancesError = msg) },
            fallbackError = "Failed to reach Glances.",
        ) {
            glancesClient.fetchSummary(url)
        }
    }

    private fun matchesPortainerTarget(cur: HearthUiState, epId: Int, portainerUrl: String): Boolean =
        (cur.activeEndpointId ?: cur.endpoints.firstOrNull()?.id) == epId &&
            cur.config.portainerUrl.trim() == portainerUrl

    fun checkImageUpdates(silent: Boolean = false) {
        val state = _uiState.value
        val epId = state.activeEndpointId ?: state.endpoints.firstOrNull()?.id
        if (epId == null) {
            if (!silent) postNotice("Portainer endpoint not loaded yet. Tap refresh and try again.")
            return
        }
        if (state.checkingUpdates) return
        val targets = state.containers
        if (targets.isEmpty()) {
            if (!silent) postNotice("No containers available to check.")
            return
        }
        val requestPortainerUrl = state.config.portainerUrl.trim()
        updateCheckJob?.cancel()
        val job = viewModelScope.launch {
            val myJob = coroutineContext[Job]
            _uiState.update {
                it.copy(
                    checkingUpdates = true,
                    updateCheckStatus = "Checking 0/${targets.size} images...",
                )
            }
            val sem = Semaphore(4)
            val doneCount = AtomicInteger(0)
            try {
                val results = coroutineScope {
                    targets.map { container ->
                        async {
                            val info = sem.withPermit {
                                LabHttp.runSuspendCatching {
                                    val digests = portainer.fetchImageRepoDigests(
                                        state.config.portainerUrl,
                                        state.secrets.portainerApiKey,
                                        epId,
                                        container.id,
                                    )
                                    RegistryUpdateChecker.checkImageUpdate(container.image, digests)
                                }.getOrElse { err ->
                                    ImageUpdateInfo(
                                        status = ImageUpdateStatus.ERROR,
                                        message = err.message ?: "Update check failed",
                                    )
                                }
                            }
                            val n = doneCount.incrementAndGet()
                            _uiState.update { cur ->
                                if (!matchesPortainerTarget(cur, epId, requestPortainerUrl)) {
                                    cur
                                } else {
                                    cur.copy(
                                        imageUpdates = cur.imageUpdates + (container.id to info),
                                        updateCheckStatus = "Checking $n/${targets.size} images...",
                                    )
                                }
                            }
                            container.id to info
                        }
                    }.awaitAll().toMap()
                }
                if (!matchesPortainerTarget(_uiState.value, epId, requestPortainerUrl)) {
                    return@launch
                }
                val nowMs = System.currentTimeMillis()
                if (results.values.any { it.status != ImageUpdateStatus.ERROR }) {
                    lastFailedUpdateCheckMs = 0L
                    store.saveCachedDockerUpdates(epId, results)
                    store.saveLastUiDockerCheckMs(nowMs)
                } else {
                    lastFailedUpdateCheckMs = nowMs
                }
                val summary = formatUpdateCheckSummary(results, targets.size)
                _uiState.update { cur ->
                    if (!matchesPortainerTarget(cur, epId, requestPortainerUrl)) {
                        cur
                    } else {
                        cur.copy(
                            imageUpdates = results,
                            checkingUpdates = false,
                            updateCheckStatus = summary,
                        )
                    }
                }
            } finally {
                if (updateCheckJob == null || updateCheckJob === myJob) {
                    _uiState.update { if (it.checkingUpdates) it.copy(checkingUpdates = false) else it }
                }
            }
        }
        updateCheckJob = job
        job.invokeOnCompletion {
            if (updateCheckJob === job) updateCheckJob = null
        }
    }

    fun refreshCurrentTab() {
        when (_uiState.value.selectedTab) {
            0 -> refreshAll()
            1 -> refreshDocker()
            2 -> {
                refreshPihole()
                refreshAdGuard()
                refreshDhcp()
                refreshOpenWrtOverview()
            }
            else -> Unit
        }
    }

    fun refreshReachability() {
        reachabilityJob?.cancel()
        val cfg = _uiState.value.config
        val job = viewModelScope.launch {
            val myJob = coroutineContext[Job]
            _uiState.update { it.copy(reachabilityLoading = true) }
            val results = coroutineScope {
                listOf(
                    async { ReachabilityChecker.check(DeviceKind.ONT, cfg.ontUrl) },
                    async { ReachabilityChecker.check(DeviceKind.SWITCH, cfg.switchUrl) },
                    async { ReachabilityChecker.check(DeviceKind.OPENWRT, cfg.openWrtWebUrl.ifBlank { cfg.openWrtUbusUrl }) },
                    async { ReachabilityChecker.check(DeviceKind.ARMBIAN, cfg.armbianWebUrl.ifBlank { cfg.glancesUrl.ifBlank { cfg.portainerUrl } }) },
                ).awaitAll()
            }
            if (reachabilityJob === myJob) {
                _uiState.update { it.copy(devices = results, reachabilityLoading = false) }
            }
        }
        reachabilityJob = job
        job.invokeOnCompletion {
            if (reachabilityJob === job) reachabilityJob = null
        }
    }

    fun refreshDocker(autoCheckIfStale: Boolean = true) {
        dockerJob?.cancel()
        dockerJob = null
        val cfg = _uiState.value.config
        val sec = _uiState.value.secrets
        if (cfg.portainerUrl.isBlank() || sec.portainerApiKey.isBlank()) {
            _uiState.update {
                it.copy(
                    endpoints = emptyList(),
                    stacks = emptyList(),
                    stacksError = null,
                    containers = emptyList(),
                    dockerLoading = false,
                    dockerError = null,
                )
            }
            return
        }
        dockerJob = viewModelScope.launch {
            _uiState.update { it.copy(dockerLoading = true, dockerError = null, stacksError = null) }
            try {
                val eps = portainer.fetchEndpoints(cfg.portainerUrl, sec.portainerApiKey)
                if (eps.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            endpoints = emptyList(),
                            activeEndpointId = null,
                            stacks = emptyList(),
                            containers = emptyList(),
                            dockerLoading = false,
                            dockerError = "Portainer has no endpoints/environments.",
                        )
                    }
                    return@launch
                }
                val chosenId = cfg.portainerEndpointId?.takeIf { id -> eps.any { it.id == id } }
                    ?: _uiState.value.activeEndpointId?.takeIf { id -> eps.any { it.id == id } }
                    ?: eps.first().id
                val (list, stackRes, dfRes) = coroutineScope {
                    val cJob = async { portainer.listContainers(cfg.portainerUrl, sec.portainerApiKey, chosenId) }
                    val sJob = async { LabHttp.runSuspendCatching { portainer.listStacks(cfg.portainerUrl, sec.portainerApiKey, chosenId) } }
                    val dJob = async { LabHttp.runSuspendCatching { portainer.fetchDiskUsage(cfg.portainerUrl, sec.portainerApiKey, chosenId) } }
                    Triple(cJob.await(), sJob.await(), dJob.await())
                }
                val freshStacks = stackRes.getOrDefault(emptyList())
                val cachedFromStore = store.getCachedDockerUpdates(chosenId)?.second
                var resolvedUpdates: Map<String, ImageUpdateInfo> = emptyMap()
                _uiState.update {
                    val baseUpdates = if (it.checkingUpdates) it.imageUpdates else (cachedFromStore ?: it.imageUpdates)
                    val prunedUpdates = baseUpdates.filterKeys { id -> list.any { c -> c.id == id } }
                    resolvedUpdates = prunedUpdates
                    it.copy(
                        endpoints = eps,
                        activeEndpointId = chosenId,
                        containers = list,
                        diskSummary = dfRes.getOrNull(),
                        imageUpdates = prunedUpdates,
                        updateCheckStatus = if (it.checkingUpdates) {
                            it.updateCheckStatus
                        } else {
                            formatUpdateCheckSummary(prunedUpdates, list.size)
                        },
                        stacks = freshStacks,
                        stacksError = stackRes.exceptionOrNull()?.message,
                        dockerLoading = false,
                        dockerError = null,
                    )
                }
                if (!_uiState.value.checkingUpdates && cachedFromStore != null && resolvedUpdates.size != cachedFromStore.size) {
                    store.saveCachedDockerUpdates(chosenId, resolvedUpdates)
                }
                scheduleDeployingPollIfNeeded(freshStacks)
                if (
                    autoCheckIfStale &&
                    list.isNotEmpty() &&
                    !_uiState.value.checkingUpdates &&
                    shouldAutoCheckDockerUpdates(
                        lastCheckMs = store.getLastUiDockerCheckMs(),
                        nowMs = System.currentTimeMillis(),
                        hasCachedResults = resolvedUpdates.isNotEmpty(),
                        lastFailedMs = lastFailedUpdateCheckMs,
                    )
                ) {
                    checkImageUpdates(silent = true)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update {
                    it.copy(
                        dockerLoading = false,
                        dockerError = err.message ?: "Failed to reach Portainer.",
                    )
                }
            }
        }
    }

    fun refreshPihole() {
        val cfg = _uiState.value.config
        val sec = _uiState.value.secrets
        if (cfg.piholeUrl.isBlank()) {
            serviceRefreshJobs.remove("pihole")?.cancel()
            _uiState.update { it.copy(pihole = null, piholeLoading = false, piholeError = null) }
            return
        }
        launchRefresh(
            key = "pihole",
            setLoading = { it.copy(piholeLoading = true, piholeError = null) },
            onSuccess = { cur, summary -> cur.copy(pihole = summary, piholeLoading = false, piholeError = null) },
            onFailure = { cur, msg -> cur.copy(piholeLoading = false, piholeError = msg) },
            fallbackError = "Failed to reach Pi-hole v6.",
        ) {
            pihole.fetchSummary(cfg.piholeUrl, sec.piholePassword)
        }
    }

    fun refreshAdGuard() {
        val cfg = _uiState.value.config
        val sec = _uiState.value.secrets
        if (cfg.adGuardUrl.isBlank()) {
            serviceRefreshJobs.remove("adguard")?.cancel()
            _uiState.update { it.copy(adGuard = null, adGuardLoading = false, adGuardError = null) }
            return
        }
        launchRefresh(
            key = "adguard",
            setLoading = { it.copy(adGuardLoading = true, adGuardError = null) },
            onSuccess = { cur, summary -> cur.copy(adGuard = summary, adGuardLoading = false, adGuardError = null) },
            onFailure = { cur, msg -> cur.copy(adGuardLoading = false, adGuardError = msg) },
            fallbackError = "Failed to reach AdGuard Home.",
        ) {
            adGuard.fetchSummary(cfg.adGuardUrl, cfg.adGuardUsername, sec.adGuardPassword)
        }
    }

    fun refreshDhcp() {
        val cfg = _uiState.value.config
        val sec = _uiState.value.secrets
        if (cfg.openWrtUbusUrl.isBlank() || sec.openWrtPassword.isBlank()) {
            serviceRefreshJobs.remove("dhcp")?.cancel()
            _uiState.update { it.copy(dhcpLeases = emptyList(), dhcpLoading = false, dhcpError = null) }
            return
        }
        launchRefresh(
            key = "dhcp",
            setLoading = { it.copy(dhcpLoading = true, dhcpError = null) },
            onSuccess = { cur, leases -> cur.copy(dhcpLeases = leases, dhcpLoading = false, dhcpError = null) },
            onFailure = { cur, msg -> cur.copy(dhcpLoading = false, dhcpError = msg) },
            fallbackError = "Failed to load DHCP leases from OpenWrt.",
        ) {
            openWrt.fetchDhcpLeases(cfg.openWrtUbusUrl, cfg.openWrtUsername, sec.openWrtPassword)
        }
    }

    fun refreshOpenWrtOverview() {
        openWrtActions.refreshOverview()
    }

    fun requestSaveDhcpPool(
        pool: OpenWrtDhcpPool,
        enabled: Boolean,
        start: Int,
        limit: Int,
        leaseTime: String,
        customDnsRaw: String,
    ) {
        if (_uiState.value.openWrtBusySection != null) return
        _uiState.update {
            it.copy(
                pendingConfirm = PendingConfirm.SaveDhcpPool(
                    pool = pool,
                    enabled = enabled,
                    start = start,
                    limit = limit,
                    leaseTime = leaseTime,
                    customDnsRaw = customDnsRaw,
                ),
            )
        }
    }

    fun requestSaveStaticLease(
        sectionName: String?,
        name: String,
        mac: String,
        ip: String,
        leaseTime: String,
        extraMacs: List<String> = emptyList(),
    ) {
        if (_uiState.value.openWrtBusySection != null) return
        _uiState.update {
            it.copy(
                pendingConfirm = PendingConfirm.SaveStaticLease(
                    sectionName = sectionName,
                    name = name,
                    mac = mac,
                    ip = ip,
                    leaseTime = leaseTime,
                    extraMacs = extraMacs,
                ),
            )
        }
    }

    fun requestDeleteStaticLease(lease: OpenWrtStaticLease) {
        if (_uiState.value.openWrtBusySection != null) return
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.DeleteStaticLease(lease)) }
    }

    fun requestSaveSqmQueue(
        queue: OpenWrtSqmQueue,
        enabled: Boolean,
        downloadKbps: Int,
        uploadKbps: Int,
    ) {
        if (_uiState.value.openWrtBusySection != null) return
        _uiState.update {
            it.copy(pendingConfirm = PendingConfirm.SaveSqmQueue(queue, enabled, downloadKbps, uploadKbps))
        }
    }

    fun requestToggleFirewallEntry(
        sectionName: String,
        label: String,
        kind: String,
        enabled: Boolean,
    ) {
        if (_uiState.value.openWrtBusySection != null) return
        _uiState.update {
            it.copy(pendingConfirm = PendingConfirm.ToggleFirewallEntry(sectionName, label, kind, enabled))
        }
    }

    fun requestInterfaceAction(interfaceName: String, action: InterfacePowerAction) {
        if (_uiState.value.openWrtBusySection != null) return
        _uiState.update {
            it.copy(pendingConfirm = PendingConfirm.InterfaceAction(interfaceName, action))
        }
    }

    fun requestRebootOpenWrt() {
        if (_uiState.value.openWrtBusySection != null) return
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.RebootOpenWrt) }
    }

    fun requestRebootArmbian() {
        val state = _uiState.value
        if (state.rebootingArmbian) return
        val (_, creds) = try {
            ArmbianSshClient.resolveEndpoint(SshProfile.ARMBIAN, state.config, state.secrets)
        } catch (err: Throwable) {
            postNotice(err.message ?: "Armbian SSH target not configured.")
            return
        }
        if (!ArmbianSshClient.hasCredentials(creds.authMode, creds.password, creds.privateKey)) {
            postNotice("Set the Armbian SSH password or OpenSSH private key in Settings first.")
            return
        }
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.RebootArmbian) }
    }

    private fun executeRebootArmbian() {
        val state = _uiState.value
        viewModelScope.launch {
            _uiState.update { it.copy(rebootingArmbian = true) }
            try {
                val (target, creds) = ArmbianSshClient.resolveEndpoint(SshProfile.ARMBIAN, state.config, state.secrets)
                val known = store.getKnownHosts()[target.hostPortKey]
                postNotice(sshClient.rebootHost(target, creds, known))
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: HostKeyTrustRequiredException) {
                postNotice("SSH host key not trusted yet. Open Terminal and connect to Armbian first to verify the key.")
            } catch (err: Throwable) {
                postNotice(err.message ?: "Failed to reboot Armbian.")
            } finally {
                _uiState.update { it.copy(rebootingArmbian = false) }
            }
        }
    }

    fun requestContainerAction(container: DockerContainerItem, action: ContainerPowerAction) {
        if (container.id in _uiState.value.busyContainerIds) return
        if (action == ContainerPowerAction.STOP && container.criticality.blocksSelfUpdate) {
            postNotice("Portainer container cannot be stopped from inside this app.")
            return
        }
        if (action == ContainerPowerAction.START) {
            executeContainerAction(container, action)
        } else {
            _uiState.update { it.copy(pendingConfirm = PendingConfirm.ContainerAction(container, action)) }
        }
    }

    fun requestContainerUpdate(container: DockerContainerItem) {
        if (container.criticality.blocksSelfUpdate) {
            postNotice("Portainer container cannot recreate itself from inside this app.")
            return
        }
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.UpdateContainer(container)) }
    }

    fun requestStackAction(stack: DockerStackItem, action: ContainerPowerAction) {
        if (stack.id in _uiState.value.busyStackIds || stack.statusCode == STACK_STATUS_DEPLOYING) {
            return
        }
        if (action == ContainerPowerAction.STOP && stack.criticality.blocksSelfUpdate) {
            postNotice("Portainer stack cannot be stopped from inside this app.")
            return
        }
        if (action == ContainerPowerAction.START) {
            executeStackAction(stack, action)
        } else {
            _uiState.update { it.copy(pendingConfirm = PendingConfirm.StackAction(stack, action)) }
        }
    }

    fun requestStackUpdate(stack: DockerStackItem) {
        if (stack.criticality.blocksSelfUpdate) {
            postNotice("Portainer stack cannot update itself from inside this app.")
            return
        }
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.UpdateStack(stack)) }
    }

    fun requestPruneImages() {
        if (_uiState.value.pruningImages) return
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.PruneDanglingImages) }
    }

    fun requestPiholeEnable() {
        togglePihole(enabled = true, timerSeconds = null)
    }

    fun requestPiholeDisable(timerSeconds: Int?) {
        if (timerSeconds != null) {
            togglePihole(enabled = false, timerSeconds = timerSeconds)
        } else {
            _uiState.update { it.copy(pendingConfirm = PendingConfirm.DisablePihole(null)) }
        }
    }

    fun requestAdGuardEnable() {
        toggleAdGuard(enabled = true, durationMs = null)
    }

    fun requestAdGuardDisable(durationMs: Long?) {
        if (durationMs != null) {
            toggleAdGuard(enabled = false, durationMs = durationMs)
        } else {
            _uiState.update { it.copy(pendingConfirm = PendingConfirm.DisableAdGuard(null)) }
        }
    }

    fun requestPiholeGravityUpdate() {
        runDnsAction(
            isPihole = true,
            busyLabel = "Updating gravity...",
            startNotice = "Starting Pi-hole v6 gravity update...",
            fallbackError = "Failed to update Pi-hole v6 gravity.",
        ) { state ->
            pihole.updateGravity(state.config.piholeUrl, state.secrets.piholePassword)
            "Pi-hole v6: gravity updated."
        }
    }

    fun requestPiholeFlushLogs() {
        if (_uiState.value.piholeBusyAction != null) return
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.FlushPiholeLogs) }
    }

    fun requestPiholeClearCache() {
        if (_uiState.value.piholeBusyAction != null) return
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.RestartPiholeDns) }
    }

    fun requestAdGuardFilterUpdate() {
        runDnsAction(
            isPihole = false,
            busyLabel = "Updating filters...",
            startNotice = "Refreshing AdGuard Home filter lists...",
            fallbackError = "Failed to update AdGuard Home filters.",
        ) { state ->
            val updated = adGuard.refreshFilters(
                state.config.adGuardUrl,
                state.config.adGuardUsername,
                state.secrets.adGuardPassword,
                whitelist = false,
            )
            if (updated != null) "AdGuard Home: $updated filter rules refreshed."
            else "AdGuard Home: filter lists refreshed."
        }
    }

    fun requestAdGuardClearLogs() {
        if (_uiState.value.adGuardBusyAction != null) return
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.ClearAdGuardLogs) }
    }

    fun requestAdGuardClearCache() {
        if (_uiState.value.adGuardBusyAction != null) return
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.ClearAdGuardCache) }
    }

    fun requestAdGuardResetStats() {
        if (_uiState.value.adGuardBusyAction != null) return
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.ResetAdGuardStats) }
    }

    fun dismissConfirm() {
        _uiState.update { it.copy(pendingConfirm = null) }
    }

    fun confirmPendingAction() {
        val pending = _uiState.value.pendingConfirm ?: return
        _uiState.update { it.copy(pendingConfirm = null) }
        when (pending) {
            is PendingConfirm.ContainerAction -> executeContainerAction(pending.container, pending.action)
            is PendingConfirm.UpdateContainer -> executeContainerUpdate(pending.container)
            is PendingConfirm.StackAction -> executeStackAction(pending.stack, pending.action)
            is PendingConfirm.UpdateStack -> executeStackUpdate(pending.stack)
            PendingConfirm.PruneDanglingImages -> executePruneImages()
            is PendingConfirm.DisablePihole -> togglePihole(enabled = false, timerSeconds = pending.timerSeconds)
            PendingConfirm.FlushPiholeLogs -> runDnsAction(
                isPihole = true,
                busyLabel = "Clearing logs...",
                fallbackError = "Failed to clear Pi-hole v6 logs.",
            ) { s ->
                pihole.flushLogs(s.config.piholeUrl, s.secrets.piholePassword)
                "Pi-hole v6: query logs and 24h stats cleared."
            }
            PendingConfirm.RestartPiholeDns -> runDnsAction(
                isPihole = true,
                busyLabel = "Clearing cache...",
                fallbackError = "Failed to clear Pi-hole v6 cache.",
            ) { s ->
                pihole.restartDns(s.config.piholeUrl, s.secrets.piholePassword)
                "Pi-hole v6: resolver reloaded and DNS cache flushed."
            }
            is PendingConfirm.DisableAdGuard -> toggleAdGuard(enabled = false, durationMs = pending.durationMs)
            PendingConfirm.ClearAdGuardLogs -> runDnsAction(
                isPihole = false,
                busyLabel = "Clearing logs...",
                fallbackError = "Failed to clear AdGuard Home logs.",
            ) { s ->
                adGuard.clearQueryLog(s.config.adGuardUrl, s.config.adGuardUsername, s.secrets.adGuardPassword)
                "AdGuard Home: query log cleared."
            }
            PendingConfirm.ClearAdGuardCache -> runDnsAction(
                isPihole = false,
                busyLabel = "Clearing cache...",
                fallbackError = "Failed to clear AdGuard Home cache.",
            ) { s ->
                adGuard.clearCache(s.config.adGuardUrl, s.config.adGuardUsername, s.secrets.adGuardPassword)
                "AdGuard Home: DNS cache cleared."
            }
            PendingConfirm.ResetAdGuardStats -> runDnsAction(
                isPihole = false,
                busyLabel = "Resetting stats...",
                fallbackError = "Failed to reset AdGuard Home stats.",
            ) { s ->
                adGuard.resetStats(s.config.adGuardUrl, s.config.adGuardUsername, s.secrets.adGuardPassword)
                "AdGuard Home: stats reset."
            }
            is PendingConfirm.ResetSshHostKey -> {
                store.clearKnownHost(pending.hostPort)
                _uiState.update {
                    it.copy(
                        sshKnownHosts = store.getKnownHosts(),
                        noticeMessage = "Host key ${pending.hostPort} removed. Reconnect to verify the new key.",
                    )
                }
            }
            is PendingConfirm.SaveDhcpPool -> openWrtActions.executeSaveDhcpPool(pending)
            is PendingConfirm.SaveStaticLease -> openWrtActions.executeSaveStaticLease(pending)
            is PendingConfirm.DeleteStaticLease -> openWrtActions.executeDeleteStaticLease(pending)
            is PendingConfirm.SaveSqmQueue -> openWrtActions.executeSaveSqmQueue(pending)
            is PendingConfirm.ToggleFirewallEntry -> openWrtActions.executeToggleFirewallEntry(pending)
            is PendingConfirm.InterfaceAction -> openWrtActions.executeInterfaceAction(pending)
            PendingConfirm.RebootOpenWrt -> openWrtActions.executeRebootOpenWrt()
            PendingConfirm.RebootArmbian -> executeRebootArmbian()
        }
    }

    fun requestResetSshHostKey(hostPort: String) {
        _uiState.update { it.copy(pendingConfirm = PendingConfirm.ResetSshHostKey(hostPort)) }
    }

    fun openSshTerminal(
        initialCommand: String? = null,
        profile: SshProfile = _uiState.value.activeSshProfile,
    ) {
        val state = _uiState.value
        val (target, creds) = try {
            ArmbianSshClient.resolveEndpoint(profile, state.config, state.secrets)
        } catch (err: Throwable) {
            postNotice(err.message ?: "${profile.label} SSH target not configured.")
            return
        }
        if (!ArmbianSshClient.hasCredentials(creds.authMode, creds.password, creds.privateKey)) {
            postNotice("Set the ${profile.label} SSH password or OpenSSH private key in Settings first.")
            return
        }
        if (!initialCommand.isNullOrBlank()) {
            recordSshHistory(initialCommand)
        }
        _uiState.update { it.copy(selectedTab = 3, activeSshProfile = profile) }
        val known = store.getKnownHosts()[target.hostPortKey]
        SshSessionHub.connect(
            target = target,
            credentials = creds,
            knownHost = known,
            initialCommand = initialCommand,
            onTrustRequired = { trust ->
                _uiState.update {
                    it.copy(
                        pendingSshTrust = PendingSshTrust(
                            check = trust.check,
                            targetDisplay = target.display,
                            retryKind = "terminal",
                        ),
                    )
                }
            },
        )
    }

    fun sendSshLine(line: String, recordHistory: Boolean = false) {
        if (recordHistory) recordSshHistory(line)
        sendSshRaw((line + "\n").toByteArray(Charsets.UTF_8))
    }

    fun recordSshHistory(raw: String) {
        val next = filterAndPrependSshHistory(_uiState.value.sshHistory, raw) ?: return
        store.saveSshHistory(next)
        _uiState.update { it.copy(sshHistory = next) }
    }

    fun removeSshHistoryItem(cmd: String) {
        val next = _uiState.value.sshHistory.filterNot { it == cmd }
        store.saveSshHistory(next)
        _uiState.update { it.copy(sshHistory = next) }
    }

    fun clearSshHistory() {
        store.saveSshHistory(emptyList())
        _uiState.update { it.copy(sshHistory = emptyList()) }
    }

    fun sendSshRaw(bytes: ByteArray) {
        SshSessionHub.sendRaw(bytes)
    }

    fun clearSshOutput() {
        SshSessionHub.clearOutput()
    }

    fun disconnectSshTerminal() {
        SshSessionHub.disconnect()
    }

    fun dismissSshTrustDialog() {
        val pending = _uiState.value.pendingSshTrust
        val reason = if (pending?.check is SshHostKeyCheck.Mismatch) {
            "Connection blocked: SSH host key changed."
        } else {
            "Connection canceled: host key not trusted."
        }
        _uiState.update { it.copy(pendingSshTrust = null) }
        if (pending?.retryKind == "terminal") {
            SshSessionHub.markTrustDismissed(reason)
        }
        if (pending?.retryKind == "test") {
            val testKey = pendingSshTestKey ?: "ssh"
            _uiState.update {
                it.copy(testResults = it.testResults + (testKey to "Failed: $reason"))
            }
        }
        pendingSshTestKey = null
        pendingSshTestArgs = null
    }

    fun trustAndContinueSsh() {
        val pending = _uiState.value.pendingSshTrust ?: return
        val unknown = pending.check as? SshHostKeyCheck.Unknown ?: run {
            dismissSshTrustDialog()
            return
        }
        store.saveKnownHost(unknown.serverKey)
        SshSessionHub.clearAwaitingTrust()
        _uiState.update {
            it.copy(
                sshKnownHosts = store.getKnownHosts(),
                pendingSshTrust = null,
            )
        }
        if (pending.retryKind == "terminal") {
            openSshTerminal(SshSessionHub.pendingInitialCommand, _uiState.value.activeSshProfile)
        } else {
            val args = pendingSshTestArgs
            val testKey = pendingSshTestKey ?: "ssh"
            pendingSshTestArgs = null
            pendingSshTestKey = null
            if (args != null) testConnection(testKey, args.first, args.second)
        }
    }

    private fun runDnsAction(
        isPihole: Boolean,
        busyLabel: String,
        fallbackError: String,
        startNotice: String? = null,
        block: suspend (HearthUiState) -> String,
    ) {
        val state = _uiState.value
        val alreadyBusy = if (isPihole) state.piholeBusyAction != null else state.adGuardBusyAction != null
        if (alreadyBusy) return
        viewModelScope.launch {
            _uiState.update { cur ->
                val withBusy = if (isPihole) cur.copy(piholeBusyAction = busyLabel) else cur.copy(adGuardBusyAction = busyLabel)
                if (startNotice != null) withBusy.copy(noticeMessage = startNotice) else withBusy
            }
            try {
                postNotice(block(state))
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: fallbackError)
            } finally {
                _uiState.update { cur ->
                    if (isPihole) cur.copy(piholeBusyAction = null) else cur.copy(adGuardBusyAction = null)
                }
            }
            if (isPihole) refreshPihole() else refreshAdGuard()
        }
    }

    fun dismissTaskProgress() {
        if (_uiState.value.taskProgress?.running == true) return
        _uiState.update { it.copy(taskProgress = null) }
    }

    fun openContainerLogs(container: DockerContainerItem) {
        val state = _uiState.value
        val epId = state.activeEndpointId ?: return
        logJob?.cancel()
        _uiState.update {
            it.copy(logDialog = LogDialogState(container.name, loading = true, text = ""))
        }
        val job = viewModelScope.launch {
            val myJob = coroutineContext[Job]
            try {
                val text = portainer.fetchLogs(
                    state.config.portainerUrl,
                    state.secrets.portainerApiKey,
                    epId,
                    container.id,
                    tail = 120,
                )
                if (logJob === myJob) {
                    _uiState.update { cur ->
                        if (cur.logDialog?.containerName == container.name) {
                            cur.copy(logDialog = LogDialogState(container.name, loading = false, text = text))
                        } else {
                            cur
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (logJob === myJob) {
                    _uiState.update { cur ->
                        if (cur.logDialog?.containerName == container.name) {
                            cur.copy(
                                logDialog = LogDialogState(
                                    containerName = container.name,
                                    loading = false,
                                    text = "",
                                    error = err.message ?: "Failed to read container logs.",
                                ),
                            )
                        } else {
                            cur
                        }
                    }
                }
            }
        }
        logJob = job
        job.invokeOnCompletion {
            if (logJob === job) logJob = null
        }
    }

    fun dismissLogDialog() {
        logJob?.cancel()
        logJob = null
        _uiState.update { it.copy(logDialog = null) }
    }

    fun startLanScan(extraPrefixRaw: String) {
        scanJob?.cancel()
        scanJob = null
        val hint = runCatching { LanScanner.readActiveNetworkHint(getApplication()) }.getOrDefault(NetworkHint())
        val prefixes = buildList {
            hint.subnetPrefix?.let { add(it) }
            val extra = extraPrefixRaw.trim()
            if (extra.isNotEmpty()) {
                val parsed = LanScanner.normalizeSubnetPrefix(extra)
                if (parsed == null) {
                    _uiState.update {
                        it.copy(
                            scanHint = hint,
                            scanning = false,
                            scanError = "Invalid extra subnet format (example: 192.168.100).",
                        )
                    }
                    return
                }
                add(parsed)
            }
        }
        if (prefixes.isEmpty()) {
            _uiState.update {
                it.copy(
                    scanHint = hint,
                    scanning = false,
                    scanError = "Local Wi-Fi/LAN not detected. Connect to your home network or enter a subnet manually (example: 192.168.1).",
                )
            }
            return
        }
        val job = viewModelScope.launch {
            val myJob = coroutineContext[Job]
            _uiState.update {
                it.copy(
                    scanHint = hint,
                    scanning = true,
                    scanStatus = "Preparing scan for ${prefixes.joinToString(", ")}...",
                    scanError = null,
                    scanCandidates = emptyList(),
                )
            }
            try {
                val found = LanScanner.scanSubnets(
                    prefixes = prefixes,
                    hint = hint,
                    onProgress = { msg ->
                        if (scanJob === myJob) _uiState.update { it.copy(scanStatus = msg) }
                    },
                )
                if (scanJob === myJob) {
                    _uiState.update {
                        it.copy(
                            scanning = false,
                            scanStatus = if (found.isEmpty()) {
                                "No recognized services found on ${prefixes.joinToString(", ")}."
                            } else {
                                "Found ${found.size} service candidate(s)."
                            },
                            scanCandidates = found,
                        )
                    }
                }
            } catch (_: CancellationException) {
                if (scanJob === myJob) {
                    _uiState.update { it.copy(scanning = false, scanStatus = "Scan canceled.") }
                }
            } catch (err: Throwable) {
                if (scanJob === myJob) {
                    _uiState.update {
                        it.copy(
                            scanning = false,
                            scanError = err.message ?: "LAN scan failed.",
                        )
                    }
                }
            }
        }
        scanJob = job
        job.invokeOnCompletion {
            if (scanJob === job) scanJob = null
        }
    }

    fun cancelLanScan() {
        scanJob?.cancel()
        scanJob = null
        _uiState.update { if (it.scanning) it.copy(scanning = false, scanStatus = "Scan canceled.") else it }
    }

    fun applyCandidateToConfig(cfg: DeviceEndpointConfig, candidate: DiscoveryCandidate): DeviceEndpointConfig =
        when (candidate.target) {
            DiscoveryTarget.ONT -> cfg.copy(ontUrl = candidate.url)
            DiscoveryTarget.SWITCH -> cfg.copy(switchUrl = candidate.url)
            DiscoveryTarget.OPENWRT_WEB -> cfg.copy(openWrtWebUrl = candidate.url)
            DiscoveryTarget.OPENWRT_UBUS -> cfg.copy(openWrtUbusUrl = candidate.url)
            DiscoveryTarget.PORTAINER -> cfg.copy(portainerUrl = candidate.url)
            DiscoveryTarget.GLANCES -> cfg.copy(glancesUrl = candidate.url)
            DiscoveryTarget.PIHOLE -> cfg.copy(piholeUrl = candidate.url)
            DiscoveryTarget.ADGUARD -> cfg.copy(adGuardUrl = candidate.url)
        }

    fun testConnection(key: String, config: DeviceEndpointConfig, secrets: HearthSecrets) {
        viewModelScope.launch {
            _uiState.update { it.copy(testingKey = key) }
            val resultText = try {
                when (key) {
                    "portainer" -> {
                        val eps = portainer.fetchEndpoints(config.portainerUrl, secrets.portainerApiKey)
                        "OK: ${eps.size} endpoint(s) (${eps.joinToString { it.name }})."
                    }
                    "glances" -> {
                        val g = glancesClient.fetchSummary(config.glancesUrl)
                        val tempNote = g.tempCelsius?.let { ", temp ${HearthFormat.formatTemp(it)}" }.orEmpty()
                        "OK: Glances v${g.apiVersion} (CPU ${HearthFormat.formatPercent(g.cpuPercent)}, RAM ${HearthFormat.formatPercent(g.memPercent)}$tempNote)."
                    }
                    "pihole" -> {
                        "OK: ${pihole.testConnection(config.piholeUrl, secrets.piholePassword)}"
                    }
                    "adguard" -> {
                        val st = adGuard.fetchSummary(config.adGuardUrl, config.adGuardUsername, secrets.adGuardPassword)
                        "OK: AdGuard ${st.version.ifBlank { "connected" }} (protection ${if (st.protectionEnabled) "on" else "off"})."
                    }
                    "openwrt" -> {
                        val leases = openWrt.fetchDhcpLeases(config.openWrtUbusUrl, config.openWrtUsername, secrets.openWrtPassword)
                        "OK: ${leases.size} DHCP lease(s) loaded."
                    }
                    "ssh", "ssh_openwrt" -> {
                        val profile = if (key == "ssh_openwrt") SshProfile.OPENWRT else SshProfile.ARMBIAN
                        val (target, creds) = ArmbianSshClient.resolveEndpoint(profile, config, secrets)
                        val known = store.getKnownHosts()[target.hostPortKey]
                        "OK: ${sshClient.testConnection(target, creds, known)}"
                    }
                    else -> {
                        val targetUrl = when (key) {
                            "ont" -> config.ontUrl
                            "switch" -> config.switchUrl
                            else -> ""
                        }
                        val kind = if (key == "ont") DeviceKind.ONT else DeviceKind.SWITCH
                        val check = ReachabilityChecker.check(kind, targetUrl)
                        if (check.online) "OK: reachable (${check.latencyMs} ms)." else "Failed: ${check.detail}."
                    }
                }
            } catch (trust: HostKeyTrustRequiredException) {
                if (key == "ssh" || key == "ssh_openwrt") {
                    val profile = if (key == "ssh_openwrt") SshProfile.OPENWRT else SshProfile.ARMBIAN
                    val target = LabHttp.runSuspendCatching {
                        ArmbianSshClient.resolveEndpoint(profile, config, secrets).first
                    }.getOrNull()
                    pendingSshTestKey = key
                    pendingSshTestArgs = config to secrets
                    _uiState.update {
                        it.copy(
                            pendingSshTrust = PendingSshTrust(
                                check = trust.check,
                                targetDisplay = target?.display ?: "SSH",
                                retryKind = "test",
                            ),
                        )
                    }
                }
                "Waiting for SSH host key verification..."
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                "Failed: ${err.message ?: "Unknown error"}"
            }
            _uiState.update {
                it.copy(
                    testingKey = null,
                    testResults = it.testResults + (key to resultText),
                )
            }
        }
    }

    private fun executePruneImages() {
        val state = _uiState.value
        val epId = state.activeEndpointId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(pruningImages = true) }
            try {
                val (deleted, reclaimed) = portainer.pruneDanglingImages(
                    state.config.portainerUrl,
                    state.secrets.portainerApiKey,
                    epId,
                )
                postNotice("Prune complete: $deleted item(s) removed (${HearthFormat.formatBytesCompact(reclaimed)} freed).")
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: "Failed to prune dangling images.")
            } finally {
                _uiState.update { it.copy(pruningImages = false) }
            }
            refreshDocker()
        }
    }

    private fun actionGerund(action: ContainerPowerAction): String = when (action) {
        ContainerPowerAction.START -> "Starting"
        ContainerPowerAction.STOP -> "Stopping"
        ContainerPowerAction.RESTART -> "Restarting"
    }

    private fun actionPast(action: ContainerPowerAction): String = when (action) {
        ContainerPowerAction.START -> "started"
        ContainerPowerAction.STOP -> "stopped"
        ContainerPowerAction.RESTART -> "restarted"
    }

    private fun runPowerAction(
        setBusy: (HearthUiState, Boolean) -> HearthUiState,
        startMessage: String,
        fallbackError: String,
        successMessage: String,
        resetDeployingPoll: Boolean = false,
        block: suspend () -> Unit,
    ) {
        viewModelScope.launch {
            _uiState.update { setBusy(it, true).copy(noticeMessage = startMessage) }
            try {
                block()
                postNotice(successMessage)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: fallbackError)
            } finally {
                _uiState.update { setBusy(it, false) }
            }
            if (resetDeployingPoll) deployingPollCount = 0
            refreshDocker()
        }
    }

    private fun executeContainerAction(container: DockerContainerItem, action: ContainerPowerAction) {
        val state = _uiState.value
        val epId = state.activeEndpointId ?: return
        if (container.id in state.busyContainerIds) return
        runPowerAction(
            setBusy = { cur, busy ->
                cur.copy(busyContainerIds = if (busy) cur.busyContainerIds + container.id else cur.busyContainerIds - container.id)
            },
            startMessage = "${actionGerund(action)} ${container.name}...",
            fallbackError = "Failed to run container action.",
            successMessage = "${container.name}: ${actionPast(action)}.",
        ) {
            portainer.performAction(
                state.config.portainerUrl,
                state.secrets.portainerApiKey,
                epId,
                container.id,
                action,
            )
        }
    }

    private fun executeStackAction(stack: DockerStackItem, action: ContainerPowerAction) {
        val state = _uiState.value
        val epId = state.activeEndpointId ?: return
        if (stack.id in state.busyStackIds) return
        runPowerAction(
            setBusy = { cur, busy ->
                cur.copy(busyStackIds = if (busy) cur.busyStackIds + stack.id else cur.busyStackIds - stack.id)
            },
            startMessage = "${actionGerund(action)} stack ${stack.name}...",
            fallbackError = "Failed to run stack action.",
            successMessage = "Stack ${stack.name}: ${action.path} requested, checking status...",
            resetDeployingPoll = true,
        ) {
            portainer.performStackAction(
                state.config.portainerUrl,
                state.secrets.portainerApiKey,
                epId,
                stack.id,
                action,
            )
        }
    }

    private fun scheduleDeployingPollIfNeeded(stacks: List<DockerStackItem>) {
        val needsPoll = shouldPollDeployingStacks(stacks)
        if (!needsPoll) {
            deployingPollJob?.cancel()
            deployingPollJob = null
            deployingPollCount = 0
            return
        }
        if (deployingPollJob?.isActive == true || deployingPollCount >= MAX_DEPLOYING_POLLS) return
        deployingPollCount += 1
        deployingPollJob = viewModelScope.launch {
            delay(DEPLOYING_POLL_INTERVAL_MS)
            deployingPollJob = null
            refreshDocker(autoCheckIfStale = false)
        }
    }

    override fun onCleared() {
        scanJob?.cancel()
        dockerJob?.cancel()
        updateCheckJob?.cancel()
        deployingPollJob?.cancel()
        cancelNonDockerRefreshJobs()
        // Keep SshSessionHub alive across Activity/ViewModel recreation; user disconnects explicitly or via notification.
    }

    companion object {
        const val STACK_STATUS_DEPLOYING = 3
        const val AUTO_DOCKER_UPDATE_CHECK_INTERVAL_MS = 60L * 60L * 1000L
        const val FAILED_UPDATE_CHECK_COOLDOWN_MS = 5L * 60L * 1000L
        private const val DEPLOYING_POLL_INTERVAL_MS = 3_000L
        private const val MAX_DEPLOYING_POLLS = 20

        internal fun shouldPollDeployingStacks(stacks: List<DockerStackItem>): Boolean =
            stacks.any { it.statusCode == STACK_STATUS_DEPLOYING }

        internal fun shouldAutoCheckDockerUpdates(
            lastCheckMs: Long,
            nowMs: Long,
            hasCachedResults: Boolean,
            lastFailedMs: Long = 0L,
        ): Boolean {
            if (lastFailedMs > 0L && nowMs >= lastFailedMs && nowMs - lastFailedMs < FAILED_UPDATE_CHECK_COOLDOWN_MS) {
                return false
            }
            return !hasCachedResults ||
                lastCheckMs <= 0L ||
                nowMs < lastCheckMs ||
                nowMs - lastCheckMs >= AUTO_DOCKER_UPDATE_CHECK_INTERVAL_MS
        }

        internal fun formatUpdateCheckSummary(
            updates: Map<String, ImageUpdateInfo>,
            totalContainers: Int,
        ): String {
            if (updates.isEmpty()) return ""
            var avail = 0
            var errs = 0
            var unknown = 0
            for (info in updates.values) {
                when (info.status) {
                    ImageUpdateStatus.UPDATE_AVAILABLE -> avail++
                    ImageUpdateStatus.ERROR -> errs++
                    ImageUpdateStatus.UNKNOWN -> unknown++
                    ImageUpdateStatus.UP_TO_DATE -> Unit
                }
            }
            return when {
                avail > 0 && errs > 0 -> "$avail update(s) available, $errs check(s) failed."
                avail > 0 -> "$avail container(s) have a newer image."
                errs > 0 && unknown > 0 -> "$errs check(s) failed, $unknown skipped."
                errs > 0 -> "$errs image check(s) failed. Retry later."
                unknown == updates.size -> "Unable to check digests for these images."
                else -> "All checked images are up to date."
            }
        }

        internal fun filterAndPrependSshHistory(
            existing: List<String>,
            raw: String,
            maxItems: Int = 30,
        ): List<String>? {
            val cmd = raw.trim()
            if (cmd.length < 2 || cmd in setOf("clear", "exit")) return null
            return (listOf(cmd) + existing.filterNot { it == cmd }).take(maxItems)
        }
    }

    private fun runTaskWithProgress(
        title: String,
        initialLine: String,
        onSuccess: (HearthUiState) -> HearthUiState,
        block: suspend ((String) -> Unit) -> String,
    ) {
        _uiState.update {
            it.copy(
                taskProgress = TaskProgressState(
                    title = title,
                    running = true,
                    lines = listOf(initialLine),
                ),
            )
        }
        viewModelScope.launch {
            try {
                val summary = block { line ->
                    _uiState.update { cur ->
                        val prev = cur.taskProgress ?: return@update cur
                        cur.copy(taskProgress = prev.copy(lines = prev.lines + line))
                    }
                }
                _uiState.update { cur ->
                    val prev = cur.taskProgress ?: return@update cur
                    onSuccess(cur).copy(
                        taskProgress = prev.copy(
                            running = false,
                            succeeded = true,
                            lines = prev.lines + summary,
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                _uiState.update { cur ->
                    val prev = cur.taskProgress ?: return@update cur
                    cur.copy(
                        taskProgress = prev.copy(
                            running = false,
                            succeeded = false,
                            lines = prev.lines + (err.message ?: "Task failed."),
                        ),
                    )
                }
            }
            refreshDocker()
        }
    }

    private fun executeStackUpdate(stack: DockerStackItem) {
        val state = _uiState.value
        val epId = state.activeEndpointId ?: return
        updateCheckJob?.cancel()
        updateCheckJob = null
        runTaskWithProgress(
            title = "Update stack ${stack.name}",
            initialLine = "Preparing Compose redeploy via Portainer CE API...",
            onSuccess = { cur ->
                val stackContainerIds = cur.containers
                    .filter { it.composeProject.equals(stack.name, ignoreCase = true) }
                    .map { it.id }
                    .toSet()
                val nextUpdates = cur.imageUpdates - stackContainerIds
                cur.copy(
                    imageUpdates = nextUpdates,
                    updateCheckStatus = formatUpdateCheckSummary(nextUpdates, cur.containers.size),
                )
            },
        ) { onProgress ->
            val msg = portainer.updateStackWithPull(
                baseUrl = state.config.portainerUrl,
                apiKey = state.secrets.portainerApiKey,
                endpointId = epId,
                stack = stack,
                onProgress = onProgress,
            )
            val remaining = _uiState.value.let { cur ->
                val stackContainerIds = cur.containers
                    .filter { it.composeProject.equals(stack.name, ignoreCase = true) }
                    .map { it.id }
                    .toSet()
                cur.imageUpdates - stackContainerIds
            }
            store.saveCachedDockerUpdates(epId, remaining)
            msg
        }
    }

    private fun executeContainerUpdate(container: DockerContainerItem) {
        val state = _uiState.value
        val epId = state.activeEndpointId ?: return
        updateCheckJob?.cancel()
        updateCheckJob = null
        runTaskWithProgress(
            title = "Update ${container.name}",
            initialLine = "Preparing safe pull and recreate...",
            onSuccess = { cur ->
                val nextUpdates = cur.imageUpdates - container.id
                cur.copy(
                    imageUpdates = nextUpdates,
                    updateCheckStatus = formatUpdateCheckSummary(nextUpdates, cur.containers.size),
                )
            },
        ) { onProgress ->
            val msg = portainer.recreateWithPull(
                baseUrl = state.config.portainerUrl,
                apiKey = state.secrets.portainerApiKey,
                endpointId = epId,
                container = container,
                onProgress = onProgress,
            )
            store.saveCachedDockerUpdates(epId, _uiState.value.imageUpdates - container.id)
            msg
        }
    }

    private fun togglePihole(enabled: Boolean, timerSeconds: Int?) {
        runDnsAction(
            isPihole = true,
            busyLabel = if (enabled) "Enabling..." else if (timerSeconds != null) "Pausing..." else "Disabling...",
            fallbackError = "Failed to change Pi-hole status.",
        ) { state ->
            pihole.setBlocking(state.config.piholeUrl, state.secrets.piholePassword, enabled, timerSeconds)
            when {
                enabled -> "Pi-hole blocking enabled."
                timerSeconds != null -> "Pi-hole paused for ${timerSeconds / 60} min."
                else -> "Pi-hole blocking disabled."
            }
        }
    }

    private fun toggleAdGuard(enabled: Boolean, durationMs: Long?) {
        runDnsAction(
            isPihole = false,
            busyLabel = if (enabled) "Enabling..." else if (durationMs != null) "Pausing..." else "Disabling...",
            fallbackError = "Failed to change AdGuard Home status.",
        ) { state ->
            adGuard.setProtection(
                state.config.adGuardUrl,
                state.config.adGuardUsername,
                state.secrets.adGuardPassword,
                enabled,
                durationMs,
            )
            when {
                enabled -> "AdGuard Home protection enabled."
                durationMs != null -> "AdGuard Home paused for ${durationMs / 60_000L} min."
                else -> "AdGuard Home protection disabled."
            }
        }
    }
}
