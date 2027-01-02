package com.dev.hearth.data.network

import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.cancellation.CancellationException

data class LabHttpResponse(
    val code: Int,
    val finalUri: URI,
    private val headers: Map<String, List<String>>,
    private val bodyStream: InputStream?,
    private val connection: HttpURLConnection,
) : Closeable {
    val isSuccessful: Boolean get() = code in 200..299

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    fun readBoundedString(maxBytes: Long, label: String): String {
        val inp = bodyStream ?: return ""
        return LabHttp.readBytesWithLimit(inp, maxBytes, label).toString(Charsets.UTF_8)
    }

    fun readBoundedBytes(maxBytes: Long, label: String): ByteArray {
        val inp = bodyStream ?: return ByteArray(0)
        return LabHttp.readBytesWithLimit(inp, maxBytes, label)
    }

    fun readTailString(keepBytes: Int = 4096, maxTotalBytes: Long = 32L * 1024L * 1024L, label: String): String {
        val inp = bodyStream ?: return ""
        return LabHttp.readTailBytes(inp, keepBytes, maxTotalBytes, label).toString(Charsets.UTF_8)
    }

    fun scanLines(maxTotalBytes: Long, label: String, onLine: (String) -> Unit) {
        val inp = bodyStream ?: return
        LabHttp.scanStreamLines(inp, maxTotalBytes, label, onLine)
    }

    override fun close() {
        runCatching { bodyStream?.close() }
        runCatching { connection.disconnect() }
    }
}

object LabHttp {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private const val MAX_REDIRECTS = 5
    private val SENSITIVE_HEADERS = setOf(
        "authorization",
        "proxy-authorization",
        "x-api-key",
        "x-ftl-sid",
        "x-ftl-csrf",
        "cookie",
    )

    fun effectivePort(uri: URI): Int = when {
        uri.port != -1 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }

    fun isPrivateOrLocalHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase(Locale.ROOT).removeSurrounding("[", "]")
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1") return true
        // Check IPv6 before dotless hostnames so public IPv6 literals never bypass the plaintext-HTTP guard.
        if (host.contains(':')) {
            val addr = host.substringBefore('%')
            if (addr == "::1") return true
            if (addr.startsWith("::ffff:")) {
                return parseIpv4(addr.removePrefix("::ffff:"))?.let(::isPrivateIpv4) == true
            }
            val first = addr.substringBefore(':')
            if (first.length != 4 || !first.all { it in '0'..'9' || it in 'a'..'f' }) return false
            val value = first.toInt(16)
            return (value and 0xFE00) == 0xFC00 || (value and 0xFFC0) == 0xFE80
        }
        if (!host.contains('.')) {
            return host.toLongOrNull() == null && !host.startsWith("0x")
        }
        if (host.endsWith(".lan") || host.endsWith(".local") || host.endsWith(".home.arpa") || host.endsWith(".ts.net")) {
            return true
        }
        return parseIpv4(host)?.let(::isPrivateIpv4) == true
    }

    private fun isPrivateIpv4(ipv4: IntArray): Boolean {
        val (a, b) = ipv4
        return a == 10 ||
            a == 127 ||
            (a == 192 && b == 168) ||
            (a == 172 && b in 16..31) ||
            (a == 169 && b == 254) ||
            (a == 100 && b in 64..127)
    }

    private fun parseIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val nums = IntArray(4)
        for (i in 0..3) {
            val n = parts[i].toIntOrNull() ?: return null
            if (n !in 0..255) return null
            nums[i] = n
        }
        return nums
    }

    fun parseApiUri(raw: String): URI {
        val clean = raw.trim()
        val uri = runCatching { URI(clean) }.getOrNull()
            ?: throw IOException("Invalid URL.")
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme != "https" && scheme != "http") {
            throw IOException("Only http:// or https:// URLs are supported.")
        }
        val host = uri.host.orEmpty()
        if (host.isBlank()) throw IOException("URL host cannot be empty.")
        if (!uri.rawUserInfo.isNullOrEmpty()) {
            throw IOException("Do not embed username/password in the URL.")
        }
        // Refuse plaintext HTTP to public hosts so API keys and router passwords never leave LAN/Tailscale unencrypted.
        if (scheme == "http" && !isPrivateOrLocalHost(host)) {
            throw IOException("Plain HTTP is only allowed for LAN IPs, .lan/.home.arpa, or Tailscale. Use HTTPS for public hosts.")
        }
        return uri
    }

    fun normalizeBaseUrl(raw: String): String {
        val uri = parseApiUri(raw)
        val scheme = uri.scheme.lowercase(Locale.ROOT)
        val path = uri.rawPath.orEmpty().trimEnd('/')
        return "$scheme://${uri.rawAuthority}$path"
    }

    fun normalizeWebUrl(raw: String): URI {
        val clean = raw.trim()
        val uri = runCatching { URI(clean) }.getOrNull()
            ?: throw IOException("Invalid URL.")
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        if ((scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) {
            throw IOException("Web UI URL must start with http:// or https://.")
        }
        return uri
    }

    fun normalizeUbusUrl(raw: String): String {
        val base = normalizeBaseUrl(raw)
        return if (base.endsWith("/ubus")) base else "$base/ubus"
    }

    fun shouldStripAuthOnRedirect(from: URI, to: URI): Boolean =
        !to.scheme.equals(from.scheme, ignoreCase = true) ||
            !to.host.equals(from.host, ignoreCase = true) ||
            effectivePort(to) != effectivePort(from)

    fun resolveRedirectUri(baseUri: URI, location: String): URI {
        val cleanLoc = location.trim()
        if (cleanLoc.isEmpty()) throw IOException("Redirect missing Location header.")
        val resolved = runCatching { baseUri.resolve(cleanLoc) }.getOrNull()
            ?: throw IOException("Invalid redirect Location header.")
        return parseApiUri(resolved.toString())
    }

    fun encodeQueryComponent(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    fun encodePathSegment(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20").replace("%7E", "~")

    val defaultConnectionFactory: (URI) -> HttpURLConnection = { uri ->
        (uri.toURL().openConnection() as? HttpURLConnection)
            ?: throw IOException("Unsupported connection type.")
    }

    fun execute(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        jsonBody: String? = null,
        connectTimeoutMs: Int = 8_000,
        readTimeoutMs: Int = 20_000,
        followRedirects: Boolean = true,
        connectionFactory: (URI) -> HttpURLConnection = defaultConnectionFactory,
    ): LabHttpResponse {
        var currentUri = parseApiUri(url)
        var currentMethod = method.uppercase(Locale.ROOT)
        var currentBody = jsonBody
        var currentHeaders = headers.toMutableMap()

        var hops = 0
        while (true) {
            val conn = connectionFactory(currentUri)
            conn.instanceFollowRedirects = false
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.requestMethod = currentMethod
            conn.useCaches = false
            val code = try {
                currentHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                val bodyBytes = currentBody?.toByteArray(Charsets.UTF_8)
                if (bodyBytes != null && currentMethod != "GET" && currentMethod != "HEAD") {
                    conn.doOutput = true
                    if (currentHeaders.keys.none { it.equals("Content-Type", ignoreCase = true) }) {
                        // Send bare application/json; strict Go handlers (e.g. AdGuard Home) reject "; charset=utf-8" with HTTP 415.
                        conn.setRequestProperty("Content-Type", "application/json")
                    }
                    conn.setFixedLengthStreamingMode(bodyBytes.size)
                    conn.outputStream.use { it.write(bodyBytes) }
                }
                conn.responseCode
            } catch (ssl: SSLHandshakeException) {
                runCatching { conn.disconnect() }
                throw IOException("Untrusted TLS certificate (likely self-signed). Use private LAN HTTP or install the CA on Android.", ssl)
            } catch (ssl: SSLPeerUnverifiedException) {
                runCatching { conn.disconnect() }
                throw IOException("TLS certificate hostname mismatch.", ssl)
            } catch (t: Throwable) {
                runCatching { conn.disconnect() }
                throw t
            }

            if (followRedirects && code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location").orEmpty()
                runCatching { conn.disconnect() }
                hops += 1
                if (hops > MAX_REDIRECTS) throw IOException("Too many redirects (>$MAX_REDIRECTS).")
                val nextUri = resolveRedirectUri(currentUri, loc)
                if (shouldStripAuthOnRedirect(currentUri, nextUri)) {
                    currentHeaders = currentHeaders.filterKeys {
                        it.lowercase(Locale.ROOT) !in SENSITIVE_HEADERS
                    }.toMutableMap()
                }
                if (code == 303 || ((code == 301 || code == 302) && currentMethod == "POST")) {
                    currentMethod = "GET"
                    currentBody = null
                    currentHeaders = currentHeaders.filterKeys {
                        !it.equals("Content-Type", ignoreCase = true)
                    }.toMutableMap()
                }
                currentUri = nextUri
                continue
            }

            val stream = if (code in 200..299) {
                runCatching { conn.inputStream }.getOrNull()
            } else {
                conn.errorStream
            }
            val headerMap = conn.headerFields.filterKeys { it != null }.mapKeys { it.key!! }
            return LabHttpResponse(
                code = code,
                finalUri = currentUri,
                headers = headerMap,
                bodyStream = stream,
                connection = conn,
            )
        }
    }

    fun readTailBytes(
        input: InputStream,
        keepBytes: Int,
        maxTotalBytes: Long,
        label: String,
    ): ByteArray {
        val ring = ByteArray(keepBytes.coerceAtLeast(1))
        var writePos = 0
        var stored = 0
        var total = 0L
        val buf = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buf)
            if (read == -1) break
            if (read == 0) continue
            total += read
            if (total > maxTotalBytes) {
                throw IOException("$label exceeded size limit ($maxTotalBytes bytes).")
            }
            for (i in 0 until read) {
                ring[writePos] = buf[i]
                writePos = (writePos + 1) % ring.size
                if (stored < ring.size) stored += 1
            }
        }
        val out = ByteArray(stored)
        val start = if (stored == ring.size) writePos else 0
        for (i in 0 until stored) {
            out[i] = ring[(start + i) % ring.size]
        }
        return out
    }

    fun readBytesWithLimit(input: InputStream, maxBytes: Long, label: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read == -1) break
            if (read == 0) continue
            total += read
            if (total > maxBytes) {
                throw IOException("$label exceeded size limit ($maxBytes bytes).")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun scanStreamLines(
        input: InputStream,
        maxTotalBytes: Long,
        label: String,
        onLine: (String) -> Unit,
    ) {
        var total = 0L
        val counting = object : InputStream() {
            override fun read(): Int {
                val b = input.read()
                if (b >= 0) {
                    total += 1L
                    if (total > maxTotalBytes) {
                        throw IOException("$label exceeded size limit ($maxTotalBytes bytes).")
                    }
                }
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = input.read(b, off, len)
                if (n > 0) {
                    total += n
                    if (total > maxTotalBytes) {
                        throw IOException("$label exceeded size limit ($maxTotalBytes bytes).")
                    }
                }
                return n
            }
        }
        BufferedReader(InputStreamReader(counting, Charsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                onLine(line)
            }
        }
    }

    inline fun <T> runSuspendCatching(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
}
