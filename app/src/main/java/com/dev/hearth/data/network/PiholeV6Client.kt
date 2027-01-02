package com.dev.hearth.data.network

import com.dev.hearth.data.model.PiholeAuthResponse
import com.dev.hearth.data.model.PiholeStatsResponse
import com.dev.hearth.data.model.PiholeSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlin.math.roundToLong

class PiholeV6Client(
    private val connectionFactory: (URI) -> HttpURLConnection = LabHttp.defaultConnectionFactory,
) {
    private data class CachedSession(
        val baseUrl: String,
        val password: String,
        val sid: String,
        val csrf: String?,
    )

    private val sessionLock = Any()
    private val loginLock = Any()
    @Volatile
    private var cachedSession: CachedSession? = null
    @Volatile
    private var sessionGeneration: Long = 0L

    suspend fun fetchSummary(baseUrl: String, password: String): PiholeSummary =
        withContext(Dispatchers.IO) {
            val base = LabHttp.normalizeBaseUrl(baseUrl)
            val statsBody = authedRequest(base, password, "GET", "/api/stats/summary")
            val blockingBody = authedRequest(base, password, "GET", "/api/dns/blocking")
            parseSummary(statsBody, blockingBody)
        }

    suspend fun setBlocking(
        baseUrl: String,
        password: String,
        enabled: Boolean,
        timerSeconds: Int? = null,
    ): Pair<Boolean, Long?> = withContext(Dispatchers.IO) {
        val base = LabHttp.normalizeBaseUrl(baseUrl)
        val payload = buildJsonObject {
            put("blocking", enabled)
            if (!enabled && timerSeconds != null && timerSeconds > 0) {
                put("timer", timerSeconds)
            }
        }.toString()
        val body = authedRequest(base, password, "POST", "/api/dns/blocking", payload)
        parseBlockingState(body)
    }

    suspend fun updateGravity(baseUrl: String, password: String): String =
        withContext(Dispatchers.IO) {
            val base = LabHttp.normalizeBaseUrl(baseUrl)
            // Stream-tail gravity output so large blocklists (1M+ domains) never fail a small body cap.
            val tail = authedRequest(
                base = base,
                password = password,
                method = "POST",
                path = "/api/action/gravity",
                jsonBody = "{}",
                readTimeoutMs = 120_000,
                tailOnly = true,
            )
            tail.trim().takeLast(240).ifEmpty { "Gravity update completed." }
        }

    suspend fun flushLogs(baseUrl: String, password: String) =
        withContext(Dispatchers.IO) {
            val base = LabHttp.normalizeBaseUrl(baseUrl)
            authedRequest(
                base = base,
                password = password,
                method = "POST",
                path = "/api/action/flush/logs",
                jsonBody = "{}",
                readTimeoutMs = 30_000,
            )
        }

    // Pi-hole v6 keeps DNS cache in FTL RAM and exposes no separate flush-cache endpoint.
    suspend fun restartDns(baseUrl: String, password: String) =
        withContext(Dispatchers.IO) {
            val base = LabHttp.normalizeBaseUrl(baseUrl)
            authedRequest(
                base = base,
                password = password,
                method = "POST",
                path = "/api/action/restartdns",
                jsonBody = "{}",
                readTimeoutMs = 30_000,
            )
        }

    // Tests login and immediately deletes the temporary session so Pi-hole's session table does not fill up.
    suspend fun testConnection(baseUrl: String, password: String): String =
        withContext(Dispatchers.IO) {
            val base = LabHttp.normalizeBaseUrl(baseUrl)
            val session = authenticate(base, password)
            try {
                val stats = executeWithSession(base, session, "GET", "/api/stats/summary", null)
                val parsed = LabHttp.json.decodeFromString(PiholeStatsResponse.serializer(), stats)
                "Connected (total queries: ${parsed.queries.total})."
            } finally {
                if (session.sid.isNotEmpty()) {
                    deleteSession(base, session)
                }
            }
        }

    fun invalidateSessionSync(): Pair<String, String?>? = synchronized(sessionLock) {
        sessionGeneration += 1L
        val old = cachedSession
        cachedSession = null
        if (old != null && old.sid.isNotEmpty()) old.sid to old.csrf else null
    }

    suspend fun deleteRawSession(baseUrl: String, sid: String, csrf: String?) = withContext(Dispatchers.IO) {
        if (sid.isEmpty()) return@withContext
        runCatching {
            val base = LabHttp.normalizeBaseUrl(baseUrl)
            deleteSession(base, CachedSession("", "", sid, csrf))
        }
    }

    private fun getOrLoginSession(
        base: String,
        password: String,
        rejectedSid: String? = null,
    ): CachedSession {
        synchronized(sessionLock) {
            val cur = cachedSession
            if (cur != null && cur.baseUrl == base && cur.password == password && cur.sid != rejectedSid) {
                return cur
            }
        }
        // Serialize logins so concurrent 401s reuse the fresh session instead of leaking orphaned Pi-hole SIDs.
        synchronized(loginLock) {
            val genAtStart = synchronized(sessionLock) {
                val cur = cachedSession
                if (cur != null && cur.baseUrl == base && cur.password == password && cur.sid != rejectedSid) {
                    return cur
                }
                if (rejectedSid != null && cur?.sid == rejectedSid) {
                    cachedSession = null
                }
                sessionGeneration
            }
            val fresh = authenticate(base, password)
            val kept = synchronized(sessionLock) {
                if (sessionGeneration == genAtStart) {
                    cachedSession = fresh
                    true
                } else {
                    false
                }
            }
            if (!kept) {
                if (fresh.sid.isNotEmpty()) deleteSession(base, fresh)
                throw IOException("Pi-hole settings changed during login.")
            }
            return fresh
        }
    }

    private fun authedRequest(
        base: String,
        password: String,
        method: String,
        path: String,
        jsonBody: String? = null,
        readTimeoutMs: Int = 20_000,
        tailOnly: Boolean = false,
    ): String {
        val firstSession = getOrLoginSession(base, password)
        return try {
            executeWithSession(base, firstSession, method, path, jsonBody, readTimeoutMs, tailOnly)
        } catch (_: UnauthorizedException) {
            val retrySession = getOrLoginSession(base, password, rejectedSid = firstSession.sid)
            executeWithSession(base, retrySession, method, path, jsonBody, readTimeoutMs, tailOnly)
        }
    }

    private fun authenticate(base: String, password: String): CachedSession {
        val payload = buildJsonObject { put("password", password) }.toString()
        LabHttp.execute(
            url = "$base/api/auth",
            method = "POST",
            jsonBody = payload,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_BYTES, "Pi-hole auth")
            if (resp.code == 401 || resp.code == 403) {
                throw IOException("Pi-hole v6 login failed (HTTP ${resp.code}). Check App Password in Settings.")
            }
            if (!resp.isSuccessful) {
                throw IOException(extractError("Pi-hole auth", resp.code, body))
            }
            val parsed = LabHttp.json.decodeFromString(PiholeAuthResponse.serializer(), body)
            if (!parsed.session.valid) {
                if (parsed.session.totp) {
                    throw IOException("Pi-hole v6 requires 2FA (TOTP). Create an App Password in the Pi-hole Web UI.")
                }
                val hint = parsed.session.message?.takeIf { it.isNotBlank() } ?: "wrong password"
                throw IOException("Pi-hole v6 login rejected: $hint.")
            }
            return CachedSession(
                baseUrl = base,
                password = password,
                sid = parsed.session.sid.orEmpty(),
                csrf = parsed.session.csrf?.takeIf { it.isNotBlank() },
            )
        }
    }

    private fun executeWithSession(
        base: String,
        session: CachedSession,
        method: String,
        path: String,
        jsonBody: String?,
        readTimeoutMs: Int = 20_000,
        tailOnly: Boolean = false,
    ): String {
        val headers = mutableMapOf<String, String>()
        if (session.sid.isNotEmpty()) headers["X-FTL-SID"] = session.sid
        if (!session.csrf.isNullOrEmpty() && method != "GET") headers["X-FTL-CSRF"] = session.csrf
        LabHttp.execute(
            url = "$base$path",
            method = method,
            headers = headers,
            jsonBody = jsonBody,
            readTimeoutMs = readTimeoutMs,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = if (tailOnly && resp.isSuccessful) {
                resp.readTailString(keepBytes = 4096, label = "Pi-hole $path")
            } else {
                resp.readBoundedString(MAX_BYTES, "Pi-hole $path")
            }
            if (resp.code == 401) throw UnauthorizedException()
            if (!resp.isSuccessful) throw IOException(extractError("Pi-hole $path", resp.code, body))
            return body
        }
    }

    private fun deleteSession(base: String, session: CachedSession) {
        runCatching {
            val headers = buildMap {
                put("X-FTL-SID", session.sid)
                session.csrf?.let { put("X-FTL-CSRF", it) }
            }
            LabHttp.execute(
                url = "$base/api/auth",
                method = "DELETE",
                headers = headers,
                connectTimeoutMs = 4_000,
                readTimeoutMs = 4_000,
                connectionFactory = connectionFactory,
            ).use { it.readBoundedBytes(8 * 1024L, "Pi-hole logout") }
        }
    }

    private class UnauthorizedException : IOException("Pi-hole session expired")

    companion object {
        private const val MAX_BYTES = 512L * 1024L

        fun parseSummary(statsJson: String, blockingJson: String): PiholeSummary {
            val stats = LabHttp.json.decodeFromString(PiholeStatsResponse.serializer(), statsJson)
            val (enabled, timer) = parseBlockingState(blockingJson)
            val pct = stats.queries.percentBlocked.takeIf { it.isFinite() } ?: 0.0
            return PiholeSummary(
                blockingEnabled = enabled,
                timerSeconds = timer,
                totalQueries = stats.queries.total,
                blockedQueries = stats.queries.blocked,
                percentBlocked = pct.coerceIn(0.0, 100.0),
                activeClients = stats.clients.active,
                domainsBlocked = stats.gravity.domainsBeingBlocked,
            )
        }

        // Pi-hole v6 GET /api/dns/blocking returns string "enabled"/"disabled" (not boolean).
        fun parseBlockingState(blockingJson: String): Pair<Boolean, Long?> {
            val obj = LabHttp.json.parseToJsonElement(blockingJson).jsonObject
            val rawState = obj["blocking"]
            val enabled = when (rawState) {
                is JsonPrimitive -> {
                    val str = rawState.contentOrNull?.lowercase().orEmpty()
                    when (str) {
                        "enabled", "true" -> true
                        "disabled", "false" -> false
                        else -> throw IOException("Unrecognized Pi-hole blocking state: $str")
                    }
                }
                else -> throw IOException("Pi-hole blocking response missing blocking field.")
            }
            val timerSec = (obj["timer"] as? JsonPrimitive)?.doubleOrNull
                ?.takeIf { it.isFinite() && it > 0.0 }
                ?.roundToLong()
            return enabled to timerSec
        }

        fun extractError(label: String, code: Int, body: String): String {
            val parsed = runCatching {
                val obj = LabHttp.json.parseToJsonElement(body).jsonObject
                val errObj = obj["error"] as? JsonObject
                errObj?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: obj["message"]?.jsonPrimitive?.contentOrNull
            }.getOrNull().orEmpty().ifBlank { body.trim().take(140) }
            return if (parsed.isNotEmpty()) "$label (HTTP $code): $parsed" else "$label (HTTP $code)"
        }
    }
}
