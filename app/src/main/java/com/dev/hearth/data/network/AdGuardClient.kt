package com.dev.hearth.data.network

import com.dev.hearth.data.model.AdGuardStatsDto
import com.dev.hearth.data.model.AdGuardStatusDto
import com.dev.hearth.data.model.AdGuardSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64

class AdGuardClient(
    private val connectionFactory: (URI) -> HttpURLConnection = { uri ->
        (uri.toURL().openConnection() as? HttpURLConnection)
            ?: throw IOException("Unsupported connection type.")
    },
) {
    suspend fun fetchSummary(
        baseUrl: String,
        username: String,
        password: String,
    ): AdGuardSummary = withContext(Dispatchers.IO) {
        val base = LabHttp.normalizeBaseUrl(baseUrl)
        val headers = authHeaders(username, password)
        val statusBody = LabHttp.execute(
            url = "$base/control/status",
            headers = headers,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_BYTES, "AdGuard status")
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("AdGuard Home login rejected (HTTP ${resp.code}). Check username/password.")
            }
            if (!resp.isSuccessful) throw IOException("AdGuard status (HTTP ${resp.code}): ${body.take(120)}")
            body
        }
        val statsBody = LabHttp.execute(
            url = "$base/control/stats",
            headers = headers,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_BYTES, "AdGuard stats")
            if (!resp.isSuccessful) throw IOException("AdGuard stats (HTTP ${resp.code}): ${body.take(120)}")
            body
        }
        parseSummary(statusBody, statsBody)
    }

    suspend fun setProtection(
        baseUrl: String,
        username: String,
        password: String,
        enabled: Boolean,
        durationMs: Long? = null,
    ) = withContext(Dispatchers.IO) {
        val base = LabHttp.normalizeBaseUrl(baseUrl)
        val payload = buildJsonObject {
            put("enabled", enabled)
            if (!enabled && durationMs != null && durationMs > 0L) {
                put("duration", durationMs)
            }
        }.toString()
        LabHttp.execute(
            url = "$base/control/protection",
            method = "POST",
            headers = authHeaders(username, password),
            jsonBody = payload,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(64 * 1024L, "AdGuard protection")
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("AdGuard Home login rejected (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful) {
                throw IOException("Failed to update AdGuard protection (HTTP ${resp.code}): ${body.take(120)}")
            }
        }
    }

    suspend fun refreshFilters(
        baseUrl: String,
        username: String,
        password: String,
        whitelist: Boolean = false,
    ): Int? = withContext(Dispatchers.IO) {
        val base = LabHttp.normalizeBaseUrl(baseUrl)
        val payload = buildJsonObject { put("whitelist", whitelist) }.toString()
        LabHttp.execute(
            url = "$base/control/filtering/refresh",
            method = "POST",
            headers = authHeaders(username, password),
            jsonBody = payload,
            readTimeoutMs = 60_000,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(64 * 1024L, "AdGuard filtering refresh")
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("AdGuard Home login rejected (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful) {
                throw IOException("Failed to refresh AdGuard filters (HTTP ${resp.code}): ${body.take(120)}")
            }
            parseRefreshCount(body)
        }
    }

    suspend fun clearQueryLog(
        baseUrl: String,
        username: String,
        password: String,
    ) = postAction(
        baseUrl = baseUrl,
        username = username,
        password = password,
        path = "/control/querylog_clear",
        label = "clear AdGuard query log",
    )

    suspend fun resetStats(
        baseUrl: String,
        username: String,
        password: String,
    ) = postAction(
        baseUrl = baseUrl,
        username = username,
        password = password,
        path = "/control/stats_reset",
        label = "reset AdGuard stats",
    )

    suspend fun clearCache(
        baseUrl: String,
        username: String,
        password: String,
    ) = postAction(
        baseUrl = baseUrl,
        username = username,
        password = password,
        path = "/control/cache_clear",
        label = "clear AdGuard cache",
    )

    private suspend fun postAction(
        baseUrl: String,
        username: String,
        password: String,
        path: String,
        label: String,
    ) = withContext(Dispatchers.IO) {
        val base = LabHttp.normalizeBaseUrl(baseUrl)
        // AdGuard Home requires Content-Type: application/json and a JSON body on state-changing POST.
        LabHttp.execute(
            url = "$base$path",
            method = "POST",
            headers = authHeaders(username, password),
            jsonBody = "{}",
            readTimeoutMs = 30_000,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(64 * 1024L, "AdGuard $path")
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("AdGuard Home login rejected (HTTP ${resp.code}).")
            }
            if (!resp.isSuccessful) {
                throw IOException("Failed to $label (HTTP ${resp.code}): ${body.take(120)}")
            }
        }
    }

    private fun authHeaders(username: String, password: String): Map<String, String> {
        if (username.isBlank() && password.isBlank()) return emptyMap()
        val raw = "${username.trim()}:$password".toByteArray(Charsets.UTF_8)
        return mapOf("Authorization" to "Basic ${Base64.getEncoder().encodeToString(raw)}")
    }

    companion object {
        private const val MAX_BYTES = 1024L * 1024L

        fun parseRefreshCount(rawJson: String): Int? {
            if (!rawJson.trimStart().startsWith("{")) return null
            return runCatching {
                val obj = LabHttp.json.parseToJsonElement(rawJson).jsonObject
                obj["updated"]?.jsonPrimitive?.intOrNull
            }.getOrNull()
        }

        fun parseSummary(statusJson: String, statsJson: String): AdGuardSummary {
            val status = LabHttp.json.decodeFromString(AdGuardStatusDto.serializer(), statusJson)
            val stats = LabHttp.json.decodeFromString(AdGuardStatsDto.serializer(), statsJson)
            val total = stats.numDnsQueries.coerceAtLeast(0L)
            val blocked = (stats.numBlockedFiltering + stats.numReplacedSafebrowsing + stats.numReplacedParental)
                .coerceAtLeast(0L)
            val pct = if (total == 0L) 0.0 else (blocked.toDouble() * 100.0 / total.toDouble()).coerceIn(0.0, 100.0)
            val avgMs = (stats.avgProcessingTime * 1000.0).takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            return AdGuardSummary(
                version = status.version,
                running = status.running,
                protectionEnabled = status.protectionEnabled,
                disabledDurationMs = status.protectionDisabledDuration.coerceAtLeast(0L),
                totalQueries = total,
                blockedQueries = blocked,
                percentBlocked = pct,
                avgProcessingMs = avgMs,
            )
        }
    }
}
