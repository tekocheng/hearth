package com.dev.hearth.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

object GitHubAccessGate {
    // Public numeric GitHub ID from the owner's noreply commit email (immutable across username renames).
    const val ALLOWED_GITHUB_USER_ID: Long = 48650357L
    private const val GITHUB_USER_URL = "https://api.github.com/user"
    private const val MAX_BYTES = 128L * 1024L

    suspend fun verifyToken(
        rawToken: String,
        expectedUserId: Long = ALLOWED_GITHUB_USER_ID,
        connectionFactory: (URI) -> HttpURLConnection = { uri ->
            (uri.toURL().openConnection() as? HttpURLConnection)
                ?: throw IOException("Unsupported connection type.")
        },
    ): String = withContext(Dispatchers.IO) {
        val token = rawToken.trim()
        if (token.isEmpty() || token.any { it.isWhitespace() }) {
            throw IOException("Enter a valid GitHub token without spaces.")
        }
        LabHttp.execute(
            url = GITHUB_USER_URL,
            method = "GET",
            headers = mapOf(
                "Authorization" to "Bearer $token",
                "Accept" to "application/vnd.github+json",
                "User-Agent" to "Hearth-Android",
            ),
            // Disable redirects so the Bearer header is never forwarded to another endpoint.
            followRedirects = false,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_BYTES, "GitHub API")
            when (resp.code) {
                in 200..299 -> parseAndCheckOwner(body, expectedUserId)
                401 -> throw IOException("Token rejected by GitHub (HTTP 401).")
                403, 429 -> throw IOException("GitHub denied access or rate-limited this request (HTTP ${resp.code}).")
                else -> throw IOException("GitHub verification failed (HTTP ${resp.code}).")
            }
        }
    }

    internal fun parseAndCheckOwner(
        body: String,
        expectedUserId: Long = ALLOWED_GITHUB_USER_ID,
    ): String {
        val obj = runCatching { LabHttp.json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: throw IOException("Unexpected response from GitHub API.")
        val id = obj["id"]?.jsonPrimitive?.longOrNull
            ?: throw IOException("GitHub response missing user ID.")
        val login = obj["login"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id != expectedUserId) {
            val who = if (login.isNotBlank()) "@$login" else "ID $id"
            throw IOException("Access denied: token belongs to $who, not the owner account.")
        }
        return login.ifBlank { "owner" }
    }
}
