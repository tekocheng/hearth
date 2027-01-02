package com.dev.hearth.ui

import com.dev.hearth.data.model.OpenWrtBoardInfo
import com.dev.hearth.data.model.OpenWrtDhcpConfig
import com.dev.hearth.data.model.OpenWrtFirewallSnapshot
import com.dev.hearth.data.model.OpenWrtInterfaceInfo
import com.dev.hearth.data.model.OpenWrtSqmQueue
import com.dev.hearth.data.network.LabHttp
import com.dev.hearth.data.network.OpenWrtUbusClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

internal class OpenWrtActions(
    private val openWrt: OpenWrtUbusClient,
    private val uiState: MutableStateFlow<HearthUiState>,
    private val scope: CoroutineScope,
    private val postNotice: (String) -> Unit,
) {
    private data class OpenWrtSnapshot(
        val board: OpenWrtBoardInfo,
        val interfaces: List<OpenWrtInterfaceInfo>,
        val dhcpConfig: Result<OpenWrtDhcpConfig>,
        val sqm: Result<List<OpenWrtSqmQueue>>,
        val firewall: Result<OpenWrtFirewallSnapshot>,
    )

    private var refreshJob: Job? = null

    fun cancelRefresh() {
        refreshJob?.cancel()
        refreshJob = null
    }

    fun refreshOverview() {
        refreshJob?.cancel()
        refreshJob = null
        val cfg = uiState.value.config
        val sec = uiState.value.secrets
        if (cfg.openWrtUbusUrl.isBlank() || sec.openWrtPassword.isBlank()) {
            uiState.update {
                it.copy(
                    openWrtBoard = null,
                    openWrtInterfaces = emptyList(),
                    openWrtDhcpPools = emptyList(),
                    openWrtStaticLeases = emptyList(),
                    openWrtDhcpPoolsError = null,
                    openWrtSqm = emptyList(),
                    openWrtSqmError = null,
                    openWrtFirewall = null,
                    openWrtFirewallError = null,
                    openWrtLoading = false,
                    openWrtError = null,
                )
            }
            return
        }
        val job = scope.launch {
            val myJob = coroutineContext[Job]
            uiState.update {
                it.copy(
                    openWrtLoading = true,
                    openWrtError = null,
                    openWrtDhcpPoolsError = null,
                    openWrtSqmError = null,
                    openWrtFirewallError = null,
                )
            }
            try {
                val snap = coroutineScope {
                    val bJob = async { openWrt.fetchBoardAndInfo(cfg.openWrtUbusUrl, cfg.openWrtUsername, sec.openWrtPassword) }
                    val iJob = async { openWrt.fetchInterfaces(cfg.openWrtUbusUrl, cfg.openWrtUsername, sec.openWrtPassword) }
                    val dJob = async {
                        LabHttp.runSuspendCatching {
                            openWrt.fetchDhcpConfig(cfg.openWrtUbusUrl, cfg.openWrtUsername, sec.openWrtPassword)
                        }
                    }
                    val sJob = async {
                        LabHttp.runSuspendCatching {
                            openWrt.fetchSqmQueues(cfg.openWrtUbusUrl, cfg.openWrtUsername, sec.openWrtPassword)
                        }
                    }
                    val fJob = async {
                        LabHttp.runSuspendCatching {
                            openWrt.fetchFirewall(cfg.openWrtUbusUrl, cfg.openWrtUsername, sec.openWrtPassword)
                        }
                    }
                    OpenWrtSnapshot(bJob.await(), iJob.await(), dJob.await(), sJob.await(), fJob.await())
                }
                if (refreshJob !== myJob) return@launch
                uiState.update {
                    it.copy(
                        openWrtBoard = snap.board,
                        openWrtInterfaces = snap.interfaces,
                        openWrtDhcpPools = snap.dhcpConfig.getOrNull()?.pools.orEmpty(),
                        openWrtStaticLeases = snap.dhcpConfig.getOrNull()?.staticLeases.orEmpty(),
                        openWrtDhcpPoolsError = snap.dhcpConfig.exceptionOrNull()?.message,
                        openWrtSqm = snap.sqm.getOrDefault(emptyList()),
                        openWrtSqmError = snap.sqm.exceptionOrNull()?.message,
                        openWrtFirewall = snap.firewall.getOrNull(),
                        openWrtFirewallError = snap.firewall.exceptionOrNull()?.message,
                        openWrtLoading = false,
                        openWrtError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (refreshJob !== myJob) return@launch
                uiState.update {
                    it.copy(
                        openWrtLoading = false,
                        openWrtError = err.message ?: "Failed to read OpenWrt status.",
                    )
                }
            }
        }
        refreshJob = job
        job.invokeOnCompletion {
            if (refreshJob === job) refreshJob = null
        }
    }

    private fun runAction(
        busyKey: String,
        fallbackError: String,
        block: suspend (HearthUiState) -> String,
    ) {
        val state = uiState.value
        scope.launch {
            uiState.update { it.copy(openWrtBusySection = busyKey) }
            try {
                postNotice(block(state))
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: fallbackError)
            } finally {
                uiState.update { it.copy(openWrtBusySection = null) }
            }
            refreshOverview()
        }
    }

    fun executeSaveDhcpPool(pending: PendingConfirm.SaveDhcpPool) = runAction(
        busyKey = "dhcp:${pending.pool.sectionName}",
        fallbackError = "Failed to apply DHCP settings.",
    ) { state ->
        openWrt.updateDhcpPool(
            rawUrl = state.config.openWrtUbusUrl,
            username = state.config.openWrtUsername,
            password = state.secrets.openWrtPassword,
            pool = pending.pool,
            enabled = pending.enabled,
            start = pending.start,
            limit = pending.limit,
            leaseTime = pending.leaseTime,
            customDnsRaw = pending.customDnsRaw,
        )
    }

    fun executeSaveStaticLease(pending: PendingConfirm.SaveStaticLease) = runAction(
        busyKey = "host:${pending.sectionName ?: "new"}",
        fallbackError = "Failed to save static DHCP lease.",
    ) { state ->
        openWrt.saveStaticLease(
            rawUrl = state.config.openWrtUbusUrl,
            username = state.config.openWrtUsername,
            password = state.secrets.openWrtPassword,
            sectionName = pending.sectionName,
            name = pending.name,
            mac = pending.mac,
            ip = pending.ip,
            leaseTime = pending.leaseTime,
            extraMacs = pending.extraMacs,
        )
    }

    fun executeDeleteStaticLease(pending: PendingConfirm.DeleteStaticLease) = runAction(
        busyKey = "host:${pending.lease.sectionName}",
        fallbackError = "Failed to delete static DHCP lease.",
    ) { state ->
        openWrt.deleteStaticLease(
            rawUrl = state.config.openWrtUbusUrl,
            username = state.config.openWrtUsername,
            password = state.secrets.openWrtPassword,
            lease = pending.lease,
        )
    }

    fun executeSaveSqmQueue(pending: PendingConfirm.SaveSqmQueue) = runAction(
        busyKey = pending.queue.sectionName,
        fallbackError = "Failed to apply SQM settings.",
    ) { state ->
        openWrt.updateSqmQueue(
            rawUrl = state.config.openWrtUbusUrl,
            username = state.config.openWrtUsername,
            password = state.secrets.openWrtPassword,
            sectionName = pending.queue.sectionName,
            enabled = pending.enabled,
            downloadKbps = pending.downloadKbps,
            uploadKbps = pending.uploadKbps,
        )
    }

    fun executeToggleFirewallEntry(pending: PendingConfirm.ToggleFirewallEntry) = runAction(
        busyKey = pending.sectionName,
        fallbackError = "Failed to update firewall rule.",
    ) { state ->
        openWrt.setFirewallEnabled(
            rawUrl = state.config.openWrtUbusUrl,
            username = state.config.openWrtUsername,
            password = state.secrets.openWrtPassword,
            sectionName = pending.sectionName,
            label = pending.label,
            enabled = pending.enabled,
        )
    }

    fun executeInterfaceAction(pending: PendingConfirm.InterfaceAction) = runAction(
        busyKey = "iface:${pending.interfaceName}",
        fallbackError = "Failed to ${pending.action.label.lowercase()} interface ${pending.interfaceName}.",
    ) { state ->
        when (pending.action) {
            InterfacePowerAction.START -> openWrt.setInterfaceUp(
                state.config.openWrtUbusUrl,
                state.config.openWrtUsername,
                state.secrets.openWrtPassword,
                pending.interfaceName,
                up = true,
            )
            InterfacePowerAction.STOP -> openWrt.setInterfaceUp(
                state.config.openWrtUbusUrl,
                state.config.openWrtUsername,
                state.secrets.openWrtPassword,
                pending.interfaceName,
                up = false,
            )
            InterfacePowerAction.RESTART -> openWrt.restartInterface(
                state.config.openWrtUbusUrl,
                state.config.openWrtUsername,
                state.secrets.openWrtPassword,
                pending.interfaceName,
            )
        }
    }

    fun executeRebootOpenWrt() {
        val state = uiState.value
        scope.launch {
            uiState.update { it.copy(openWrtBusySection = "system:reboot") }
            try {
                // Skip refreshOverview() here because the router is shutting down immediately.
                postNotice(
                    openWrt.rebootSystem(
                        rawUrl = state.config.openWrtUbusUrl,
                        username = state.config.openWrtUsername,
                        password = state.secrets.openWrtPassword,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: "Failed to reboot OpenWrt.")
            } finally {
                uiState.update { it.copy(openWrtBusySection = null) }
            }
        }
    }
}
