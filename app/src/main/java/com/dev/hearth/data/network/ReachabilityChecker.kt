package com.dev.hearth.data.network

import com.dev.hearth.data.model.DeviceKind
import com.dev.hearth.data.model.DeviceReachability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.cancellation.CancellationException

object ReachabilityChecker {
    suspend fun check(
        kind: DeviceKind,
        rawUrl: String,
        timeoutMs: Int = 2_500,
    ): DeviceReachability = withContext(Dispatchers.IO) {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return@withContext DeviceReachability(
                kind = kind,
                url = "",
                configured = false,
                online = false,
                detail = "URL not set",
            )
        }
        val uri = runCatching { LabHttp.normalizeWebUrl(trimmed) }.getOrElse { err ->
            return@withContext DeviceReachability(
                kind = kind,
                url = trimmed,
                configured = true,
                online = false,
                detail = err.message ?: "Invalid URL",
            )
        }
        val host = uri.host
        val port = LabHttp.effectivePort(uri)
        val startNs = System.nanoTime()
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            DeviceReachability(
                kind = kind,
                url = trimmed,
                configured = true,
                online = true,
                latencyMs = elapsedMs,
                detail = "$host:$port",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DeviceReachability(
                kind = kind,
                url = trimmed,
                configured = true,
                online = false,
                detail = t.message?.take(80) ?: "Unreachable",
            )
        }
    }
}
