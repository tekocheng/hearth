package com.dev.hearth.data.network

import com.dev.hearth.data.model.CriticalityKind
import com.dev.hearth.data.model.DockerContainerDto
import com.dev.hearth.data.model.DockerContainerItem
import com.dev.hearth.data.model.DockerDiskSummary
import com.dev.hearth.data.model.DockerStackItem
import com.dev.hearth.data.model.PortainerEndpointDto
import com.dev.hearth.data.model.PortainerEndpointInfo
import com.dev.hearth.data.model.PortainerStackDto
import com.dev.hearth.data.model.PortainerStackFileDto
import com.dev.hearth.data.model.StackEnvDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

data class ImageRef(val repository: String, val tag: String)

enum class ContainerPowerAction(val path: String, val verb: String) {
    START("start", "starting"),
    STOP("stop", "stopping"),
    RESTART("restart", "restarting"),
}

class PortainerClient(
    private val connectionFactory: (URI) -> HttpURLConnection = LabHttp.defaultConnectionFactory,
) {
    private fun executePortainer(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        readTimeoutMs: Int = 20_000,
    ): LabHttpResponse = LabHttp.execute(
        url = url,
        method = method,
        headers = headers,
        jsonBody = jsonBody,
        readTimeoutMs = readTimeoutMs,
        connectionFactory = connectionFactory,
    )

    suspend fun fetchEndpoints(baseUrl: String, apiKey: String): List<PortainerEndpointInfo> =
        withContext(Dispatchers.IO) {
            val base = validateBaseAndKey(baseUrl, apiKey)
            executePortainer(
                url = "$base/api/endpoints",
                headers = authHeaders(apiKey),
            ).use { resp ->
                val body = resp.readBoundedString(MAX_JSON_BYTES, "Portainer endpoints")
                if (!resp.isSuccessful) throw httpError("Portainer endpoints", resp.code, body)
                LabHttp.json.decodeFromString(ListSerializer(PortainerEndpointDto.serializer()), body)
                    .map { PortainerEndpointInfo(id = it.id, name = it.name.ifBlank { "Endpoint ${it.id}" }) }
            }
        }

    suspend fun listContainers(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
    ): List<DockerContainerItem> = withContext(Dispatchers.IO) {
        val base = validateBaseAndKey(baseUrl, apiKey)
        val url = "$base/api/endpoints/$endpointId/docker/containers/json?all=1"
        executePortainer(url = url, headers = authHeaders(apiKey)).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Docker containers")
            if (!resp.isSuccessful) throw httpError("Docker containers", resp.code, body)
            val dtos = LabHttp.json.decodeFromString(ListSerializer(DockerContainerDto.serializer()), body)
            dtos.map { dto ->
                val cleanName = dto.names.firstOrNull()?.removePrefix("/").orEmpty()
                    .ifBlank { dto.id.take(12) }
                val project = dto.labels["com.docker.compose.project"].orEmpty()
                DockerContainerItem(
                    id = dto.id,
                    name = cleanName,
                    image = dto.image,
                    state = dto.state.ifBlank { "unknown" },
                    statusText = dto.status,
                    composeProject = project,
                    criticality = classifyCriticalContainer(cleanName, dto.image, project),
                    publicTcpPorts = dto.ports
                        .filter { it.type.equals("tcp", ignoreCase = true) }
                        .mapNotNull { it.publicPort?.takeIf { p -> p in 1..65535 } }
                        .distinct()
                        .sorted(),
                )
            }.sortedWith(compareByDescending<DockerContainerItem> { it.isRunning }.thenBy { it.name.lowercase(Locale.ROOT) })
        }
    }

    suspend fun listStacks(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
    ): List<DockerStackItem> = withContext(Dispatchers.IO) {
        val base = validateBaseAndKey(baseUrl, apiKey)
        executePortainer(url = "$base/api/stacks", headers = authHeaders(apiKey)).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Portainer stacks")
            if (!resp.isSuccessful) throw httpError("Portainer stacks", resp.code, body)
            LabHttp.json.decodeFromString(ListSerializer(PortainerStackDto.serializer()), body)
                .filter { it.endpointId == endpointId }
                .map { dto ->
                    DockerStackItem(
                        id = dto.id,
                        name = dto.name.ifBlank { "Stack ${dto.id}" },
                        endpointId = dto.endpointId,
                        statusCode = dto.status,
                        statusLabel = stackStatusLabel(dto.status),
                        envCount = dto.env.size,
                        criticality = classifyCriticalContainer(dto.name, "", dto.name),
                    )
                }
                .sortedWith(compareByDescending<DockerStackItem> { it.isActive }.thenBy { it.name.lowercase(Locale.ROOT) })
        }
    }

    suspend fun performStackAction(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
        stackId: Int,
        action: ContainerPowerAction,
    ) = withContext(Dispatchers.IO) {
        val base = validateBaseAndKey(baseUrl, apiKey)
        val path = when (action) {
            ContainerPowerAction.START -> "start"
            ContainerPowerAction.STOP -> "stop"
            ContainerPowerAction.RESTART -> throw IOException("Stacks do not support direct restart.")
        }
        executePortainer(
            url = "$base/api/stacks/$stackId/$path?endpointId=$endpointId",
            method = "POST",
            headers = authHeaders(apiKey),
            readTimeoutMs = 60_000,
        ).use { resp ->
            val body = resp.readBoundedString(64 * 1024L, "Portainer stack $path")
            if (!resp.isSuccessful) {
                throw httpError("Failed ${action.verb} stack", resp.code, body)
            }
        }
    }

    suspend fun updateStackWithPull(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
        stack: DockerStackItem,
        onProgress: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        if (stack.criticality.blocksSelfUpdate) {
            throw IOException("The Portainer stack cannot update itself. Update it via SSH.")
        }
        val base = validateBaseAndKey(baseUrl, apiKey)
        val headers = authHeaders(apiKey)

        onProgress("Fetching metadata & env for stack ${stack.name}...")
        val freshStack = executePortainer(
            url = "$base/api/stacks/${stack.id}",
            headers = headers,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Portainer stack detail")
            if (!resp.isSuccessful) throw httpError("Fetch stack detail", resp.code, body)
            LabHttp.json.decodeFromString(PortainerStackDto.serializer(), body)
        }

        onProgress("Fetching Compose file for stack ${stack.name}...")
        val stackFileContent = executePortainer(
            url = "$base/api/stacks/${stack.id}/file",
            headers = headers,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Portainer stack file")
            if (!resp.isSuccessful) {
                throw IOException("Compose file for stack ${stack.name} is unreadable (HTTP ${resp.code}). It may be Control: Limited or managed outside Portainer.")
            }
            LabHttp.json.decodeFromString(PortainerStackFileDto.serializer(), body).stackFileContent
        }
        if (stackFileContent.isBlank()) {
            throw IOException("Compose file for stack ${stack.name} is empty; update aborted to keep the stack intact.")
        }

        // Send the full env array back because Portainer PUT /api/stacks/{id} replaces env wholesale.
        val payload = buildStackUpdatePayload(stackFileContent, freshStack.env)
        onProgress("Pulling images & redeploying stack ${stack.name} (${freshStack.env.size} env vars preserved)...")
        executePortainer(
            url = "$base/api/stacks/${stack.id}?endpointId=$endpointId",
            method = "PUT",
            headers = headers,
            jsonBody = payload,
            readTimeoutMs = 180_000,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Portainer stack update")
            if (!resp.isSuccessful) throw httpError("Stack update failed", resp.code, body)
        }
        "Stack ${stack.name} updated (pullImage=true, prune=false)."
    }

    suspend fun performAction(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
        containerId: String,
        action: ContainerPowerAction,
    ) = withContext(Dispatchers.IO) {
        val base = validateBaseAndKey(baseUrl, apiKey)
        val encId = LabHttp.encodePathSegment(containerId)
        val url = "$base/api/endpoints/$endpointId/docker/containers/$encId/${action.path}"
        executePortainer(
            url = url,
            method = "POST",
            headers = authHeaders(apiKey),
            readTimeoutMs = 30_000,
        ).use { resp ->
            val body = resp.readBoundedString(64 * 1024L, "Docker ${action.path}")
            // Docker returns 304 when a container is already in the requested state.
            if (!resp.isSuccessful && resp.code != 304) {
                throw httpError("Failed ${action.verb} container", resp.code, body)
            }
        }
    }

    suspend fun fetchDiskUsage(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
    ): DockerDiskSummary = withContext(Dispatchers.IO) {
        val base = validateBaseAndKey(baseUrl, apiKey)
        executePortainer(
            url = "$base/api/endpoints/$endpointId/docker/system/df",
            headers = authHeaders(apiKey),
            readTimeoutMs = 30_000,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Docker system df")
            if (!resp.isSuccessful) throw httpError("Docker disk usage", resp.code, body)
            parseSystemDf(body)
        }
    }

    suspend fun pruneDanglingImages(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
    ): Pair<Int, Long> = withContext(Dispatchers.IO) {
        val base = validateBaseAndKey(baseUrl, apiKey)
        executePortainer(
            url = "$base/api/endpoints/$endpointId/docker/images/prune",
            method = "POST",
            headers = authHeaders(apiKey),
            readTimeoutMs = 60_000,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Docker image prune")
            if (!resp.isSuccessful) throw httpError("Image prune failed", resp.code, body)
            val obj = LabHttp.json.parseToJsonElement(body).jsonObject
            val deleted = (obj["ImagesDeleted"] as? JsonArray)?.size ?: 0
            val reclaimed = obj["SpaceReclaimed"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L
            deleted to reclaimed
        }
    }

    suspend fun fetchImageRepoDigests(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
        containerId: String,
    ): List<String> = withContext(Dispatchers.IO) {
        val base = validateBaseAndKey(baseUrl, apiKey)
        val headers = authHeaders(apiKey)
        val encCid = LabHttp.encodePathSegment(containerId)
        val imageId = executePortainer(
            url = "$base/api/endpoints/$endpointId/docker/containers/$encCid/json",
            headers = headers,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Docker inspect image")
            if (!resp.isSuccessful) throw httpError("Inspect container", resp.code, body)
            LabHttp.json.parseToJsonElement(body).jsonObject["Image"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: return@withContext emptyList()
        }
        val encImgId = LabHttp.encodePathSegment(imageId)
        executePortainer(
            url = "$base/api/endpoints/$endpointId/docker/images/$encImgId/json",
            headers = headers,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Docker image inspect")
            if (!resp.isSuccessful) throw httpError("Inspect image", resp.code, body)
            val arr = LabHttp.json.parseToJsonElement(body).jsonObject["RepoDigests"] as? JsonArray
                ?: return@withContext emptyList()
            arr.mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf { s -> s.isNotBlank() } }
        }
    }

    suspend fun fetchLogs(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
        containerId: String,
        tail: Int = 120,
    ): String = withContext(Dispatchers.IO) {
        val base = validateBaseAndKey(baseUrl, apiKey)
        val encId = LabHttp.encodePathSegment(containerId)
        val safeTail = tail.coerceIn(10, 500)
        val url = "$base/api/endpoints/$endpointId/docker/containers/$encId/logs?stdout=1&stderr=1&tail=$safeTail"
        executePortainer(
            url = url,
            headers = authHeaders(apiKey),
            readTimeoutMs = 20_000,
        ).use { resp ->
            val bytes = resp.readBoundedBytes(MAX_LOG_BYTES, "Docker logs")
            if (!resp.isSuccessful) {
                throw httpError("Docker logs", resp.code, bytes.toString(Charsets.UTF_8))
            }
            decodeDockerLogs(bytes)
        }
    }

    suspend fun recreateWithPull(
        baseUrl: String,
        apiKey: String,
        endpointId: Int,
        container: DockerContainerItem,
        onProgress: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        if (container.criticality.blocksSelfUpdate) {
            throw IOException("Portainer cannot recreate itself. Update it via SSH.")
        }
        val base = validateBaseAndKey(baseUrl, apiKey)
        val headers = authHeaders(apiKey)
        val imageRef = parseImageReference(container.image)
        val encOldId = LabHttp.encodePathSegment(container.id)

        onProgress("Inspecting container ${container.name}...")
        val inspectObj = LabHttp.execute(
            url = "$base/api/endpoints/$endpointId/docker/containers/$encOldId/json",
            headers = headers,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(MAX_JSON_BYTES, "Docker inspect")
            if (!resp.isSuccessful) throw httpError("Inspect container", resp.code, body)
            LabHttp.json.parseToJsonElement(body).jsonObject
        }
        val wasRunning = inspectObj["State"]?.jsonObject?.get("Running")?.jsonPrimitive?.contentOrNull
            ?.toBooleanStrictOrNull() ?: container.isRunning
        val origName = inspectObj["Name"]?.jsonPrimitive?.contentOrNull?.removePrefix("/")
            ?.takeIf { it.isNotBlank() } ?: container.name
        val createPayload = buildRecreatePayload(inspectObj)

        onProgress("Pulling image ${imageRef.repository}:${imageRef.tag}...")
        val pullUrl = "$base/api/endpoints/$endpointId/docker/images/create" +
            "?fromImage=${LabHttp.encodeQueryComponent(imageRef.repository)}" +
            "&tag=${LabHttp.encodeQueryComponent(imageRef.tag)}"
        LabHttp.execute(
            url = pullUrl,
            method = "POST",
            headers = headers,
            readTimeoutMs = 180_000,
            connectionFactory = connectionFactory,
        ).use { resp ->
            if (!resp.isSuccessful) {
                val body = resp.readBoundedString(MAX_JSON_BYTES, "Docker pull")
                throw httpError("Image pull failed", resp.code, body)
            }
            // Stream line-by-line so verbose layer progress (>4 MB) never aborts a valid pull.
            var pullError: String? = null
            resp.scanLines(MAX_PULL_STREAM_BYTES, "Docker pull") { line ->
                if (pullError == null) {
                    pullError = extractPullStreamError(line)
                }
            }
            pullError?.let { msg -> throw IOException("Image pull failed: $msg") }
        }

        // Rename old container before stopping so we can roll back cleanly if create/start fails.
        val backupName = "${origName}-hearth-old-${System.currentTimeMillis() / 1000L}"
        onProgress("Backing up old container as $backupName...")
        LabHttp.execute(
            url = "$base/api/endpoints/$endpointId/docker/containers/$encOldId/rename?name=${LabHttp.encodeQueryComponent(backupName)}",
            method = "POST",
            headers = headers,
            connectionFactory = connectionFactory,
        ).use { resp ->
            val body = resp.readBoundedString(64 * 1024L, "Docker rename")
            if (!resp.isSuccessful) throw httpError("Backup rename failed", resp.code, body)
        }

        var newContainerId: String? = null
        suspend fun runRollback(): String = withContext(NonCancellable) {
            val rollbackNotes = mutableListOf<String>()
            newContainerId?.let { badId ->
                runCatching {
                    val encBad = LabHttp.encodePathSegment(badId)
                    LabHttp.execute(
                        url = "$base/api/endpoints/$endpointId/docker/containers/$encBad?force=1",
                        method = "DELETE",
                        headers = headers,
                        connectionFactory = connectionFactory,
                    ).use { resp ->
                        resp.readBoundedBytes(32 * 1024L, "rollback delete")
                        if (!resp.isSuccessful && resp.code != 404) throw IOException("HTTP ${resp.code}")
                    }
                }.onFailure { rollbackNotes += "deleting new container failed (${it.message})" }
            }
            val renamedBack = runCatching {
                LabHttp.execute(
                    url = "$base/api/endpoints/$endpointId/docker/containers/$encOldId/rename?name=${LabHttp.encodeQueryComponent(origName)}",
                    method = "POST",
                    headers = headers,
                    connectionFactory = connectionFactory,
                ).use { resp ->
                    resp.readBoundedBytes(32 * 1024L, "rollback rename")
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                }
            }.onFailure { rollbackNotes += "rename restore failed (${it.message})" }.isSuccess

            if (wasRunning) {
                runCatching {
                    LabHttp.execute(
                        url = "$base/api/endpoints/$endpointId/docker/containers/$encOldId/start",
                        method = "POST",
                        headers = headers,
                        connectionFactory = connectionFactory,
                    ).use { resp ->
                        resp.readBoundedBytes(32 * 1024L, "rollback start")
                        if (!resp.isSuccessful && resp.code != 304) throw IOException("HTTP ${resp.code}")
                    }
                }.onFailure { rollbackNotes += "start restore failed (${it.message})" }
            }
            if (rollbackNotes.isEmpty()) {
                if (renamedBack) "Old container restored." else "Check old container status."
            } else {
                "Rollback notes: ${rollbackNotes.joinToString("; ")}."
            }
        }
        try {
            if (wasRunning) {
                onProgress("Stopping old container...")
                LabHttp.execute(
                    url = "$base/api/endpoints/$endpointId/docker/containers/$encOldId/stop",
                    method = "POST",
                    headers = headers,
                    readTimeoutMs = 35_000,
                    connectionFactory = connectionFactory,
                ).use { resp ->
                    val body = resp.readBoundedString(64 * 1024L, "Docker stop")
                    if (!resp.isSuccessful && resp.code != 304) {
                        throw httpError("Stopping old container failed", resp.code, body)
                    }
                }
            }

            onProgress("Creating new container $origName...")
            newContainerId = LabHttp.execute(
                url = "$base/api/endpoints/$endpointId/docker/containers/create?name=${LabHttp.encodeQueryComponent(origName)}",
                method = "POST",
                headers = headers,
                jsonBody = createPayload,
                readTimeoutMs = 30_000,
                connectionFactory = connectionFactory,
            ).use { resp ->
                val body = resp.readBoundedString(MAX_JSON_BYTES, "Docker create")
                if (!resp.isSuccessful) throw httpError("Creating new container failed", resp.code, body)
                LabHttp.json.parseToJsonElement(body).jsonObject["Id"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                    ?: throw IOException("Docker create response missing new container Id.")
            }

            if (wasRunning) {
                onProgress("Starting new container...")
                val encNewId = LabHttp.encodePathSegment(newContainerId)
                LabHttp.execute(
                    url = "$base/api/endpoints/$endpointId/docker/containers/$encNewId/start",
                    method = "POST",
                    headers = headers,
                    readTimeoutMs = 30_000,
                    connectionFactory = connectionFactory,
                ).use { resp ->
                    val body = resp.readBoundedString(64 * 1024L, "Docker start")
                    if (!resp.isSuccessful && resp.code != 304) {
                        throw httpError("Starting new container failed", resp.code, body)
                    }
                }
            }
        } catch (ce: CancellationException) {
            runRollback()
            throw ce
        } catch (err: Throwable) {
            val suffix = runRollback()
            throw IOException("${err.message} $suffix", err)
        }

        onProgress("Cleaning up old backup container...")
        val cleanupOk = runCatching {
            LabHttp.execute(
                url = "$base/api/endpoints/$endpointId/docker/containers/$encOldId",
                method = "DELETE",
                headers = headers,
                connectionFactory = connectionFactory,
            ).use { resp ->
                resp.readBoundedBytes(32 * 1024L, "cleanup delete")
                resp.isSuccessful
            }
        }.getOrDefault(false)

        return@withContext if (cleanupOk) {
            "Updated $origName (${imageRef.repository}:${imageRef.tag})."
        } else {
            "Updated $origName, but backup $backupName was not deleted. Remove it manually in Portainer once verified."
        }
    }

    private fun validateBaseAndKey(baseUrl: String, apiKey: String): String {
        val base = LabHttp.normalizeBaseUrl(baseUrl)
        if (apiKey.isBlank()) throw IOException("Portainer API Key not set in Settings.")
        return base
    }

    private fun authHeaders(apiKey: String): Map<String, String> =
        mapOf("X-API-Key" to apiKey.trim())

    private fun httpError(label: String, code: Int, body: String): IOException {
        val detail = runCatching {
            val obj = LabHttp.json.parseToJsonElement(body).jsonObject
            obj["message"]?.jsonPrimitive?.contentOrNull
                ?: obj["details"]?.jsonPrimitive?.contentOrNull
        }.getOrNull().orEmpty().ifBlank { body.trim().take(160) }
        return if (detail.isNotEmpty()) {
            IOException("$label (HTTP $code): $detail")
        } else {
            IOException("$label (HTTP $code)")
        }
    }

    companion object {
        private const val MAX_JSON_BYTES = 4L * 1024L * 1024L
        private const val MAX_LOG_BYTES = 1L * 1024L * 1024L
        private const val MAX_PULL_STREAM_BYTES = 64L * 1024L * 1024L

        private val CONFIG_KEYS = listOf(
            "Hostname", "Domainname", "User", "AttachStdin", "AttachStdout", "AttachStderr",
            "ExposedPorts", "Tty", "OpenStdin", "StdinOnce", "Env", "Cmd", "Healthcheck",
            "Image", "Volumes", "WorkingDir", "Entrypoint", "OnBuild", "Labels",
            "StopSignal", "StopTimeout", "Shell",
        )

        fun parseImageReference(rawImage: String): ImageRef {
            val clean = rawImage.trim()
            if (clean.isEmpty()) throw IOException("Container image name is empty.")
            if (clean.contains("@") || clean.startsWith("sha256:", ignoreCase = true)) {
                throw IOException("Image is pinned to a digest (@sha256). Update it manually in Compose.")
            }
            val lastSlash = clean.lastIndexOf('/')
            val lastColon = clean.lastIndexOf(':')
            return if (lastColon > lastSlash) {
                val repo = clean.substring(0, lastColon)
                val tag = clean.substring(lastColon + 1).ifBlank { "latest" }
                ImageRef(repo, tag)
            } else {
                ImageRef(clean, "latest")
            }
        }

        fun stackStatusLabel(status: Int): String = when (status) {
            1 -> "Active"
            2 -> "Inactive"
            3 -> "Deploying"
            4 -> "Error"
            else -> "Unknown"
        }

        fun buildStackUpdatePayload(
            stackFileContent: String,
            env: List<StackEnvDto>,
            pullImage: Boolean = true,
            prune: Boolean = false,
        ): String = buildJsonObject {
            put("stackFileContent", stackFileContent)
            put(
                "env",
                buildJsonArray {
                    for (entry in env) {
                        addJsonObject {
                            put("name", entry.name)
                            put("value", entry.value)
                        }
                    }
                },
            )
            put("pullImage", pullImage)
            put("prune", prune)
        }.toString()

        fun parseSystemDf(rawJson: String): DockerDiskSummary {
            val obj = LabHttp.json.parseToJsonElement(rawJson).jsonObject
            val images = (obj["Images"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val totalImages = images.size
            var unusedImages = 0
            var reclaimableBytes = 0L
            for (img in images) {
                val size = img["Size"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L
                val shared = img["SharedSize"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L
                val containers = img["Containers"]?.jsonPrimitive?.intOrNull ?: 0
                if (containers <= 0) {
                    unusedImages += 1
                    reclaimableBytes += (size - shared).coerceAtLeast(0L)
                }
            }
            return DockerDiskSummary(
                totalImages = totalImages,
                unusedImages = unusedImages,
                reclaimableBytes = reclaimableBytes,
            )
        }

        private val DNS_TOKEN_REGEX = Regex("""(^|[^a-z0-9])dns([^a-z0-9]|$)""")

        fun classifyCriticalContainer(
            name: String,
            image: String,
            composeProject: String = "",
        ): CriticalityKind {
            val hay = "${name.lowercase(Locale.ROOT)} ${image.lowercase(Locale.ROOT)} ${composeProject.lowercase(Locale.ROOT)}"
            return when {
                "portainer" in hay -> CriticalityKind.PORTAINER
                listOf("pihole", "pi-hole", "adguard", "dnscrypt", "unbound", "coredns", "dnsmasq").any { it in hay } ||
                    DNS_TOKEN_REGEX.containsMatchIn(composeProject.lowercase(Locale.ROOT)) ||
                    DNS_TOKEN_REGEX.containsMatchIn(name.lowercase(Locale.ROOT)) -> CriticalityKind.DNS
                listOf("traefik", "caddy", "nginx-proxy", "proxy-manager", "cloudflared").any { it in hay } -> CriticalityKind.PROXY
                listOf("tailscale", "wireguard", "wg-easy").any { it in hay } -> CriticalityKind.VPN
                else -> CriticalityKind.NONE
            }
        }

        fun extractPullStreamError(body: String): String? {
            if (body.isBlank()) return null
            for (line in body.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue
                val obj = runCatching { LabHttp.json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: continue
                val errMsg = obj["errorDetail"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: obj["error"]?.jsonPrimitive?.contentOrNull
                if (!errMsg.isNullOrBlank()) return errMsg
            }
            return null
        }

        fun buildRecreatePayload(inspectObj: JsonObject): String {
            val config = inspectObj["Config"]?.jsonObject
                ?: throw IOException("Docker inspect response missing Config object.")
            val hostConfig = inspectObj["HostConfig"]?.jsonObject
            val networkMode = hostConfig?.get("NetworkMode")?.jsonPrimitive?.contentOrNull.orEmpty()
            val utsMode = hostConfig?.get("UTSMode")?.jsonPrimitive?.contentOrNull.orEmpty()
            val isContainerNet = networkMode.startsWith("container:")
            val canAttachNetworks = networkMode != "host" && networkMode != "none" && !isContainerNet
            val networks = inspectObj["NetworkSettings"]?.jsonObject?.get("Networks")?.jsonObject

            val payload = buildJsonObject {
                for (key in CONFIG_KEYS) {
                    // Docker rejects hostname/domainname/exposed ports on container:<id> or host UTS recreate calls.
                    if (isContainerNet && (key == "Hostname" || key == "Domainname" || key == "ExposedPorts")) continue
                    if (utsMode == "host" && (key == "Hostname" || key == "Domainname")) continue
                    val value = config[key]
                    if (value != null && value !is JsonNull) {
                        put(key, value)
                    }
                }
                if (hostConfig != null) {
                    put("HostConfig", hostConfig)
                }
                if (canAttachNetworks && networks != null && networks.isNotEmpty()) {
                    val endpoints = buildEndpointsConfig(networks)
                    if (endpoints.isNotEmpty()) {
                        put(
                            "NetworkingConfig",
                            buildJsonObject {
                                put("EndpointsConfig", endpoints)
                            },
                        )
                    }
                }
            }
            return payload.toString()
        }

        private fun buildEndpointsConfig(networks: JsonObject): JsonObject = buildJsonObject {
            for ((netName, rawElem) in networks) {
                if (netName == "host" || netName == "none") continue
                val netObj = rawElem as? JsonObject ?: continue
                put(
                    netName,
                    buildJsonObject {
                        copyIfMeaningful(netObj, "IPAMConfig")
                        copyIfMeaningful(netObj, "Links")
                        copyIfMeaningful(netObj, "Aliases")
                        copyIfMeaningful(netObj, "DriverOpts")
                        copyIfMeaningful(netObj, "MacAddress")
                    },
                )
            }
        }

        private fun kotlinx.serialization.json.JsonObjectBuilder.copyIfMeaningful(
            source: JsonObject,
            key: String,
        ) {
            val value: JsonElement = source[key] ?: return
            if (value is JsonNull) return
            if (value is JsonObject && value.isEmpty()) return
            if (value is JsonArray && value.isEmpty()) return
            val strVal = (value as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
            if (strVal != null && strVal.isEmpty()) return
            put(key, value)
        }

        fun decodeDockerLogs(bytes: ByteArray): String {
            if (bytes.isEmpty()) return ""
            // Detect Docker multiplexed stdout/stderr framing: [stream 0..2][0][0][0][uint32 BE len].
            val looksMultiplexed = bytes.size >= 8 &&
                (bytes[0].toInt() in 0..2) &&
                bytes[1].toInt() == 0 &&
                bytes[2].toInt() == 0 &&
                bytes[3].toInt() == 0
            if (!looksMultiplexed) {
                return bytes.toString(Charsets.UTF_8)
            }
            val out = StringBuilder()
            var offset = 0
            while (offset + 8 <= bytes.size) {
                val streamType = bytes[offset].toInt() and 0xFF
                val z1 = bytes[offset + 1].toInt()
                val z2 = bytes[offset + 2].toInt()
                val z3 = bytes[offset + 3].toInt()
                if (streamType !in 0..2 || z1 != 0 || z2 != 0 || z3 != 0) {
                    return bytes.toString(Charsets.UTF_8)
                }
                val frameLen = ((bytes[offset + 4].toInt() and 0xFF) shl 24) or
                    ((bytes[offset + 5].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 6].toInt() and 0xFF) shl 8) or
                    (bytes[offset + 7].toInt() and 0xFF)
                offset += 8
                if (frameLen < 0 || frameLen > bytes.size - offset) {
                    return if (out.isEmpty()) {
                        bytes.toString(Charsets.UTF_8)
                    } else {
                        out.append(String(bytes, offset, bytes.size - offset, Charsets.UTF_8)).toString()
                    }
                }
                out.append(String(bytes, offset, frameLen, Charsets.UTF_8))
                offset += frameLen
            }
            return out.toString()
        }
    }
}
