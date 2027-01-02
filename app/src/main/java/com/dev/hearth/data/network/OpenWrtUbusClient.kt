package com.dev.hearth.data.network

import com.dev.hearth.data.model.DhcpLeaseItem
import com.dev.hearth.data.model.OpenWrtBoardInfo
import com.dev.hearth.data.model.OpenWrtDhcpConfig
import com.dev.hearth.data.model.OpenWrtDhcpLeaseDto
import com.dev.hearth.data.model.OpenWrtDhcpPool
import com.dev.hearth.data.model.OpenWrtFirewallRedirect
import com.dev.hearth.data.model.OpenWrtFirewallRule
import com.dev.hearth.data.model.OpenWrtFirewallSnapshot
import com.dev.hearth.data.model.OpenWrtFirewallZone
import com.dev.hearth.data.model.OpenWrtInterfaceInfo
import com.dev.hearth.data.model.OpenWrtSqmQueue
import com.dev.hearth.data.model.OpenWrtStaticLease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

class OpenWrtUbusClient(
    private val uciSettleDelayMs: Long = UCI_SETTLE_DELAY_MS,
    private val connectionFactory: (URI) -> HttpURLConnection = LabHttp.defaultConnectionFactory,
) {
    private data class CachedSession(
        val url: String,
        val username: String,
        val password: String,
        val token: String,
    )

    private val sessionLock = Any()
    private val loginLock = Any()
    @Volatile
    private var cachedSession: CachedSession? = null
    @Volatile
    private var sessionGeneration: Long = 0L

    suspend fun fetchDhcpLeases(
        rawUrl: String,
        username: String,
        password: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
    ): List<DhcpLeaseItem> = withContext(Dispatchers.IO) {
        val result = authedCall(rawUrl, username, password, "luci-rpc", "getDHCPLeases", buildJsonObject {})
        if (result.statusCode != 0) {
            throw IOException("OpenWrt ubus getDHCPLeases rejected (code ${result.statusCode}). Ensure uhttpd-mod-ubus and luci-rpc ACL are active.")
        }
        parseDhcpLeases(result.payload, nowEpochSec)
    }

    suspend fun fetchBoardAndInfo(
        rawUrl: String,
        username: String,
        password: String,
    ): OpenWrtBoardInfo = withContext(Dispatchers.IO) {
        val boardRes = authedCall(rawUrl, username, password, "system", "board", buildJsonObject {})
        if (boardRes.statusCode != 0) {
            throw IOException("OpenWrt ubus system.board failed (code ${boardRes.statusCode}).")
        }
        val infoRes = LabHttp.runSuspendCatching {
            authedCall(rawUrl, username, password, "system", "info", buildJsonObject {})
        }.getOrNull()?.takeIf { it.statusCode == 0 }?.payload
        parseBoardInfo(boardRes.payload, infoRes)
    }

    suspend fun fetchInterfaces(
        rawUrl: String,
        username: String,
        password: String,
    ): List<OpenWrtInterfaceInfo> = withContext(Dispatchers.IO) {
        val res = authedCall(rawUrl, username, password, "network.interface", "dump", buildJsonObject {})
        if (res.statusCode != 0) {
            throw IOException("OpenWrt ubus network.interface.dump failed (code ${res.statusCode}).")
        }
        parseInterfaces(res.payload)
    }

    suspend fun setInterfaceUp(
        rawUrl: String,
        username: String,
        password: String,
        interfaceName: String,
        up: Boolean,
    ): String = withContext(Dispatchers.IO) {
        val clean = interfaceName.trim()
        if (!IFACE_NAME_REGEX.matches(clean)) {
            throw IOException("Invalid interface name: $clean")
        }
        val method = if (up) "up" else "down"
        val res = authedCall(rawUrl, username, password, "network.interface.$clean", method, buildJsonObject {})
        if (res.statusCode != 0) {
            throw IOException("Failed to $method interface $clean (code ${res.statusCode}).")
        }
        "Interface $clean ${if (up) "started" else "stopped"}."
    }

    suspend fun restartInterface(
        rawUrl: String,
        username: String,
        password: String,
        interfaceName: String,
    ): String = withContext(Dispatchers.IO) {
        val clean = interfaceName.trim()
        if (!IFACE_NAME_REGEX.matches(clean)) {
            throw IOException("Invalid interface name: $clean")
        }
        val obj = "network.interface.$clean"
        // Prefer OpenWrt's atomic restart so WAN/LAN links are less likely to drop mid-restart.
        val restartAttempt = try {
            authedCall(rawUrl, username, password, obj, "restart", buildJsonObject {})
        } catch (_: UbusMethodNotFoundException) {
            null
        }
        if (restartAttempt != null) {
            if (restartAttempt.statusCode == 0) return@withContext "Interface $clean restarted."
            if (restartAttempt.statusCode != UBUS_METHOD_NOT_FOUND && restartAttempt.statusCode != UBUS_NOT_FOUND) {
                throw IOException("Failed to restart interface $clean (code ${restartAttempt.statusCode}).")
            }
        }
        // Refuse client-orchestrated down/up on lan or the active ubus host interface so router access is never dropped permanently.
        val ubusHost = runCatching { URI(LabHttp.normalizeUbusUrl(rawUrl)).host?.removeSurrounding("[", "]") }.getOrNull()
        val ownsManagementHost = clean.equals("lan", ignoreCase = true) ||
            (!ubusHost.isNullOrBlank() && interfaceOwnsAddress(rawUrl, username, password, clean, ubusHost))
        if (ownsManagementHost) {
            throw IOException(
                "Router does not support atomic restart on $clean; refusing down/up fallback to avoid losing access. Reboot or run 'ifup $clean' via SSH.",
            )
        }
        val downRes = authedCall(rawUrl, username, password, obj, "down", buildJsonObject {})
        if (downRes.statusCode != 0) {
            throw IOException("Failed to stop interface $clean before restart (code ${downRes.statusCode}).")
        }
        delay(400L)
        val upRes = authedCall(rawUrl, username, password, obj, "up", buildJsonObject {})
        if (upRes.statusCode != 0) {
            throw IOException("Stopped $clean, but failed to start it again (code ${upRes.statusCode}).")
        }
        "Interface $clean restarted."
    }

    private fun interfaceOwnsAddress(
        rawUrl: String,
        username: String,
        password: String,
        interfaceName: String,
        targetHost: String,
    ): Boolean {
        val statusRes = runCatching {
            authedCall(rawUrl, username, password, "network.interface.$interfaceName", "status", buildJsonObject {})
        }.getOrNull()?.takeIf { it.statusCode == 0 }?.payload ?: return false
        val addrs = (parseAddrArray(statusRes["ipv4-address"]) + parseAddrArray(statusRes["ipv6-address"]))
            .map { it.substringBefore('/').lowercase(Locale.ROOT) }
        return targetHost.lowercase(Locale.ROOT) in addrs
    }

    suspend fun rebootSystem(
        rawUrl: String,
        username: String,
        password: String,
    ): String = withContext(Dispatchers.IO) {
        val res = authedCall(rawUrl, username, password, "system", "reboot", buildJsonObject {})
        if (res.statusCode != 0) {
            throw IOException("OpenWrt system.reboot rejected (code ${res.statusCode}).")
        }
        clearSession()
        "OpenWrt reboot command sent. Wait 30-60s, then refresh."
    }

    suspend fun fetchDhcpConfig(
        rawUrl: String,
        username: String,
        password: String,
    ): OpenWrtDhcpConfig = withContext(Dispatchers.IO) {
        val args = buildJsonObject { put("config", "dhcp") }
        val res = authedCall(rawUrl, username, password, "uci", "get", args)
        if (res.statusCode != 0) {
            throw IOException("OpenWrt ubus uci.get dhcp failed (code ${res.statusCode}).")
        }
        OpenWrtDhcpConfig(
            pools = parseDhcpPools(res.payload),
            staticLeases = parseStaticLeases(res.payload),
        )
    }

    suspend fun saveStaticLease(
        rawUrl: String,
        username: String,
        password: String,
        sectionName: String?,
        name: String,
        mac: String,
        ip: String,
        leaseTime: String,
        extraMacs: List<String> = emptyList(),
    ): String = withContext(Dispatchers.IO) {
        val cleanMac = normalizeAndValidateMac(mac)
        val cleanExtras = extraMacs.map(::normalizeAndValidateMac).filterNot { it == cleanMac }.distinct()
        val cleanIp = ip.trim()
        if (!isValidIpv4(cleanIp)) throw IOException("Invalid IPv4 address: $cleanIp")
        val cleanName = name.trim()
        if (cleanName.isNotEmpty() && !HOST_NAME_REGEX.matches(cleanName)) {
            throw IOException("Invalid hostname (use letters, digits, '-', '_', or '.').")
        }
        val cleanLease = leaseTime.trim().lowercase(Locale.ROOT)
        if (cleanLease.isNotEmpty() && !LEASE_TIME_REGEX.matches(cleanLease)) {
            throw IOException("Invalid lease time (example: 12h, 24h, 1d, 30m, or infinite).")
        }
        val values = buildJsonObject {
            if (cleanExtras.isEmpty()) {
                put("mac", cleanMac)
            } else {
                put("mac", buildJsonArray { (listOf(cleanMac) + cleanExtras).forEach(::add) })
            }
            put("ip", cleanIp)
            if (cleanName.isNotEmpty()) put("name", cleanName)
            if (cleanLease.isNotEmpty()) put("leasetime", cleanLease)
        }
        val label = cleanName.ifBlank { cleanIp }
        withPinnedUciTransaction(
            rawUrl = rawUrl,
            username = username,
            password = password,
            config = "dhcp",
            unchangedMessage = "No static lease changes to apply.",
            appliedMessage = "Static lease $label ($cleanIp) applied & confirmed.",
        ) { url, token ->
            if (sectionName.isNullOrBlank()) {
                val addRes = callWithToken(
                    url,
                    token,
                    "uci",
                    "add",
                    buildJsonObject {
                        put("config", "dhcp")
                        put("type", "host")
                        put("values", values)
                    },
                )
                if (addRes.statusCode != 0) {
                    throw IOException("Failed uci.add dhcp host (code ${addRes.statusCode}).")
                }
            } else {
                val setRes = callWithToken(
                    url,
                    token,
                    "uci",
                    "set",
                    buildJsonObject {
                        put("config", "dhcp")
                        put("section", sectionName)
                        put("values", values)
                    },
                )
                if (setRes.statusCode != 0) {
                    throw IOException("Failed uci.set dhcp.$sectionName (code ${setRes.statusCode}).")
                }
                if (cleanName.isEmpty()) deleteDhcpOption(url, token, sectionName, "name")
                if (cleanLease.isEmpty()) deleteDhcpOption(url, token, sectionName, "leasetime")
            }
        }
    }

    suspend fun deleteStaticLease(
        rawUrl: String,
        username: String,
        password: String,
        lease: OpenWrtStaticLease,
    ): String = withContext(Dispatchers.IO) {
        if (lease.sectionName.isBlank()) throw IOException("Static lease section name is empty.")
        val label = lease.name.ifBlank { lease.ip.ifBlank { lease.mac } }
        withPinnedUciTransaction(
            rawUrl = rawUrl,
            username = username,
            password = password,
            config = "dhcp",
            unchangedMessage = "No static lease changes to apply.",
            appliedMessage = "Static lease $label removed & confirmed.",
        ) { url, token ->
            val delRes = callWithToken(
                url,
                token,
                "uci",
                "delete",
                buildJsonObject {
                    put("config", "dhcp")
                    put("section", lease.sectionName)
                },
            )
            if (delRes.statusCode != 0) {
                throw IOException("Failed uci.delete dhcp.${lease.sectionName} (code ${delRes.statusCode}).")
            }
        }
    }

    private fun deleteDhcpOption(
        url: String,
        token: String,
        sectionName: String,
        option: String,
    ) {
        val delRes = callWithToken(
            url,
            token,
            "uci",
            "delete",
            buildJsonObject {
                put("config", "dhcp")
                put("section", sectionName)
                put("option", option)
            },
        )
        if (delRes.statusCode != 0 && delRes.statusCode != UBUS_NOT_FOUND && delRes.statusCode != UBUS_NO_DATA) {
            throw IOException("Failed uci.delete dhcp.$sectionName.$option (code ${delRes.statusCode}).")
        }
    }

    suspend fun updateDhcpPool(
        rawUrl: String,
        username: String,
        password: String,
        pool: OpenWrtDhcpPool,
        enabled: Boolean,
        start: Int,
        limit: Int,
        leaseTime: String,
        customDnsRaw: String,
    ): String = withContext(Dispatchers.IO) {
        if (pool.sectionName.isBlank()) throw IOException("DHCP section name is empty.")
        if (start !in 1..65535) throw IOException("DHCP start offset must be between 1 and 65535.")
        if (limit !in 1..65535) throw IOException("DHCP limit must be between 1 and 65535.")
        val cleanLease = leaseTime.trim().lowercase(Locale.ROOT)
        if (!LEASE_TIME_REGEX.matches(cleanLease)) {
            throw IOException("Invalid lease time (example: 12h, 24h, 1d, 30m, or infinite).")
        }
        val nextOptions = buildUpdatedDhcpOptions(pool.rawDhcpOptions, customDnsRaw)
        val setValues = buildJsonObject {
            put("ignore", if (enabled) "0" else "1")
            put("start", start.toString())
            put("limit", limit.toString())
            put("leasetime", cleanLease)
            if (nextOptions.isNotEmpty()) {
                put("dhcp_option", buildJsonArray { nextOptions.forEach(::add) })
            }
        }
        val targetLabel = pool.interfaceName.ifBlank { pool.sectionName }
        withPinnedUciTransaction(
            rawUrl = rawUrl,
            username = username,
            password = password,
            config = "dhcp",
            unchangedMessage = "No DHCP changes to apply.",
            appliedMessage = "DHCP $targetLabel applied & confirmed (start $start, limit $limit, lease $cleanLease).",
        ) { url, token ->
            val setRes = callWithToken(
                url,
                token,
                "uci",
                "set",
                buildJsonObject {
                    put("config", "dhcp")
                    put("section", pool.sectionName)
                    put("values", setValues)
                },
            )
            if (setRes.statusCode != 0) {
                throw IOException("Failed uci.set dhcp.${pool.sectionName} (code ${setRes.statusCode}).")
            }
            if (nextOptions.isEmpty() && pool.rawDhcpOptions.any { it.startsWith("6,") }) {
                deleteDhcpOption(url, token, pool.sectionName, "dhcp_option")
            }
        }
    }

    suspend fun fetchSqmQueues(
        rawUrl: String,
        username: String,
        password: String,
    ): List<OpenWrtSqmQueue> = withContext(Dispatchers.IO) {
        val args = buildJsonObject { put("config", "sqm") }
        val res = authedCall(rawUrl, username, password, "uci", "get", args)
        if (res.statusCode != 0) {
            throw IOException("OpenWrt ubus uci.get sqm failed (code ${res.statusCode}). Ensure sqm-scripts is installed.")
        }
        parseSqmQueues(res.payload)
    }

    /**
     * Applies an SQM queue edit using OpenWrt's 30s rollback guard, reverting staged changes if apply fails.
     */
    suspend fun updateSqmQueue(
        rawUrl: String,
        username: String,
        password: String,
        sectionName: String,
        enabled: Boolean,
        downloadKbps: Int,
        uploadKbps: Int,
    ): String = withContext(Dispatchers.IO) {
        if (sectionName.isBlank()) throw IOException("SQM section name is empty.")
        if (downloadKbps !in 0..10_000_000 || uploadKbps !in 0..10_000_000) {
            throw IOException("SQM download/upload must be between 0 and 10,000,000 kbit/s.")
        }
        val setArgs = buildJsonObject {
            put("config", "sqm")
            put("section", sectionName)
            put(
                "values",
                buildJsonObject {
                    put("enabled", if (enabled) "1" else "0")
                    put("download", downloadKbps.toString())
                    put("upload", uploadKbps.toString())
                },
            )
        }
        withPinnedUciTransaction(
            rawUrl = rawUrl,
            username = username,
            password = password,
            config = "sqm",
            unchangedMessage = "No SQM changes to apply.",
            appliedMessage = "SQM $sectionName applied & confirmed ($downloadKbps/$uploadKbps kbit/s).",
        ) { url, token ->
            val setRes = callWithToken(url, token, "uci", "set", setArgs)
            if (setRes.statusCode != 0) {
                throw IOException("Failed uci.set sqm.$sectionName (code ${setRes.statusCode}).")
            }
        }
    }

    suspend fun fetchFirewall(
        rawUrl: String,
        username: String,
        password: String,
    ): OpenWrtFirewallSnapshot = withContext(Dispatchers.IO) {
        val args = buildJsonObject { put("config", "firewall") }
        val res = authedCall(rawUrl, username, password, "uci", "get", args)
        if (res.statusCode != 0) {
            throw IOException("OpenWrt ubus uci.get firewall failed (code ${res.statusCode}).")
        }
        parseFirewall(res.payload)
    }

    suspend fun setFirewallEnabled(
        rawUrl: String,
        username: String,
        password: String,
        sectionName: String,
        label: String,
        enabled: Boolean,
    ): String = withContext(Dispatchers.IO) {
        if (sectionName.isBlank()) throw IOException("Firewall section name is empty.")
        val setArgs = buildJsonObject {
            put("config", "firewall")
            put("section", sectionName)
            put("values", buildJsonObject { put("enabled", if (enabled) "1" else "0") })
        }
        val word = if (enabled) "enabled" else "disabled"
        withPinnedUciTransaction(
            rawUrl = rawUrl,
            username = username,
            password = password,
            config = "firewall",
            unchangedMessage = "No firewall changes to apply.",
            appliedMessage = "Firewall $label $word & confirmed.",
        ) { url, token ->
            val setRes = callWithToken(url, token, "uci", "set", setArgs)
            if (setRes.statusCode != 0) {
                throw IOException("Failed uci.set firewall.$sectionName (code ${setRes.statusCode}).")
            }
        }
    }

    // Pin one rpcd session across stage -> apply -> confirm because OpenWrt scopes staged UCI files and rollback timers per SID.
    private suspend fun withPinnedUciTransaction(
        rawUrl: String,
        username: String,
        password: String,
        config: String,
        unchangedMessage: String,
        appliedMessage: String,
        stage: (url: String, token: String) -> Unit,
    ): String {
        val url = LabHttp.normalizeUbusUrl(rawUrl)
        val user = username.trim().ifEmpty { "root" }
        var token = getOrLoginToken(url, user, password)
        try {
            stage(url, token)
        } catch (_: UbusAccessDeniedException) {
            token = getOrLoginToken(url, user, password, rejectedToken = token)
            try {
                stage(url, token)
            } catch (err: Throwable) {
                revertBestEffort(url, token, config)
                throw err
            }
        } catch (err: Throwable) {
            revertBestEffort(url, token, config)
            throw err
        }
        return applyUciWithRollback(
            url = url,
            token = token,
            config = config,
            unchangedMessage = unchangedMessage,
            appliedMessage = appliedMessage,
        )
    }

    private suspend fun applyUciWithRollback(
        url: String,
        token: String,
        config: String,
        unchangedMessage: String,
        appliedMessage: String,
    ): String {
        val applyArgs = buildJsonObject {
            put("rollback", true)
            put("timeout", SQM_ROLLBACK_SECONDS)
        }
        val applyRes = try {
            callWithToken(url, token, "uci", "apply", applyArgs)
        } catch (err: Throwable) {
            revertBestEffort(url, token, config)
            throw err
        }
        if (applyRes.statusCode == UBUS_NO_DATA) {
            return unchangedMessage
        }
        if (applyRes.statusCode != 0) {
            revertBestEffort(url, token, config)
            throw IOException("Failed uci.apply (code ${applyRes.statusCode}); staged $config changes reverted.")
        }
        // Give rpcd's async reload_config time to apply firewall/dnsmasq rules before probing reachability.
        if (uciSettleDelayMs > 0L) delay(uciSettleDelayMs)
        val probe = callWithToken(url, token, "system", "board", buildJsonObject {})
        if (probe.statusCode != 0) {
            throw IOException("Router did not respond after apply; automatic rollback runs in ${SQM_ROLLBACK_SECONDS}s.")
        }
        val confirmRes = callWithToken(url, token, "uci", "confirm", buildJsonObject {})
        if (confirmRes.statusCode != 0) {
            throw IOException("Failed uci.confirm (code ${confirmRes.statusCode}); changes will roll back automatically.")
        }
        return appliedMessage
    }

    private fun revertBestEffort(url: String, token: String, config: String) {
        runCatching {
            callWithToken(url, token, "uci", "revert", buildJsonObject { put("config", config) })
        }
    }

    private fun callWithToken(
        url: String,
        token: String,
        obj: String,
        method: String,
        args: JsonObject,
    ): UbusCallResult = parseUbusCallResult(callUbus(url, token, obj, method, args), "$obj.$method")

    private fun getOrLoginToken(
        url: String,
        user: String,
        password: String,
        rejectedToken: String? = null,
    ): String {
        synchronized(sessionLock) {
            val cur = cachedSession
            if (cur != null && cur.url == url && cur.username == user && cur.password == password && cur.token != rejectedToken) {
                return cur.token
            }
        }
        // Serialize logins so parallel refresh calls share one rpcd session instead of triggering a login storm.
        synchronized(loginLock) {
            val genAtStart = synchronized(sessionLock) {
                val cur = cachedSession
                if (cur != null && cur.url == url && cur.username == user && cur.password == password && cur.token != rejectedToken) {
                    return cur.token
                }
                if (rejectedToken != null && cur?.token == rejectedToken) {
                    cachedSession = null
                }
                sessionGeneration
            }
            val fresh = login(url, user, password)
            synchronized(sessionLock) {
                if (sessionGeneration == genAtStart) {
                    cachedSession = CachedSession(url, user, password, fresh)
                }
            }
            return fresh
        }
    }

    private fun authedCall(
        rawUrl: String,
        username: String,
        password: String,
        obj: String,
        method: String,
        args: JsonObject,
    ): UbusCallResult {
        val url = LabHttp.normalizeUbusUrl(rawUrl)
        val user = username.trim().ifEmpty { "root" }
        val context = "$obj.$method"
        val firstToken = getOrLoginToken(url, user, password)

        try {
            val firstPass = parseUbusCallResult(callUbus(url, firstToken, obj, method, args), context)
            if (firstPass.statusCode != UBUS_PERMISSION_DENIED) return firstPass
        } catch (_: UbusAccessDeniedException) {
            // Fall through to single relogin retry for expired sessions (JSON-RPC -32002).
        }

        val retryToken = getOrLoginToken(url, user, password, rejectedToken = firstToken)
        return parseUbusCallResult(callUbus(url, retryToken, obj, method, args), context)
    }

    fun clearSession() {
        synchronized(sessionLock) {
            sessionGeneration += 1L
            cachedSession = null
        }
    }

    private fun login(url: String, username: String, password: String): String {
        val args = buildJsonObject {
            put("username", username)
            put("password", password)
        }
        val body = callUbus(url, ANONYMOUS_SESSION, "session", "login", args)
        return parseLoginSession(body)
    }

    private fun callUbus(
        url: String,
        session: String,
        obj: String,
        method: String,
        args: JsonObject,
    ): String {
        val rpc = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "call")
            put(
                "params",
                buildJsonArray {
                    add(session)
                    add(obj)
                    add(method)
                    add(args)
                },
            )
        }.toString()
        LabHttp.execute(
            url = url,
            method = "POST",
            jsonBody = rpc,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_BYTES, "OpenWrt ubus")
            if (!resp.isSuccessful) {
                throw IOException("OpenWrt ubus (HTTP ${resp.code}). Ensure /ubus is enabled.")
            }
            return body
        }
    }

    data class UbusCallResult(val statusCode: Int, val payload: JsonObject?)

    private class UbusAccessDeniedException(message: String) : IOException(message)
    private class UbusMethodNotFoundException(message: String) : IOException(message)

    companion object {
        const val ANONYMOUS_SESSION = "00000000000000000000000000000000"
        private const val JSONRPC_METHOD_NOT_FOUND = -32601
        private const val JSONRPC_ACCESS_DENIED = -32002
        private const val UBUS_METHOD_NOT_FOUND = 2
        private const val UBUS_PERMISSION_DENIED = 6
        private const val UBUS_NO_DATA = 5
        private const val UBUS_NOT_FOUND = 4
        private const val SQM_ROLLBACK_SECONDS = 30
        private const val UCI_SETTLE_DELAY_MS = 1_500L
        private const val MAX_BYTES = 1024L * 1024L
        private const val EPOCH_THRESHOLD = 1_000_000_000L
        private val IFACE_NAME_REGEX = Regex("""^[a-zA-Z0-9_.-]{1,32}$""")
        private val LEASE_TIME_REGEX = Regex("""^(infinite|[1-9][0-9]*[smhd])$""")
        private val MAC_REGEX = Regex("""^([0-9A-F]{2}:){5}[0-9A-F]{2}$""")
        private val HOST_NAME_REGEX = Regex("""^[a-zA-Z0-9][a-zA-Z0-9._-]{0,62}$""")

        fun normalizeAndValidateMac(raw: String): String {
            val clean = raw.trim().uppercase(Locale.ROOT).replace('-', ':')
            if (!MAC_REGEX.matches(clean)) {
                throw IOException("Invalid MAC address (example: AA:BB:CC:DD:EE:01).")
            }
            return clean
        }

        fun isValidIpv4(raw: String): Boolean {
            val parts = raw.trim().split('.')
            if (parts.size != 4) return false
            return parts.all { p -> p.isNotEmpty() && p.all(Char::isDigit) && (p.toIntOrNull() ?: 999) in 0..255 }
        }

        private fun ipv4SortKey(ip: String): Long {
            val parts = ip.trim().split('.')
            if (parts.size != 4) return Long.MAX_VALUE
            var out = 0L
            for (p in parts) {
                val n = p.toLongOrNull() ?: return Long.MAX_VALUE
                if (n !in 0L..255L) return Long.MAX_VALUE
                out = (out shl 8) or n
            }
            return out
        }

        fun parseStaticLeases(payload: JsonObject?): List<OpenWrtStaticLease> {
            val values = payload?.get("values") as? JsonObject ?: return emptyList()
            return values.entries.mapNotNull { (key, elem) ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                if (obj[".type"]?.jsonPrimitive?.contentOrNull != "host") return@mapNotNull null
                val section = obj[".name"]?.jsonPrimitive?.contentOrNull?.ifBlank { key } ?: key
                val allMacs = jsonStringList(obj, "mac").map { it.uppercase(Locale.ROOT) }
                val mac = allMacs.firstOrNull().orEmpty()
                val ip = obj["ip"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                if (mac.isEmpty() && ip.isEmpty()) return@mapNotNull null
                OpenWrtStaticLease(
                    sectionName = section,
                    name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
                    mac = mac,
                    ip = ip,
                    leaseTime = obj["leasetime"]?.jsonPrimitive?.contentOrNull.orEmpty().trim(),
                    extraMacs = allMacs.drop(1),
                )
            }.sortedWith(compareBy({ ipv4SortKey(it.ip) }, { it.name.lowercase(Locale.ROOT) }, { it.mac }))
        }

        fun parseDhcpPools(payload: JsonObject?): List<OpenWrtDhcpPool> {
            val values = payload?.get("values") as? JsonObject ?: return emptyList()
            return values.entries.mapNotNull { (key, elem) ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                if (obj[".type"]?.jsonPrimitive?.contentOrNull != "dhcp") return@mapNotNull null
                val section = obj[".name"]?.jsonPrimitive?.contentOrNull?.ifBlank { key } ?: key
                val iface = obj["interface"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { section }
                val rawOptions = jsonStringList(obj, "dhcp_option")
                val dnsList = rawOptions
                    .filter { it.startsWith("6,") }
                    .flatMap { it.removePrefix("6,").split(',') }
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                OpenWrtDhcpPool(
                    sectionName = section,
                    interfaceName = iface,
                    enabled = obj["ignore"]?.jsonPrimitive?.contentOrNull != "1",
                    start = obj["start"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceIn(1, 65535) ?: 100,
                    limit = obj["limit"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceIn(1, 65535) ?: 150,
                    leaseTime = obj["leasetime"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "12h" },
                    customDns = dnsList,
                    rawDhcpOptions = rawOptions,
                )
            }.sortedWith(compareBy({ ifaceSortRank(it.interfaceName) }, { it.interfaceName }))
        }

        fun buildUpdatedDhcpOptions(existingOptions: List<String>, customDnsRaw: String): List<String> {
            val preserved = existingOptions.filterNot { it.startsWith("6,") }
            val dnsEntries = customDnsRaw
                .split(',', ' ', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (dnsEntries.isEmpty()) return preserved
            for (ip in dnsEntries) {
                if (!isValidIpv4(ip)) {
                    throw IOException("Invalid IPv4 DNS address: $ip")
                }
            }
            return preserved + "6,${dnsEntries.distinct().joinToString(",")}"
        }

        private fun jsonStringList(obj: JsonObject, key: String): List<String> = when (val elem = obj[key]) {
            is JsonArray -> elem.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            else -> elem?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let(::listOf).orEmpty()
        }

        fun parseBoardInfo(boardPayload: JsonObject?, infoPayload: JsonObject?): OpenWrtBoardInfo {
            val releaseObj = boardPayload?.get("release") as? JsonObject
            val uptime = infoPayload?.get("uptime")?.jsonPrimitive?.longOrNull?.takeIf { it >= 0L }
            val loadArr = infoPayload?.get("load") as? JsonArray
            val load1 = loadArr?.getOrNull(0)?.jsonPrimitive?.doubleOrNull
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?.let { it / 65536.0 }
            val memObj = infoPayload?.get("memory") as? JsonObject
            val memTotal = memObj?.get("total")?.jsonPrimitive?.longOrNull ?: 0L
            val memAvail = memObj?.get("available")?.jsonPrimitive?.longOrNull
                ?: memObj?.get("free")?.jsonPrimitive?.longOrNull
                ?: 0L
            val memUsedPct = if (memTotal > 0L) {
                ((memTotal - memAvail).coerceAtLeast(0L).toDouble() * 100.0 / memTotal.toDouble()).coerceIn(0.0, 100.0)
            } else null
            return OpenWrtBoardInfo(
                hostname = boardPayload?.get("hostname")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "OpenWrt" },
                model = boardPayload?.get("model")?.jsonPrimitive?.contentOrNull.orEmpty(),
                kernel = boardPayload?.get("kernel")?.jsonPrimitive?.contentOrNull.orEmpty(),
                release = releaseObj?.get("description")?.jsonPrimitive?.contentOrNull
                    ?: releaseObj?.get("version")?.jsonPrimitive?.contentOrNull.orEmpty(),
                uptimeSeconds = uptime,
                load1 = load1,
                memUsedPercent = memUsedPct,
            )
        }

        fun parseInterfaces(payload: JsonObject?): List<OpenWrtInterfaceInfo> {
            val arr = payload?.get("interface") as? JsonArray ?: return emptyList()
            return arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val name = obj["interface"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty() || name == "loopback") return@mapNotNull null
                val ipv4 = parseAddrArray(obj["ipv4-address"])
                val ipv6 = parseAddrArray(obj["ipv6-address"]) + parseAddrArray(obj["ipv6-prefix"])
                OpenWrtInterfaceInfo(
                    name = name,
                    up = obj["up"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() == true,
                    proto = obj["proto"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    device = obj["l3_device"]?.jsonPrimitive?.contentOrNull
                        ?: obj["device"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    ipv4Addresses = ipv4,
                    ipv6Addresses = ipv6.distinct(),
                    uptimeSeconds = obj["uptime"]?.jsonPrimitive?.longOrNull?.takeIf { it >= 0L },
                )
            }.sortedWith(compareBy({ ifaceSortRank(it.name) }, { it.name }))
        }

        private fun parseAddrArray(elem: kotlinx.serialization.json.JsonElement?): List<String> =
            (elem as? JsonArray).orEmpty().mapNotNull { addrElem ->
                val addrObj = addrElem as? JsonObject ?: return@mapNotNull null
                val ip = addrObj["address"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val mask = addrObj["mask"]?.jsonPrimitive?.intOrNull
                if (mask != null) "$ip/$mask" else ip
            }

        private fun ifaceSortRank(name: String): Int = when (name) {
            "wan", "wan_6" -> 0
            "lan" -> 1
            "family" -> 2
            "guest" -> 3
            "tailscale" -> 4
            else -> 5
        }

        fun parseSqmQueues(payload: JsonObject?): List<OpenWrtSqmQueue> {
            val values = payload?.get("values") as? JsonObject ?: return emptyList()
            return values.entries.mapNotNull { (key, elem) ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                if (obj[".type"]?.jsonPrimitive?.contentOrNull != "queue") return@mapNotNull null
                val section = obj[".name"]?.jsonPrimitive?.contentOrNull?.ifBlank { key } ?: key
                OpenWrtSqmQueue(
                    sectionName = section,
                    enabled = obj["enabled"]?.jsonPrimitive?.contentOrNull == "1",
                    interfaceName = obj["interface"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    downloadKbps = obj["download"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                    uploadKbps = obj["upload"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                    qdisc = obj["qdisc"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }.sortedWith(compareBy({ if (it.interfaceName.contains("wan")) 0 else 1 }, { it.interfaceName }))
        }

        fun parseFirewall(payload: JsonObject?): OpenWrtFirewallSnapshot {
            val values = payload?.get("values") as? JsonObject ?: return OpenWrtFirewallSnapshot()
            val zones = mutableListOf<OpenWrtFirewallZone>()
            val rules = mutableListOf<OpenWrtFirewallRule>()
            val redirects = mutableListOf<OpenWrtFirewallRedirect>()
            for ((key, elem) in values) {
                val obj = elem as? JsonObject ?: continue
                val section = obj[".name"]?.jsonPrimitive?.contentOrNull?.ifBlank { key } ?: key
                when (obj[".type"]?.jsonPrimitive?.contentOrNull) {
                    "zone" -> zones += OpenWrtFirewallZone(
                        name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { section },
                        input = obj["input"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "ACCEPT" },
                        output = obj["output"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "ACCEPT" },
                        forward = obj["forward"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "REJECT" },
                        masq = obj["masq"]?.jsonPrimitive?.contentOrNull == "1",
                    )
                    "rule" -> rules += OpenWrtFirewallRule(
                        sectionName = section,
                        name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { section },
                        // OpenWrt treats an omitted "enabled" option on firewall rules as enabled.
                        enabled = obj["enabled"]?.jsonPrimitive?.contentOrNull != "0",
                        src = jsonStringList(obj, "src").joinToString("/"),
                        dest = jsonStringList(obj, "dest").joinToString("/"),
                        proto = jsonStringList(obj, "proto").joinToString("/"),
                        destPort = jsonStringList(obj, "dest_port").joinToString("/"),
                        target = obj["target"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "ACCEPT" },
                    )
                    "redirect" -> redirects += OpenWrtFirewallRedirect(
                        sectionName = section,
                        name = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { section },
                        enabled = obj["enabled"]?.jsonPrimitive?.contentOrNull != "0",
                        src = jsonStringList(obj, "src").joinToString("/"),
                        srcDport = jsonStringList(obj, "src_dport").joinToString("/"),
                        dest = jsonStringList(obj, "dest").joinToString("/"),
                        destIp = obj["dest_ip"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        destPort = jsonStringList(obj, "dest_port").joinToString("/"),
                        proto = jsonStringList(obj, "proto").joinToString("/"),
                    )
                }
            }
            return OpenWrtFirewallSnapshot(
                zones = zones.sortedBy { it.name.lowercase(Locale.ROOT) },
                rules = rules,
                redirects = redirects,
            )
        }

        fun parseUbusCallResult(rawJson: String, context: String = ""): UbusCallResult {
            val root = LabHttp.json.parseToJsonElement(rawJson).jsonObject
            root["error"]?.let { errElem ->
                val errObj = errElem as? JsonObject
                val code = errObj?.get("code")?.jsonPrimitive?.intOrNull
                val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: errElem.toString()
                val prefix = if (context.isNotBlank()) "OpenWrt ubus $context" else "OpenWrt ubus error"
                if (code == JSONRPC_METHOD_NOT_FOUND) {
                    throw UbusMethodNotFoundException("$prefix: $msg")
                }
                if (code == JSONRPC_ACCESS_DENIED || msg.equals("Access denied", ignoreCase = true)) {
                    val hint = if (context.isNotBlank()) " (check rpcd ACL/session)" else ""
                    throw UbusAccessDeniedException("$prefix: $msg$hint")
                }
                throw IOException("$prefix: $msg")
            }
            val resultArr: JsonArray = root["result"]?.jsonArray
                ?: throw IOException("ubus response missing result array.")
            val code = resultArr.getOrNull(0)?.jsonPrimitive?.intOrNull
                ?: throw IOException("ubus response missing status code.")
            val payload = resultArr.getOrNull(1) as? JsonObject
            return UbusCallResult(code, payload)
        }

        fun parseLoginSession(rawJson: String): String {
            val result = parseUbusCallResult(rawJson)
            if (result.statusCode != 0) {
                throw IOException("OpenWrt ubus login failed (code ${result.statusCode}). Check username/password.")
            }
            return result.payload?.get("ubus_rpc_session")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: throw IOException("OpenWrt login did not return ubus_rpc_session.")
        }

        fun parseDhcpLeases(payload: JsonObject?, nowEpochSec: Long): List<DhcpLeaseItem> {
            val leasesElem = payload?.get("dhcp_leases") ?: return emptyList()
            val dtos = LabHttp.json.decodeFromJsonElement(
                ListSerializer(OpenWrtDhcpLeaseDto.serializer()),
                leasesElem,
            )
            return dtos.mapNotNull { dto ->
                val ip = dto.ipaddr.trim()
                if (ip.isEmpty()) return@mapNotNull null
                val rawExp = dto.expires
                val remaining = when {
                    rawExp == null || rawExp <= 0L -> null
                    // Handle both remaining-seconds and Unix-epoch formats emitted across OpenWrt versions.
                    rawExp >= EPOCH_THRESHOLD -> (rawExp - nowEpochSec).coerceAtLeast(0L)
                    else -> rawExp
                }
                DhcpLeaseItem(
                    hostname = dto.hostname?.trim().orEmpty().ifEmpty { "(no hostname)" },
                    ipAddress = ip,
                    macAddress = dto.macaddr.trim().uppercase(Locale.ROOT),
                    expiresSeconds = remaining,
                )
            }.sortedBy { ipv4SortKey(it.ipAddress) }
        }
    }
}
