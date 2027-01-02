package com.dev.hearth.data.network

import android.content.Context
import android.net.ConnectivityManager
import com.dev.hearth.data.model.DiscoveryCandidate
import com.dev.hearth.data.model.DiscoveryTarget
import com.dev.hearth.data.model.NetworkHint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import javax.net.ssl.SSLHandshakeException

object LanScanner {
    private val SCAN_PORTS = listOf(80, 443, 3000, 8080, 8085, 8443, 9000, 9443, 61208)
    private const val MAX_CONCURRENT_PROBES = 64
    private const val TCP_TIMEOUT_MS = 150
    private const val HTTP_CONNECT_TIMEOUT_MS = 1_200
    private const val HTTP_READ_TIMEOUT_MS = 1_500
    private const val MAX_PROBE_BYTES = 16L * 1024L
    private const val UBUS_PROBE_BODY =
        """{"jsonrpc":"2.0","id":1,"method":"call","params":["00000000000000000000000000000000","session","login",{}]}"""

    fun readActiveNetworkHint(context: Context): NetworkHint {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkHint()
        val network = cm.activeNetwork ?: return NetworkHint()
        val props = cm.getLinkProperties(network) ?: return NetworkHint()
        val localIp = props.linkAddresses
            .mapNotNull { it.address as? Inet4Address }
            .firstOrNull { addr ->
                !addr.isLoopbackAddress && LabHttp.isPrivateOrLocalHost(addr.hostAddress.orEmpty())
            }?.hostAddress
        val gateway = props.routes
            .firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress
            ?.takeIf { it != "0.0.0.0" && LabHttp.isPrivateOrLocalHost(it) }
        val dns = props.dnsServers
            .mapNotNull { it as? Inet4Address }
            .mapNotNull { it.hostAddress }
            .filter { LabHttp.isPrivateOrLocalHost(it) }
            .distinct()
        return NetworkHint(
            subnetPrefix = localIp?.let(::deriveIpv4Prefix),
            gatewayIpv4 = gateway,
            dnsServers = dns,
        )
    }

    suspend fun scanSubnets(
        prefixes: List<String>,
        hint: NetworkHint,
        onProgress: (String) -> Unit,
    ): List<DiscoveryCandidate> = withContext(Dispatchers.IO) {
        val cleanPrefixes = prefixes.mapNotNull(::normalizeSubnetPrefix).distinct()
        if (cleanPrefixes.isEmpty()) return@withContext emptyList()

        val found = mutableListOf<DiscoveryCandidate>()
        val openEndpoints = mutableListOf<Pair<String, Int>>()
        val sem = Semaphore(MAX_CONCURRENT_PROBES)

        for (prefix in cleanPrefixes) {
            onProgress("Scanning ports on $prefix.1-254...")
            val hits = coroutineScope {
                val jobs = mutableListOf<kotlinx.coroutines.Deferred<Pair<String, Int>?>>()
                for (hostIdx in 1..254) {
                    val ip = "$prefix.$hostIdx"
                    for (port in SCAN_PORTS) {
                        jobs += async {
                            sem.withPermit {
                                if (isTcpOpen(ip, port, TCP_TIMEOUT_MS)) ip to port else null
                            }
                        }
                    }
                }
                jobs.awaitAll().filterNotNull()
            }
            openEndpoints.addAll(hits)
        }

        val uniqueHits = openEndpoints.distinct()
        onProgress("Fingerprinting ${uniqueHits.size} open ports...")
        val probeSem = Semaphore(16)
        val probed = coroutineScope {
            uniqueHits.map { (ip, port) ->
                async {
                    probeSem.withPermit {
                        fingerprintEndpoint(ip, port, hint)
                    }
                }
            }.awaitAll().flatten()
        }
        found.addAll(probed)

        // Include the active gateway as a hint if /ubus was not enabled or did not respond.
        val gw = hint.gatewayIpv4
        if (gw != null && found.none { it.target == DiscoveryTarget.OPENWRT_WEB || it.target == DiscoveryTarget.OPENWRT_UBUS }) {
            found += DiscoveryCandidate(
                target = DiscoveryTarget.OPENWRT_WEB,
                url = "http://$gw",
                detail = "Wi-Fi default gateway (OpenWrt candidate)",
            )
        }

        found.distinctBy { it.target to it.url }
            .sortedWith(compareBy({ it.target.ordinal }, { it.url }))
    }

    private fun isTcpOpen(ip: String, port: Int, timeoutMs: Int): Boolean =
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
            }
            true
        } catch (_: Throwable) {
            false
        }

    private fun fingerprintEndpoint(
        ip: String,
        port: Int,
        hint: NetworkHint,
    ): List<DiscoveryCandidate> {
        val scheme = if (port == 443 || port == 8443 || port == 9443) "https" else "http"
        val baseUrl = if ((scheme == "http" && port == 80) || (scheme == "https" && port == 443)) {
            "$scheme://$ip"
        } else {
            "$scheme://$ip:$port"
        }
        val dnsNote = if (ip in hint.dnsServers) " (active phone DNS)" else ""
        val gwNote = if (ip == hint.gatewayIpv4) " (gateway)" else ""
        val results = mutableListOf<DiscoveryCandidate>()

        // Glances host metrics API check (default port 61208).
        if (port == 61208) {
            val glancesDetail = probeGlances(baseUrl)
            if (glancesDetail != null) {
                results += DiscoveryCandidate(
                    target = DiscoveryTarget.GLANCES,
                    url = baseUrl,
                    detail = glancesDetail,
                )
                return results
            }
        }

        // Portainer check (/api/status is unauthenticated and includes InstanceID).
        if (port == 9000 || port == 9443 || port == 80 || port == 443) {
            val pHit = probePortainer(baseUrl, port)
            if (pHit != null) {
                results += pHit
                if (port == 9000 || port == 9443) return results
            }
        }

        // OpenWrt ubus JSON-RPC check.
        if (port == 80 || port == 443) {
            val ubusHit = runCatching {
                LabHttp.execute(
                    url = "$baseUrl/ubus",
                    method = "POST",
                    jsonBody = UBUS_PROBE_BODY,
                    connectTimeoutMs = HTTP_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = HTTP_READ_TIMEOUT_MS,
                    followRedirects = false,
                ).use { resp ->
                    val body = resp.readBoundedString(MAX_PROBE_BYTES, "probe ubus")
                    classifyUbusResponse(resp.code, body)
                }
            }.getOrDefault(false)
            if (ubusHit) {
                results += DiscoveryCandidate(
                    target = DiscoveryTarget.OPENWRT_UBUS,
                    url = "$baseUrl/ubus",
                    detail = "ubus endpoint active$gwNote",
                )
                results += DiscoveryCandidate(
                    target = DiscoveryTarget.OPENWRT_WEB,
                    url = baseUrl,
                    detail = "LuCI OpenWrt$gwNote",
                )
                return results
            }
        }

        // Pi-hole v6 check (/api/dns/blocking returns 200 or 401 JSON with "took").
        if (port == 80 || port == 8080 || port == 8443 || port == 443) {
            val piholeDetail = runCatching {
                LabHttp.execute(
                    url = "$baseUrl/api/dns/blocking",
                    connectTimeoutMs = HTTP_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = HTTP_READ_TIMEOUT_MS,
                    followRedirects = false,
                ).use { resp ->
                    val body = resp.readBoundedString(MAX_PROBE_BYTES, "probe pihole")
                    classifyPiholeV6Response(resp.code, body)
                }
            }.getOrNull()
            if (piholeDetail != null) {
                results += DiscoveryCandidate(
                    target = DiscoveryTarget.PIHOLE,
                    url = baseUrl,
                    detail = "$piholeDetail$dnsNote",
                )
                return results
            }
        }

        // AdGuard Home check (/control/status returns protection_enabled or AdGuard Basic realm).
        if (port == 3000 || port == 80 || port == 8080 || port == 8085 || port == 443) {
            val adgDetail = runCatching {
                LabHttp.execute(
                    url = "$baseUrl/control/status",
                    connectTimeoutMs = HTTP_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = HTTP_READ_TIMEOUT_MS,
                    followRedirects = false,
                ).use { resp ->
                    val body = resp.readBoundedString(MAX_PROBE_BYTES, "probe adguard")
                    val authHdr = resp.header("WWW-Authenticate").orEmpty()
                    classifyAdGuardResponse(resp.code, body, authHdr)
                }
            }.getOrNull()
            if (adgDetail != null) {
                results += DiscoveryCandidate(
                    target = DiscoveryTarget.ADGUARD,
                    url = baseUrl,
                    detail = "$adgDetail$dnsNote",
                )
                return results
            }
        }

        // Lightweight HTML title/header probe for Switch Ruijie eWeb, ONT Huawei, or AdGuard login page.
        if (port == 80 || port == 443 || port == 3000 || port == 8080 || port == 8085) {
            val htmlTarget = runCatching {
                LabHttp.execute(
                    url = baseUrl,
                    connectTimeoutMs = HTTP_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = HTTP_READ_TIMEOUT_MS,
                    followRedirects = false,
                ).use { resp ->
                    val location = resp.header("Location").orEmpty()
                    val server = resp.header("Server").orEmpty()
                    val body = resp.readBoundedString(MAX_PROBE_BYTES, "probe html")
                    classifyWebUiFingerprint(body, location, server) ?: if (
                        resp.code in setOf(301, 302, 303, 307, 308) &&
                        location.trimEnd('/').endsWith("/login.html")
                    ) {
                        LabHttp.execute(
                            url = "$baseUrl/login.html",
                            connectTimeoutMs = HTTP_CONNECT_TIMEOUT_MS,
                            readTimeoutMs = HTTP_READ_TIMEOUT_MS,
                            followRedirects = false,
                        ).use { loginResp ->
                            val loginBody = loginResp.readBoundedString(MAX_PROBE_BYTES, "probe login")
                            classifyWebUiFingerprint(loginBody, location, server)
                        }
                    } else null
                }
            }.getOrNull()
            if (htmlTarget != null) {
                results += DiscoveryCandidate(
                    target = htmlTarget.first,
                    url = baseUrl,
                    detail = "${htmlTarget.second}$gwNote",
                )
            }
        }

        return results
    }

    private fun probeGlances(baseUrl: String): String? {
        for (ver in GlancesClient.SUPPORTED_API_VERSIONS) {
            val hit = runCatching {
                LabHttp.execute(
                    url = "$baseUrl/api/$ver/quicklook",
                    connectTimeoutMs = HTTP_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = HTTP_READ_TIMEOUT_MS,
                    followRedirects = false,
                ).use { resp ->
                    val body = resp.readBoundedString(MAX_PROBE_BYTES, "probe glances")
                    classifyGlancesResponse(resp.code, body, ver)
                }
            }.getOrNull()
            if (hit != null) return hit
        }
        return null
    }

    private fun probePortainer(baseUrl: String, port: Int): DiscoveryCandidate? =
        try {
            LabHttp.execute(
                url = "$baseUrl/api/status",
                connectTimeoutMs = HTTP_CONNECT_TIMEOUT_MS,
                readTimeoutMs = HTTP_READ_TIMEOUT_MS,
                followRedirects = false,
            ).use { resp ->
                val body = resp.readBoundedString(MAX_PROBE_BYTES, "probe portainer")
                classifyPortainerStatus(resp.code, body)?.let { ver ->
                    DiscoveryCandidate(
                        target = DiscoveryTarget.PORTAINER,
                        url = baseUrl,
                        detail = "Portainer $ver",
                    )
                }
            }
        } catch (err: Throwable) {
            // Surface self-signed TLS on Portainer's default HTTPS port instead of silently dropping it.
            val isTls = err is SSLHandshakeException || err.cause is SSLHandshakeException
            if (port == 9443 && isTls) {
                DiscoveryCandidate(
                    target = DiscoveryTarget.PORTAINER,
                    url = baseUrl,
                    detail = "Port 9443 active (self-signed TLS; use HTTP :9000 or install CA)",
                )
            } else {
                null
            }
        }

    fun deriveIpv4Prefix(ipv4: String): String? {
        val parts = ipv4.trim().split('.')
        if (parts.size != 4) return null
        val nums = parts.map { it.toIntOrNull() ?: return null }
        if (nums.any { it !in 0..255 }) return null
        return "${nums[0]}.${nums[1]}.${nums[2]}"
    }

    fun normalizeSubnetPrefix(raw: String): String? {
        val clean = raw.trim().removeSuffix("/24").removeSuffix(".")
        if (clean.isEmpty()) return null
        val parts = clean.split('.')
        val octets = when (parts.size) {
            3 -> parts
            4 -> parts.take(3)
            else -> return null
        }
        val nums = octets.map { it.toIntOrNull() ?: return null }
        if (nums.any { it !in 0..255 }) return null
        val prefix = "${nums[0]}.${nums[1]}.${nums[2]}"
        return prefix.takeIf { LabHttp.isPrivateOrLocalHost("$it.1") }
    }

    fun classifyGlancesResponse(code: Int, body: String, apiVersion: Int): String? {
        if (code != 200 || !body.trimStart().startsWith("{")) return null
        val obj = runCatching { LabHttp.json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        return if (obj.containsKey("cpu") && obj.containsKey("mem")) "Glances API v$apiVersion" else null
    }

    fun classifyPortainerStatus(code: Int, body: String): String? {
        if (code != 200 || !body.trimStart().startsWith("{")) return null
        val obj = runCatching { LabHttp.json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val version = obj["Version"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        return if (obj.containsKey("InstanceID")) version else null
    }

    fun classifyUbusResponse(code: Int, body: String): Boolean {
        if (code != 200 || !body.trimStart().startsWith("{")) return false
        val obj = runCatching { LabHttp.json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return false
        return obj["jsonrpc"]?.jsonPrimitive?.contentOrNull == "2.0" && obj.containsKey("result")
    }

    fun classifyPiholeV6Response(code: Int, body: String): String? {
        if (!body.trimStart().startsWith("{")) return null
        val obj = runCatching { LabHttp.json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        if (!obj.containsKey("took")) return null
        val blocking = obj["blocking"]?.jsonPrimitive?.contentOrNull?.lowercase(Locale.ROOT)
        if (code == 200 && (blocking == "enabled" || blocking == "disabled")) {
            return "Pi-hole v6 ($blocking)"
        }
        val errKey = (obj["error"] as? JsonObject)?.get("key")?.jsonPrimitive?.contentOrNull
        if (code == 401 && errKey == "unauthorized") {
            return "Pi-hole v6 (App Password required)"
        }
        return null
    }

    fun classifyAdGuardResponse(code: Int, body: String, wwwAuthenticate: String): String? {
        if (code == 200 && body.trimStart().startsWith("{")) {
            val obj = runCatching { LabHttp.json.parseToJsonElement(body).jsonObject }.getOrNull()
            if (obj != null && obj.containsKey("protection_enabled")) {
                val ver = obj["version"]?.jsonPrimitive?.contentOrNull.orEmpty()
                return "AdGuard Home ${ver}".trim()
            }
        }
        if ((code == 401 || code == 403) && wwwAuthenticate.lowercase(Locale.ROOT).contains("adguard")) {
            return "AdGuard Home (login required)"
        }
        return null
    }

    fun classifyWebUiFingerprint(
        body: String,
        location: String,
        server: String,
    ): Pair<DiscoveryTarget, String>? {
        val hay = "${body.take(4096)} $location $server".lowercase(Locale.ROOT)
        return when {
            "adguard home" in hay -> DiscoveryTarget.ADGUARD to "AdGuard Home Web UI"
            "ruijie" in hay || "reyee" in hay || "eweb" in hay ->
                DiscoveryTarget.SWITCH to "Ruijie eWeb detected"
            listOf("huawei", "echolife", "optixstar", "hg82", "hg81", "hg80", "eg81", "eg82").any { it in hay } ->
                DiscoveryTarget.ONT to "Huawei ONT detected"
            "luci" in hay && "openwrt" in hay ->
                DiscoveryTarget.OPENWRT_WEB to "OpenWrt LuCI"
            else -> null
        }
    }
}
