package com.dev.hearth.data.network

import com.dev.hearth.data.model.DeviceEndpointConfig
import com.dev.hearth.data.model.HearthSecrets
import com.dev.hearth.data.model.SshAuthMode
import com.dev.hearth.data.model.SshKnownHost
import com.dev.hearth.data.model.SshProfile
import com.dev.hearth.data.model.TerminalStyle
import com.dev.hearth.data.model.TerminalStyledRun
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelShell
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import kotlin.coroutines.cancellation.CancellationException
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

data class SshTarget(
    val user: String,
    val host: String,
    val port: Int,
) {
    val hostPortKey: String get() = "$host:$port"
    val display: String get() = if (port == 22) "$user@$host" else "$user@$host:$port"
}

data class SshCredentials(
    val authMode: SshAuthMode,
    val password: String,
    val privateKey: String,
    val passphrase: String,
)

sealed interface SshHostKeyCheck {
    data class Unknown(val serverKey: SshKnownHost) : SshHostKeyCheck
    data class Mismatch(val serverKey: SshKnownHost, val expectedKey: SshKnownHost) : SshHostKeyCheck
}

class HostKeyTrustRequiredException(
    val check: SshHostKeyCheck,
    message: String,
) : IOException(message)

class SshLiveSession(
    private val session: Session,
    private val channel: ChannelShell,
    private val input: InputStream,
    private val output: OutputStream,
    val target: SshTarget,
) : Closeable {
    private val closed = AtomicBoolean(false)
    @Volatile
    private var readerThread: Thread? = null

    val isConnected: Boolean
        get() = !closed.get() && session.isConnected && channel.isConnected

    fun startReading(onChunk: (String) -> Unit, onClosed: (Throwable?) -> Unit) {
        val t = Thread {
            // Decode UTF-8 with InputStreamReader so multi-byte glyphs split across read chunks do not corrupt.
            val reader = InputStreamReader(input, Charsets.UTF_8)
            val buf = CharArray(4096)
            var failure: Throwable? = null
            try {
                while (!closed.get()) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        onChunk(String(buf, 0, n))
                    }
                }
            } catch (err: Throwable) {
                if (!closed.get()) failure = err
            } finally {
                val wasClosed = closed.getAndSet(true)
                runCatching { channel.disconnect() }
                runCatching { session.disconnect() }
                if (!wasClosed || failure != null) {
                    onClosed(failure)
                }
            }
        }
        t.name = "hearth-ssh-reader"
        t.isDaemon = true
        readerThread = t
        t.start()
    }

    fun send(text: String) {
        sendBytes(text.toByteArray(Charsets.UTF_8))
    }

    fun sendBytes(bytes: ByteArray) {
        if (!isConnected) throw IOException("SSH session is disconnected.")
        synchronized(output) {
            output.write(bytes)
            output.flush()
        }
    }

    override fun close() {
        if (closed.getAndSet(true)) return
        runCatching { output.close() }
        runCatching { input.close() }
        runCatching { channel.disconnect() }
        runCatching { session.disconnect() }
        readerThread?.interrupt()
    }
}

class ArmbianSshClient {
    suspend fun testConnection(
        target: SshTarget,
        credentials: SshCredentials,
        knownHost: SshKnownHost?,
    ): String = withContext(Dispatchers.IO) {
        val session = connectAuthenticatedSession(target, credentials, knownHost, readTimeoutMs = CONNECT_TIMEOUT_MS)
        var channel: ChannelExec? = null
        try {
            channel = session.openChannel("exec") as ChannelExec
            channel.setCommand("echo HEARTH_SSH_OK && uname -srm")
            val inp = channel.inputStream
            channel.connect(CONNECT_TIMEOUT_MS)
            val raw = LabHttp.readBytesWithLimit(inp, 16 * 1024L, "SSH test").toString(Charsets.UTF_8)
            val info = raw.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "HEARTH_SSH_OK" }
                .joinToString(" ")
                .ifBlank { "authentication succeeded" }
            if (!raw.contains("HEARTH_SSH_OK")) {
                throw IOException("Unexpected SSH response: ${raw.trim().take(120)}")
            }
            "Connected to ${target.display} ($info)."
        } finally {
            runCatching { channel?.disconnect() }
            runCatching { session.disconnect() }
        }
    }

    suspend fun rebootHost(
        target: SshTarget,
        credentials: SshCredentials,
        knownHost: SshKnownHost?,
    ): String = withContext(Dispatchers.IO) {
        val session = connectAuthenticatedSession(target, credentials, knownHost, readTimeoutMs = CONNECT_TIMEOUT_MS)
        var channel: ChannelExec? = null
        val outBuf = ByteArrayOutputStream()
        val errBuf = ByteArrayOutputStream()
        try {
            channel = session.openChannel("exec") as ChannelExec
            // Select command by UID so non-root sudo reboot is not poisoned by prior systemctl polkit stderr.
            channel.setCommand("""if [ "$(id -u)" -eq 0 ]; then systemctl reboot 2>/dev/null || reboot; else sudo -n reboot; fi""")
            channel.setOutputStream(outBuf)
            channel.setErrStream(errBuf)
            channel.connect(CONNECT_TIMEOUT_MS)
            val deadline = System.nanoTime() + 3_000_000_000L
            while (!channel.isClosed && System.nanoTime() < deadline) {
                delay(100L)
            }
            val exitStatus = if (channel.isClosed) channel.exitStatus else 0
            val errText = errBuf.toString(Charsets.UTF_8.name()).trim()
            val outText = outBuf.toString(Charsets.UTF_8.name()).trim()
            // Exit status -1 can happen if sshd drops immediately during reboot; fail only on real nonzero exit or stderr.
            if (exitStatus > 0) {
                val detail = errText.ifBlank { outText }.take(180)
                throw IOException(
                    if (detail.isNotEmpty()) "Armbian reboot failed (exit $exitStatus): $detail"
                    else "Armbian reboot failed (exit $exitStatus).",
                )
            }
            if (exitStatus == -1 && errText.isNotEmpty()) {
                throw IOException("Armbian reboot failed: ${errText.take(180)}")
            }
            "Armbian reboot command sent to ${target.display}. Wait 30-60s, then refresh."
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            throw mapSshException(err, target)
        } finally {
            runCatching { channel?.disconnect() }
            runCatching { session.disconnect() }
        }
    }

    suspend fun openInteractiveSession(
        target: SshTarget,
        credentials: SshCredentials,
        knownHost: SshKnownHost?,
        initialCommand: String? = null,
    ): SshLiveSession = withContext(Dispatchers.IO) {
        val session = connectAuthenticatedSession(target, credentials, knownHost)
        var channel: ChannelShell? = null
        try {
            channel = session.openChannel("shell") as ChannelShell
            channel.setPty(true)
            channel.setPtyType("xterm")
            channel.setPtySize(80, 24, 0, 0)
            val inp = channel.inputStream
            val out = channel.outputStream
            channel.connect(CONNECT_TIMEOUT_MS)
            val live = SshLiveSession(session, channel, inp, out, target)
            if (!initialCommand.isNullOrBlank()) {
                val cmd = initialCommand.trimEnd('\r', '\n')
                live.send("$cmd\n")
            }
            live
        } catch (err: Throwable) {
            runCatching { channel?.disconnect() }
            runCatching { session.disconnect() }
            throw mapSshException(err, target)
        }
    }

    private fun connectAuthenticatedSession(
        target: SshTarget,
        credentials: SshCredentials,
        knownHost: SshKnownHost?,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): Session {
        validateCredentials(credentials)
        val jsch = JSch()
        var keyBytes: ByteArray? = null
        var passBytes: ByteArray? = null
        if (credentials.authMode == SshAuthMode.OPENSSH_KEY) {
            keyBytes = credentials.privateKey.trim().replace("\r\n", "\n").toByteArray(Charsets.UTF_8)
            passBytes = credentials.passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
            try {
                jsch.addIdentity("hearth-armbian", keyBytes, null, passBytes)
            } catch (err: JSchException) {
                throw IOException(
                    "OpenSSH private key could not be read (${err.message ?: "invalid format/passphrase"}).",
                    err,
                )
            } finally {
                keyBytes.fill(0)
                passBytes?.fill(0)
            }
        }

        var pendingTrustError: HostKeyTrustRequiredException? = null
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String, key: ByteArray): Int {
                val failure = verifyHostKey(target.hostPortKey, knownHost, key)
                if (failure == null) return HostKeyRepository.OK
                pendingTrustError = failure
                return if (failure.check is SshHostKeyCheck.Mismatch) {
                    HostKeyRepository.CHANGED
                } else {
                    HostKeyRepository.NOT_INCLUDED
                }
            }

            override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
            override fun remove(host: String?, type: String?) = Unit
            override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
            override fun getKnownHostsRepositoryID(): String = "hearth-tofu"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }

        val session = jsch.getSession(target.user, target.host, target.port)
        // StrictHostKeyChecking=ask + promptYesNo=false ensures TOFU never accepts an untrusted key silently.
        session.setConfig("StrictHostKeyChecking", "ask")
        session.setConfig(
            "PreferredAuthentications",
            if (credentials.authMode == SshAuthMode.PASSWORD) "password,keyboard-interactive" else "publickey",
        )
        session.timeout = readTimeoutMs
        session.setServerAliveInterval(KEEPALIVE_INTERVAL_MS)
        session.setServerAliveCountMax(3)

        val authPassword = if (credentials.authMode == SshAuthMode.PASSWORD) credentials.password else null
        var authPasswordBytes: ByteArray? = null
        if (authPassword != null) {
            authPasswordBytes = authPassword.toByteArray(Charsets.UTF_8)
            session.setPassword(authPasswordBytes)
        }
        session.userInfo = object : UserInfo, UIKeyboardInteractive {
            override fun getPassphrase(): String? = null
            override fun getPassword(): String? = authPassword
            override fun promptPassword(message: String?): Boolean = authPassword != null
            override fun promptPassphrase(message: String?): Boolean = false
            override fun promptYesNo(message: String?): Boolean = false
            override fun showMessage(message: String?) = Unit
            override fun promptKeyboardInteractive(
                destination: String?,
                name: String?,
                instruction: String?,
                prompt: Array<out String>?,
                echo: BooleanArray?,
            ): Array<String>? {
                if (authPassword == null || !isSafeSinglePasswordPrompt(prompt, echo)) return null
                return arrayOf(authPassword)
            }
        }

        try {
            session.connect(CONNECT_TIMEOUT_MS)
            return session
        } catch (err: Throwable) {
            runCatching { session.disconnect() }
            pendingTrustError?.let { throw it }
            throw mapSshException(err, target)
        } finally {
            authPasswordBytes?.fill(0)
        }
    }

    private fun validateCredentials(credentials: SshCredentials) {
        when (credentials.authMode) {
            SshAuthMode.PASSWORD -> {
                if (credentials.password.isEmpty()) {
                    throw IOException("SSH password not set in Settings.")
                }
            }
            SshAuthMode.OPENSSH_KEY -> {
                val clean = credentials.privateKey.trim()
                if (clean.isEmpty()) {
                    throw IOException("OpenSSH private key not set in Settings.")
                }
                if (!looksLikePrivateKey(clean)) {
                    throw IOException("Not a valid OpenSSH/PEM private key (do not pick a .pub file).")
                }
            }
        }
    }

    private fun mapSshException(err: Throwable, target: SshTarget): IOException {
        if (err is HostKeyTrustRequiredException) return err
        if (err is IOException) return err
        val raw = err.message.orEmpty()
        val msg = when {
            raw.contains("Auth fail", ignoreCase = true) || raw.contains("Auth cancel", ignoreCase = true) ->
                "SSH login rejected by ${target.host}. Check username, password, or OpenSSH key."
            raw.contains("Connection refused", ignoreCase = true) ->
                "SSH connection to ${target.hostPortKey} refused (ensure sshd/dropbear is running)."
            raw.contains("timeout", ignoreCase = true) || raw.contains("timed out", ignoreCase = true) ->
                "SSH connection to ${target.hostPortKey} timed out."
            raw.contains("UnknownHost", ignoreCase = true) ->
                "SSH host ${target.host} not found."
            raw.isNotBlank() -> "SSH failed: $raw"
            else -> "Failed to connect to SSH ${target.hostPortKey}."
        }
        return IOException(msg, err)
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 0
        private const val KEEPALIVE_INTERVAL_MS = 20_000
        const val MAX_KEY_FILE_BYTES = 64 * 1024

        fun parseTarget(rawTarget: String, fallbackUrl: String): SshTarget {
            val candidate = rawTarget.trim().ifBlank {
                runCatching { LabHttp.normalizeWebUrl(fallbackUrl).host }.getOrNull().orEmpty()
            }
            if (candidate.isBlank()) {
                throw IOException("SSH target is not set in Settings.")
            }
            val normalized = if (candidate.startsWith("ssh://", ignoreCase = true)) {
                candidate
            } else {
                "ssh://$candidate"
            }
            val uri = runCatching { URI(normalized) }.getOrNull()
                ?: throw IOException("Invalid SSH target format (example: root@192.168.1.10).")
            if (!uri.scheme.equals("ssh", ignoreCase = true) || uri.host.isNullOrBlank()) {
                throw IOException("Invalid SSH target format (example: root@192.168.1.10).")
            }
            val port = if (uri.port == -1) 22 else uri.port
            if (port !in 1..65535) {
                throw IOException("SSH port must be between 1 and 65535.")
            }
            val user = uri.userInfo?.substringBefore(':')?.trim().orEmpty().ifBlank { "root" }
            val host = uri.host.trim()
            if (user.any { it.isWhitespace() } || host.any { it.isWhitespace() }) {
                throw IOException("SSH user or host cannot contain spaces.")
            }
            return SshTarget(user = user, host = host, port = port)
        }

        fun resolveEndpoint(
            profile: SshProfile,
            config: DeviceEndpointConfig,
            secrets: HearthSecrets,
        ): Pair<SshTarget, SshCredentials> = when (profile) {
            SshProfile.ARMBIAN -> {
                val fallback = config.armbianWebUrl.ifBlank { config.glancesUrl.ifBlank { config.portainerUrl } }
                val target = parseTarget(config.armbianSshTarget, fallback)
                val creds = SshCredentials(
                    authMode = config.armbianSshAuthMode,
                    password = secrets.armbianSshPassword,
                    privateKey = secrets.armbianSshPrivateKey,
                    passphrase = secrets.armbianSshKeyPassphrase,
                )
                target to creds
            }
            SshProfile.OPENWRT -> {
                val fallback = config.openWrtWebUrl.ifBlank { config.openWrtUbusUrl.removeSuffix("/ubus") }
                val rawTarget = config.openWrtSshTarget.trim()
                val parsed = parseTarget(rawTarget, fallback)
                val target = if (rawTarget.isBlank() && config.openWrtUsername.isNotBlank()) {
                    parsed.copy(user = config.openWrtUsername.trim())
                } else parsed
                val creds = SshCredentials(
                    authMode = config.openWrtSshAuthMode,
                    password = secrets.openWrtPassword,
                    privateKey = secrets.openWrtSshPrivateKey,
                    passphrase = secrets.openWrtSshKeyPassphrase,
                )
                target to creds
            }
        }

        fun fallbackUrlFor(profile: SshProfile, config: DeviceEndpointConfig): String =
            if (profile == SshProfile.OPENWRT) {
                config.openWrtWebUrl.ifBlank { config.openWrtUbusUrl.removeSuffix("/ubus") }
            } else {
                config.armbianWebUrl.ifBlank { config.glancesUrl.ifBlank { config.portainerUrl } }
            }

        fun rawTargetFor(profile: SshProfile, config: DeviceEndpointConfig): String =
            if (profile == SshProfile.OPENWRT) config.openWrtSshTarget else config.armbianSshTarget

        fun looksLikePrivateKey(raw: String): Boolean {
            val clean = raw.trim()
            return clean.contains("-----BEGIN ") && clean.contains("PRIVATE KEY-----")
        }

        fun summarizePrivateKey(raw: String): String {
            val clean = raw.trim()
            if (clean.isEmpty()) return "No key saved"
            val label = when {
                clean.contains("BEGIN OPENSSH PRIVATE KEY") -> "OpenSSH"
                clean.contains("BEGIN ED25519") -> "Ed25519"
                clean.contains("BEGIN EC PRIVATE KEY") -> "ECDSA"
                clean.contains("BEGIN RSA PRIVATE KEY") -> "RSA"
                else -> "PEM"
            }
            return "$label (${clean.toByteArray(Charsets.UTF_8).size} bytes)"
        }

        fun computeSha256Fingerprint(keyBlob: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
            return "SHA256:${Base64.getEncoder().withoutPadding().encodeToString(digest)}"
        }

        fun readSshKeyType(keyBlob: ByteArray): String {
            if (keyBlob.size < 4) return "unknown"
            val len = ((keyBlob[0].toInt() and 0xFF) shl 24) or
                ((keyBlob[1].toInt() and 0xFF) shl 16) or
                ((keyBlob[2].toInt() and 0xFF) shl 8) or
                (keyBlob[3].toInt() and 0xFF)
            if (len <= 0 || len > 64 || 4 + len > keyBlob.size) return "unknown"
            return String(keyBlob, 4, len, Charsets.US_ASCII)
        }

        fun verifyHostKey(
            hostPortKey: String,
            knownHost: SshKnownHost?,
            serverKeyBlob: ByteArray,
        ): HostKeyTrustRequiredException? {
            val keyType = readSshKeyType(serverKeyBlob)
            val sha256 = computeSha256Fingerprint(serverKeyBlob)
            val serverKey = SshKnownHost(hostPortKey, keyType, sha256)
            return when {
                knownHost == null -> HostKeyTrustRequiredException(
                    check = SshHostKeyCheck.Unknown(serverKey),
                    message = "Host key $hostPortKey ($keyType $sha256) is not trusted yet.",
                )
                knownHost.keyType == keyType && knownHost.sha256 == sha256 -> null
                else -> HostKeyTrustRequiredException(
                    check = SshHostKeyCheck.Mismatch(serverKey, knownHost),
                    message = "Host key $hostPortKey changed. Connection blocked for safety.",
                )
            }
        }

        fun hasCredentials(configMode: SshAuthMode, secretsPassword: String, secretsKey: String): Boolean =
            when (configMode) {
                SshAuthMode.PASSWORD -> secretsPassword.isNotEmpty()
                SshAuthMode.OPENSSH_KEY -> secretsKey.isNotBlank()
            }

        internal fun isSafeSinglePasswordPrompt(prompt: Array<out String>?, echo: BooleanArray?): Boolean =
            prompt != null && prompt.size == 1 && echo?.getOrNull(0) == false
    }
}

/**
 * Cursor-aware ANSI buffer: `\r` returns to column 0 without erasing completed PTY `\r\n` lines.
 */
class TerminalTextBuffer(private val maxLines: Int = 800) {
    private class StyledLine {
        val chars = StringBuilder()
        val styleIds = StringBuilder()
    }

    private val lines = ArrayDeque<StyledLine>().apply { addLast(StyledLine()) }
    private val escPending = StringBuilder()
    private val stylePalette = ArrayList<TerminalStyle>().apply { add(TerminalStyle.DEFAULT) }
    private val styleIndex = HashMap<TerminalStyle, Int>().apply { put(TerminalStyle.DEFAULT, 0) }
    private var currentStyle = TerminalStyle.DEFAULT
    private var currentStyleId = 0
    private var inEsc = false
    private var col = 0

    fun append(chunk: String) {
        for (ch in chunk) {
            if (inEsc) {
                escPending.append(ch)
                if (isEscapeComplete(escPending)) {
                    handleEscape(escPending)
                    inEsc = false
                    escPending.setLength(0)
                }
                continue
            }
            when (ch) {
                '\u001b' -> {
                    inEsc = true
                    escPending.setLength(0)
                }
                '\u0007' -> Unit
                '\n' -> {
                    lines.addLast(StyledLine())
                    while (lines.size > maxLines) lines.removeFirst()
                    col = 0
                }
                '\r' -> {
                    col = 0
                }
                '\b' -> {
                    if (col > 0) col -= 1
                }
                '\t' -> {
                    val spaces = 4 - (col % 4)
                    repeat(spaces) { writeChar(' ') }
                }
                else -> {
                    if (ch.code >= 0x20 || ch == '\u00a0') {
                        writeChar(ch)
                    }
                }
            }
        }
    }

    private fun writeChar(ch: Char) {
        val cur = lines.last()
        if (col >= MAX_LINE_LEN) return
        val sid = currentStyleId.toChar()
        if (col < cur.chars.length) {
            cur.chars.setCharAt(col, ch)
            cur.styleIds.setCharAt(col, sid)
        } else {
            while (cur.chars.length < col) {
                cur.chars.append(' ')
                cur.styleIds.append(0.toChar())
            }
            cur.chars.append(ch)
            cur.styleIds.append(sid)
        }
        col += 1
    }

    private fun handleEscape(seq: StringBuilder) {
        if (seq.isEmpty() || seq[0] != '[') return
        val cmd = seq[seq.length - 1]
        val body = seq.substring(1, seq.length - 1)
        val isPrivate = body.startsWith('?') || body.startsWith('>')
        val rawParams = body.trimStart('?', '>')
        val firstParam = rawParams.substringBefore(';').toIntOrNull()
        val cur = lines.last()
        when (cmd) {
            'm' -> if (!isPrivate) applySgr(rawParams)
            'K' -> when (firstParam ?: 0) {
                0 -> if (col < cur.chars.length) {
                    cur.chars.setLength(col)
                    cur.styleIds.setLength(col)
                }
                1 -> {
                    val end = (col + 1).coerceAtMost(cur.chars.length)
                    for (i in 0 until end) {
                        cur.chars.setCharAt(i, ' ')
                        cur.styleIds.setCharAt(i, 0.toChar())
                    }
                }
                2 -> {
                    cur.chars.setLength(0)
                    cur.styleIds.setLength(0)
                    col = 0
                }
            }
            'C' -> col = (col + (firstParam ?: 1).coerceAtLeast(1)).coerceAtMost(MAX_LINE_LEN)
            'D' -> col = (col - (firstParam ?: 1).coerceAtLeast(1)).coerceAtLeast(0)
            'G' -> col = ((firstParam ?: 1) - 1).coerceIn(0, MAX_LINE_LEN)
            // Keep scrollback intact on full-screen clear/cursor jumps while separating status redraws onto a line.
            'H', 'f' -> {
                val targetCol = rawParams.substringAfter(';', "").toIntOrNull() ?: 1
                if (cur.chars.isNotEmpty() && firstParam != null && firstParam > 1) {
                    lines.addLast(StyledLine())
                    while (lines.size > maxLines) lines.removeFirst()
                }
                col = (targetCol - 1).coerceIn(0, MAX_LINE_LEN)
            }
        }
    }

    private fun applySgr(rawParams: String) {
        val params = if (rawParams.isEmpty()) {
            listOf(0)
        } else {
            rawParams.split(';').map { it.substringBefore(':').toIntOrNull() ?: 0 }
        }
        var next = currentStyle
        var i = 0
        while (i < params.size) {
            when (val code = params[i]) {
                0 -> next = TerminalStyle.DEFAULT
                1 -> next = next.copy(bold = true)
                2 -> next = next.copy(dim = true)
                3 -> next = next.copy(italic = true)
                4 -> next = next.copy(underline = true)
                7 -> next = next.copy(inverse = true)
                22 -> next = next.copy(bold = false, dim = false)
                23 -> next = next.copy(italic = false)
                24 -> next = next.copy(underline = false)
                27 -> next = next.copy(inverse = false)
                in 30..37 -> next = next.copy(fg = code - 30)
                39 -> next = next.copy(fg = TerminalStyle.DEFAULT_COLOR)
                in 40..47 -> next = next.copy(bg = code - 40)
                49 -> next = next.copy(bg = TerminalStyle.DEFAULT_COLOR)
                in 90..97 -> next = next.copy(fg = code - 90 + 8)
                in 100..107 -> next = next.copy(bg = code - 100 + 8)
                38, 48 -> {
                    val isFg = code == 38
                    val mode = params.getOrNull(i + 1)
                    if (mode == 5 && i + 2 < params.size) {
                        val color = params[i + 2].coerceIn(0, 255)
                        next = if (isFg) next.copy(fg = color) else next.copy(bg = color)
                        i += 2
                    } else if (mode == 2 && i + 4 < params.size) {
                        val r = params[i + 2].coerceIn(0, 255)
                        val g = params[i + 3].coerceIn(0, 255)
                        val b = params[i + 4].coerceIn(0, 255)
                        val packed = TerminalStyle.RGB_FLAG or (r shl 16) or (g shl 8) or b
                        next = if (isFg) next.copy(fg = packed) else next.copy(bg = packed)
                        i += 4
                    }
                }
            }
            i += 1
        }
        currentStyle = next
        currentStyleId = internStyle(next)
    }

    private fun internStyle(style: TerminalStyle): Int {
        styleIndex[style]?.let { return it }
        if (stylePalette.size >= MAX_STYLES) return 0
        val id = stylePalette.size
        stylePalette.add(style)
        styleIndex[style] = id
        return id
    }

    fun clear() {
        inEsc = false
        escPending.setLength(0)
        lines.clear()
        lines.addLast(StyledLine())
        stylePalette.clear()
        styleIndex.clear()
        stylePalette.add(TerminalStyle.DEFAULT)
        styleIndex[TerminalStyle.DEFAULT] = 0
        currentStyle = TerminalStyle.DEFAULT
        currentStyleId = 0
        col = 0
    }

    fun snapshot(): String = lines.joinToString("\n") { it.chars.toString() }

    fun snapshotStyled(): List<TerminalStyledRun> {
        val runs = ArrayList<TerminalStyledRun>()
        val chunk = StringBuilder()
        var activeId = -1
        fun flush() {
            if (chunk.isNotEmpty() && activeId in stylePalette.indices) {
                runs.add(TerminalStyledRun(chunk.toString(), stylePalette[activeId]))
                chunk.setLength(0)
            }
        }
        lines.forEachIndexed { lineIdx, line ->
            for (idx in 0 until line.chars.length) {
                val sid = line.styleIds[idx].code
                if (sid != activeId) {
                    flush()
                    activeId = sid
                }
                chunk.append(line.chars[idx])
            }
            if (lineIdx < lines.lastIndex) {
                if (activeId != 0) {
                    flush()
                    activeId = 0
                }
                chunk.append('\n')
            }
        }
        flush()
        return runs
    }

    private fun isEscapeComplete(seq: StringBuilder): Boolean {
        if (seq.isEmpty()) return false
        val first = seq[0]
        val last = seq[seq.length - 1]
        return when (first) {
            '[' -> seq.length >= 2 && last.code in 0x40..0x7E
            ']' -> last == '\u0007' || (seq.length >= 2 && seq[seq.length - 2] == '\u001b' && last == '\\')
            '(', ')', '*', '+' -> seq.length >= 2
            else -> true
        } || seq.length >= 128
    }

    companion object {
        private const val MAX_LINE_LEN = 4096
        private const val MAX_STYLES = 4096
    }
}
