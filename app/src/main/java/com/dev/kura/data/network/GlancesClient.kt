package com.dev.kura.data.network

import com.dev.kura.data.model.GlancesSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

class GlancesClient(
    private val connectionFactory: (URI) -> HttpURLConnection = { uri ->
        (uri.toURL().openConnection() as? HttpURLConnection)
            ?: throw IOException("Unsupported connection type.")
    },
) {
    suspend fun fetchSummary(baseUrl: String): GlancesSummary = withContext(Dispatchers.IO) {
        val base = LabHttp.normalizeBaseUrl(baseUrl)
        val (apiVersion, quicklookBody) = fetchQuicklookWithFallback(base)
        val (memBody, fsBody, sensorsBody) = coroutineScope {
            val memJob = async { fetchOptional(base, "/api/$apiVersion/mem") }
            val fsJob = async { fetchOptional(base, "/api/$apiVersion/fs") }
            val sensJob = async { fetchOptional(base, "/api/$apiVersion/sensors") }
            Triple(memJob.await(), fsJob.await(), sensJob.await())
        }
        parseSummary(apiVersion, quicklookBody, memBody, fsBody, sensorsBody)
    }

    private fun fetchQuicklookWithFallback(base: String): Pair<Int, String> {
        var lastErrorCode = 404
        for (version in SUPPORTED_API_VERSIONS) {
            LabHttp.execute(
                url = "$base/api/$version/quicklook",
                connectTimeoutMs = 5_000,
                readTimeoutMs = 8_000,
                connectionFactory = connectionFactory,
            ).use { resp ->
                val body = resp.readBoundedString(MAX_BYTES, "Glances v$version quicklook")
                if (resp.isSuccessful) return version to body
                if (resp.code != 404) throw IOException("Glances HTTP ${resp.code}")
                lastErrorCode = resp.code
            }
        }
        throw IOException("Glances quicklook not found (HTTP $lastErrorCode on API v5/v4/v3).")
    }

    private fun fetchOptional(base: String, path: String): String =
        LabHttp.runSuspendCatching {
            LabHttp.execute(
                url = "$base$path",
                connectTimeoutMs = 5_000,
                readTimeoutMs = 8_000,
                connectionFactory = connectionFactory,
            ).use { resp ->
                if (resp.isSuccessful) resp.readBoundedString(MAX_BYTES, "Glances $path") else ""
            }
        }.getOrDefault("")

    companion object {
        val SUPPORTED_API_VERSIONS = listOf(5, 4, 3)
        private const val MAX_BYTES = 512L * 1024L

        fun parseSummary(
            apiVersion: Int,
            quicklookJson: String,
            memJson: String,
            fsJson: String,
            sensorsJson: String,
        ): GlancesSummary {
            val ql = LabHttp.json.parseToJsonElement(quicklookJson).jsonObject
            val cpuPct = ql["cpu"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: 0.0
            val cpuCores = ql["cpu_log_core"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            val qlMemPct = ql["mem"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: 0.0

            val memObj = memJson.takeIf { it.isNotBlank() }?.let {
                runCatching { LabHttp.json.parseToJsonElement(it).jsonObject }.getOrNull()
            }
            val memUsed = memObj?.get("used")?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L
            val memTotal = memObj?.get("total")?.jsonPrimitive?.longOrNull
                ?: memObj?.get("size")?.jsonPrimitive?.longOrNull
                ?: 0L
            val memPct = memObj?.get("percent")?.jsonPrimitive?.doubleOrNull
                ?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
                ?: qlMemPct

            // Glances v5 wraps list plugins (fs, sensors) in {"data": [...]}; v3/v4 return a bare array.
            val fsArr = unwrapDataArray(fsJson)
            val pickedDisk = pickPrimaryFilesystem(fsArr)
            val rawMount = pickedDisk?.get("mnt_point")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "/" }
            val rawDevice = pickedDisk?.get("device_name")?.jsonPrimitive?.contentOrNull.orEmpty()
            val diskMount = formatDiskMountLabel(rawMount, rawDevice)
            val diskUsed = pickedDisk?.get("used")?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L
            val diskTotal = pickedDisk?.get("size")?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L
            val diskPct = pickedDisk?.get("percent")?.jsonPrimitive?.doubleOrNull
                ?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: 0.0

            val sensArr = unwrapDataArray(sensorsJson)
            val hottest = pickHottestTempSensor(sensArr)

            return GlancesSummary(
                apiVersion = apiVersion,
                cpuPercent = cpuPct,
                cpuCores = cpuCores,
                memPercent = memPct,
                memUsedBytes = memUsed,
                memTotalBytes = memTotal.coerceAtLeast(0L),
                diskPercent = diskPct,
                diskUsedBytes = diskUsed,
                diskTotalBytes = diskTotal,
                diskMount = diskMount,
                tempCelsius = hottest?.first,
                tempLabel = hottest?.second.orEmpty(),
            )
        }

        fun unwrapDataArray(rawJson: String): JsonArray? {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return null
            val elem = runCatching { LabHttp.json.parseToJsonElement(trimmed) }.getOrNull() ?: return null
            return when {
                elem is JsonArray -> elem
                elem is JsonObject -> elem["data"] as? JsonArray
                else -> null
            }
        }

        private fun formatDiskMountLabel(mntPoint: String, deviceName: String): String {
            // Inside Docker, host rootfs often surfaces as bind mounts like /etc/hostname or /etc/hosts.
            if (mntPoint.startsWith("/etc/") && deviceName.isNotBlank()) {
                return "(${deviceName.substringAfterLast('/')})"
            }
            return mntPoint
        }

        private fun pickPrimaryFilesystem(arr: JsonArray?): JsonObject? {
            if (arr == null || arr.isEmpty()) return null
            val objects = arr.mapNotNull { it as? JsonObject }
            objects.firstOrNull { it["mnt_point"]?.jsonPrimitive?.contentOrNull == "/" }?.let { return it }
            return objects.maxByOrNull { it["size"]?.jsonPrimitive?.longOrNull ?: 0L }
        }

        private fun pickHottestTempSensor(arr: JsonArray?): Pair<Double, String>? {
            if (arr == null || arr.isEmpty()) return null
            return arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val unit = obj["unit"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(Locale.ROOT)
                if (!unit.contains("c")) return@mapNotNull null
                val value = obj["value"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                if (!value.isFinite() || value <= 0.0 || value > 130.0) return@mapNotNull null
                val label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "Sensor" }
                value to label
            }.maxByOrNull { it.first }
        }
    }
}
