package com.dev.kura.ui

import com.dev.kura.data.model.OpenWrtBoardInfo
import com.dev.kura.data.model.OpenWrtDhcpPool
import com.dev.kura.data.model.OpenWrtFirewallSnapshot
import com.dev.kura.data.model.OpenWrtInterfaceInfo
import com.dev.kura.data.model.OpenWrtSqmQueue
import com.dev.kura.data.network.LabHttp
import com.dev.kura.data.network.OpenWrtUbusClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

internal class OpenWrtActions(
    private val openWrt: OpenWrtUbusClient,
    private val uiState: MutableStateFlow<HomelabUiState>,
    private val scope: CoroutineScope,
    private val postNotice: (String) -> Unit,
) {
    private data class OpenWrtSnapshot(
        val board: OpenWrtBoardInfo,
        val interfaces: List<OpenWrtInterfaceInfo>,
        val dhcpPools: Result<List<OpenWrtDhcpPool>>,
        val sqm: Result<List<OpenWrtSqmQueue>>,
        val firewall: Result<OpenWrtFirewallSnapshot>,
    )

    fun refreshOverview() {
        val cfg = uiState.value.config
        val sec = uiState.value.secrets
        if (cfg.openWrtUbusUrl.isBlank() || sec.openWrtPassword.isBlank()) {
            uiState.update {
                it.copy(
                    openWrtBoard = null,
                    openWrtInterfaces = emptyList(),
                    openWrtDhcpPools = emptyList(),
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
        scope.launch {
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
                            openWrt.fetchDhcpPools(cfg.openWrtUbusUrl, cfg.openWrtUsername, sec.openWrtPassword)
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
                uiState.update {
                    it.copy(
                        openWrtBoard = snap.board,
                        openWrtInterfaces = snap.interfaces,
                        openWrtDhcpPools = snap.dhcpPools.getOrDefault(emptyList()),
                        openWrtDhcpPoolsError = snap.dhcpPools.exceptionOrNull()?.message,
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
                uiState.update {
                    it.copy(
                        openWrtLoading = false,
                        openWrtError = err.message ?: "Failed to read OpenWrt status.",
                    )
                }
            }
        }
    }

    fun executeSaveDhcpPool(pending: PendingConfirm.SaveDhcpPool) {
        val state = uiState.value
        scope.launch {
            uiState.update { it.copy(openWrtBusySection = "dhcp:${pending.pool.sectionName}") }
            try {
                val msg = openWrt.updateDhcpPool(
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
                postNotice(msg)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: "Failed to apply DHCP settings.")
            } finally {
                uiState.update { it.copy(openWrtBusySection = null) }
            }
            refreshOverview()
        }
    }

    fun executeSaveSqmQueue(pending: PendingConfirm.SaveSqmQueue) {
        val state = uiState.value
        scope.launch {
            uiState.update { it.copy(openWrtBusySection = pending.queue.sectionName) }
            try {
                val msg = openWrt.updateSqmQueue(
                    rawUrl = state.config.openWrtUbusUrl,
                    username = state.config.openWrtUsername,
                    password = state.secrets.openWrtPassword,
                    sectionName = pending.queue.sectionName,
                    enabled = pending.enabled,
                    downloadKbps = pending.downloadKbps,
                    uploadKbps = pending.uploadKbps,
                )
                postNotice(msg)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: "Failed to apply SQM settings.")
            } finally {
                uiState.update { it.copy(openWrtBusySection = null) }
            }
            refreshOverview()
        }
    }

    fun executeToggleFirewallEntry(pending: PendingConfirm.ToggleFirewallEntry) {
        val state = uiState.value
        scope.launch {
            uiState.update { it.copy(openWrtBusySection = pending.sectionName) }
            try {
                val msg = openWrt.setFirewallEnabled(
                    rawUrl = state.config.openWrtUbusUrl,
                    username = state.config.openWrtUsername,
                    password = state.secrets.openWrtPassword,
                    sectionName = pending.sectionName,
                    label = pending.label,
                    enabled = pending.enabled,
                )
                postNotice(msg)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: "Failed to update firewall rule.")
            } finally {
                uiState.update { it.copy(openWrtBusySection = null) }
            }
            refreshOverview()
        }
    }

    fun executeInterfaceAction(pending: PendingConfirm.InterfaceAction) {
        val state = uiState.value
        scope.launch {
            uiState.update { it.copy(openWrtBusySection = "iface:${pending.interfaceName}") }
            try {
                val msg = when (pending.action) {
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
                postNotice(msg)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                postNotice(err.message ?: "Failed to ${pending.action.label.lowercase()} interface ${pending.interfaceName}.")
            } finally {
                uiState.update { it.copy(openWrtBusySection = null) }
            }
            refreshOverview()
        }
    }
}
