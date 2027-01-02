package com.dev.hearth.data.network

import com.dev.hearth.data.model.ImageUpdateInfo
import com.dev.hearth.data.model.ImageUpdateStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

data class RegistryTarget(
    val registryHost: String,
    val repository: String,
    val tag: String,
)

data class BearerChallenge(
    val realm: String,
    val service: String?,
    val scope: String?,
)

object RegistryUpdateChecker {
    private const val DOCKER_HUB_HOST = "registry-1.docker.io"
    private const val MANIFEST_ACCEPT =
        "application/vnd.oci.image.index.v1+json, " +
            "application/vnd.docker.distribution.manifest.list.v2+json, " +
            "application/vnd.oci.image.manifest.v1+json, " +
            "application/vnd.docker.distribution.manifest.v2+json"
    private const val MAX_TOKEN_BYTES = 64L * 1024L
    private val DIGEST_REGEX = Regex("""^sha256:[0-9a-f]{64}$""", RegexOption.IGNORE_CASE)
    private val PARAM_REGEX = Regex("""([a-zA-Z]+)="([^"]*)"""")

    suspend fun checkImageUpdate(
        imageName: String,
        localRepoDigests: List<String>,
        connectionFactory: (URI) -> HttpURLConnection = LabHttp.defaultConnectionFactory,
    ): ImageUpdateInfo = withContext(Dispatchers.IO) {
        val target = parseRegistryTarget(imageName)
            ?: return@withContext ImageUpdateInfo(
                status = ImageUpdateStatus.UNKNOWN,
                message = "Digest-pinned or invalid image name",
            )
        if (localRepoDigests.isEmpty()) {
            return@withContext ImageUpdateInfo(
                status = ImageUpdateStatus.UNKNOWN,
                message = "No local RepoDigest (locally built image?)",
            )
        }
        try {
            val remoteDigest = fetchRemoteDigest(target, connectionFactory)
            compareLocalAndRemote(localRepoDigests, remoteDigest)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            ImageUpdateInfo(
                status = ImageUpdateStatus.ERROR,
                message = err.message ?: "Failed to check registry",
            )
        }
    }

    private fun fetchRemoteDigest(
        target: RegistryTarget,
        connectionFactory: (URI) -> HttpURLConnection,
    ): String {
        val encRepo = target.repository.split('/').joinToString("/") { LabHttp.encodePathSegment(it) }
        val encTag = LabHttp.encodePathSegment(target.tag)
        val manifestUrl = "https://${target.registryHost}/v2/$encRepo/manifests/$encTag"
        val baseHeaders = mapOf("Accept" to MANIFEST_ACCEPT)

        val (retryUrl, wwwAuth) = LabHttp.execute(
            url = manifestUrl,
            method = "HEAD",
            headers = baseHeaders,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 12_000,
            connectionFactory = connectionFactory,
        ).use { resp ->
            if (resp.isSuccessful) {
                return extractValidDigest(resp.header("Docker-Content-Digest"))
            }
            if (resp.code == 429) throw IOException("Registry rate limit (HTTP 429)")
            if (resp.code != 401) throw IOException("Registry HTTP ${resp.code}")
            // Retry against finalUri so cross-origin redirects (e.g. lscr.io -> ghcr.io) keep Authorization.
            resp.finalUri.toString() to resp.header("WWW-Authenticate").orEmpty()
        }

        val challenge = parseBearerChallenge(wwwAuth)
            ?: throw IOException("Registry requires authentication")
        val token = fetchAnonymousBearerToken(challenge, connectionFactory)
        LabHttp.execute(
            url = retryUrl,
            method = "HEAD",
            headers = baseHeaders + ("Authorization" to "Bearer $token"),
            connectTimeoutMs = 8_000,
            readTimeoutMs = 12_000,
            connectionFactory = connectionFactory,
        ).use { authed ->
            if (authed.code == 429) throw IOException("Registry rate limit (HTTP 429)")
            if (authed.code == 401 || authed.code == 403) {
                throw IOException("Private image or registry credentials required")
            }
            if (!authed.isSuccessful) throw IOException("Registry HTTP ${authed.code}")
            return extractValidDigest(authed.header("Docker-Content-Digest"))
        }
    }

    private fun fetchAnonymousBearerToken(
        challenge: BearerChallenge,
        connectionFactory: (URI) -> HttpURLConnection,
    ): String {
        val queryParts = buildList {
            if (!challenge.service.isNullOrBlank()) {
                add("service=${LabHttp.encodeQueryComponent(challenge.service)}")
            }
            if (!challenge.scope.isNullOrBlank()) {
                add("scope=${LabHttp.encodeQueryComponent(challenge.scope)}")
            }
        }
        val sep = if ('?' in challenge.realm) '&' else '?'
        val tokenUrl = if (queryParts.isEmpty()) challenge.realm else "${challenge.realm}$sep${queryParts.joinToString("&")}"
        // Never send Portainer API keys or local secrets to external registry token endpoints.
        LabHttp.execute(
            url = tokenUrl,
            connectTimeoutMs = 8_000,
            readTimeoutMs = 12_000,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_TOKEN_BYTES, "registry token")
            if (!resp.isSuccessful) throw IOException("Registry token HTTP ${resp.code}")
            val obj = LabHttp.json.parseToJsonElement(body).jsonObject
            return obj["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: obj["access_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: throw IOException("Empty registry token")
        }
    }

    private fun extractValidDigest(rawHeader: String?): String {
        val clean = rawHeader?.trim().orEmpty()
        if (!DIGEST_REGEX.matches(clean)) {
            throw IOException("Invalid Docker-Content-Digest header")
        }
        return clean.lowercase(Locale.ROOT)
    }

    fun parseRegistryTarget(rawImage: String): RegistryTarget? {
        val clean = rawImage.trim()
        if (clean.isEmpty() || clean.contains('@') || clean.startsWith("sha256:", ignoreCase = true)) {
            return null
        }
        val lastSlash = clean.lastIndexOf('/')
        val lastColon = clean.lastIndexOf(':')
        val (namePart, tag) = if (lastColon > lastSlash) {
            clean.substring(0, lastColon) to clean.substring(lastColon + 1).ifBlank { "latest" }
        } else {
            clean to "latest"
        }

        val slashIdx = namePart.indexOf('/')
        val rawHost: String
        val rawRepo: String
        if (slashIdx > 0) {
            val first = namePart.substring(0, slashIdx)
            val isHost = '.' in first || ':' in first || first == "localhost"
            if (isHost) {
                rawHost = first.lowercase(Locale.ROOT)
                rawRepo = namePart.substring(slashIdx + 1)
            } else {
                rawHost = DOCKER_HUB_HOST
                rawRepo = namePart
            }
        } else {
            rawHost = DOCKER_HUB_HOST
            rawRepo = "library/$namePart"
        }
        if (rawRepo.isBlank()) return null
        val normalizedHost = if (rawHost == "docker.io" || rawHost == "index.docker.io") {
            DOCKER_HUB_HOST
        } else {
            rawHost
        }
        val normalizedRepo = if (normalizedHost == DOCKER_HUB_HOST && '/' !in rawRepo) {
            "library/$rawRepo"
        } else {
            rawRepo
        }
        return RegistryTarget(normalizedHost, normalizedRepo, tag)
    }

    fun parseBearerChallenge(rawHeader: String): BearerChallenge? {
        val trimmed = rawHeader.trim()
        if (!trimmed.startsWith("Bearer ", ignoreCase = true)) return null
        val params = PARAM_REGEX.findAll(trimmed)
            .associate { it.groupValues[1].lowercase(Locale.ROOT) to it.groupValues[2] }
        val realm = params["realm"]?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return null
        return BearerChallenge(
            realm = realm,
            service = params["service"],
            scope = params["scope"],
        )
    }

    fun compareLocalAndRemote(
        localRepoDigests: List<String>,
        remoteDigest: String,
    ): ImageUpdateInfo {
        val normalizedRemote = remoteDigest.trim().lowercase(Locale.ROOT)
        val localDigests = localRepoDigests.mapNotNull { entry ->
            entry.substringAfter('@', missingDelimiterValue = "")
                .trim()
                .lowercase(Locale.ROOT)
                .takeIf { DIGEST_REGEX.matches(it) }
        }
        if (localDigests.isEmpty()) {
            return ImageUpdateInfo(
                status = ImageUpdateStatus.UNKNOWN,
                remoteDigest = normalizedRemote,
                message = "Unrecognized local RepoDigest format",
            )
        }
        return if (normalizedRemote in localDigests) {
            ImageUpdateInfo(
                status = ImageUpdateStatus.UP_TO_DATE,
                localDigest = localDigests.first(),
                remoteDigest = normalizedRemote,
                message = "Up to date",
            )
        } else {
            ImageUpdateInfo(
                status = ImageUpdateStatus.UPDATE_AVAILABLE,
                localDigest = localDigests.first(),
                remoteDigest = normalizedRemote,
                message = "Update available",
            )
        }
    }
}
