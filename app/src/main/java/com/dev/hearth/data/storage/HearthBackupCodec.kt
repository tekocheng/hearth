package com.dev.hearth.data.storage

import com.dev.hearth.data.model.AppLockSettings
import com.dev.hearth.data.model.BackupAppLockDto
import com.dev.hearth.data.model.BackupConfigDto
import com.dev.hearth.data.model.BackupKnownHostDto
import com.dev.hearth.data.model.BackupNotificationsDto
import com.dev.hearth.data.model.BackupSecretsDto
import com.dev.hearth.data.model.DeviceEndpointConfig
import com.dev.hearth.data.model.HearthBackupEnvelope
import com.dev.hearth.data.model.HearthBackupPayload
import com.dev.hearth.data.model.HearthSecrets
import com.dev.hearth.data.model.NotificationSettings
import com.dev.hearth.data.model.SshAuthMode
import com.dev.hearth.data.model.SshKnownHost
import com.dev.hearth.data.model.ThemePreference
import kotlinx.serialization.json.Json
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class HearthBackupData(
    val config: DeviceEndpointConfig,
    val secrets: HearthSecrets,
    val themePreference: ThemePreference,
    val dynamicColor: Boolean,
    val terminalFontSizeSp: Float,
    val notificationSettings: NotificationSettings,
    val appLockSettings: AppLockSettings,
    val knownHosts: Map<String, SshKnownHost>,
    val sshHistory: List<String>,
)

object HearthBackupCodec {
    const val FORMAT = "hearth-backup"
    const val VERSION = 1
    const val KDF = "PBKDF2WithHmacSHA256"
    const val DEFAULT_ITERATIONS = 120_000
    const val MIN_ITERATIONS = 50_000
    const val MAX_ITERATIONS = 1_000_000
    const val MIN_PASSPHRASE_LENGTH = 8
    const val MAX_BACKUP_BYTES = 2 * 1024 * 1024

    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val TAG_BYTES = 16
    private const val KEY_BITS = 256
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val MAX_SSH_HISTORY = 30
    private val ALLOWED_NOTIF_INTERVALS = setOf(15, 30, 60, 180, 360)
    private val ALLOWED_LOCK_DELAYS = setOf(0, 60, 300)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encryptBackup(
        data: HearthBackupData,
        passphrase: String,
        iterations: Int = DEFAULT_ITERATIONS,
    ): ByteArray {
        validatePassphrase(passphrase)
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "Unsupported KDF iteration count." }
        val payloadJson = json.encodeToString(HearthBackupPayload.serializer(), data.toPayload())
        val plainBytes = payloadJson.toByteArray(Charsets.UTF_8)
        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(rng::nextBytes)
        val iv = ByteArray(IV_BYTES).also(rng::nextBytes)
        val keyBytes = deriveKeyBytes(passphrase, salt, iterations)
        return try {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aadBytes(VERSION, iterations))
            val ciphertext = cipher.doFinal(plainBytes)
            val enc = Base64.getEncoder()
            val envelope = HearthBackupEnvelope(
                format = FORMAT,
                version = VERSION,
                kdf = KDF,
                iterations = iterations,
                salt = enc.encodeToString(salt),
                iv = enc.encodeToString(iv),
                ciphertext = enc.encodeToString(ciphertext),
            )
            json.encodeToString(HearthBackupEnvelope.serializer(), envelope).toByteArray(Charsets.UTF_8)
        } finally {
            keyBytes.fill(0)
            plainBytes.fill(0)
        }
    }

    fun decryptBackup(
        envelopeBytes: ByteArray,
        passphrase: String,
    ): HearthBackupData {
        if (envelopeBytes.isEmpty() || envelopeBytes.size > MAX_BACKUP_BYTES) {
            throw IOException("Backup file is empty or exceeds 2 MB.")
        }
        validatePassphrase(passphrase)
        val envelope = try {
            json.decodeFromString(HearthBackupEnvelope.serializer(), envelopeBytes.toString(Charsets.UTF_8))
        } catch (err: Throwable) {
            throw IOException("Invalid backup file format.", err)
        }
        if (envelope.format != FORMAT) {
            throw IOException("Not a Hearth backup file.")
        }
        if (envelope.version != VERSION) {
            throw IOException("Unsupported backup version (${envelope.version}).")
        }
        if (envelope.kdf != KDF || envelope.iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            throw IOException("Unsupported backup encryption parameters.")
        }
        val dec = Base64.getDecoder()
        val salt = runCatching { dec.decode(envelope.salt) }.getOrNull()
        val iv = runCatching { dec.decode(envelope.iv) }.getOrNull()
        val ciphertext = runCatching { dec.decode(envelope.ciphertext) }.getOrNull()
        if (salt == null || salt.size != SALT_BYTES || iv == null || iv.size != IV_BYTES ||
            ciphertext == null || ciphertext.size < TAG_BYTES
        ) {
            throw IOException("Backup file is corrupted.")
        }
        val keyBytes = deriveKeyBytes(passphrase, salt, envelope.iterations)
        val plainBytes = try {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aadBytes(envelope.version, envelope.iterations))
            cipher.doFinal(ciphertext)
        } catch (err: AEADBadTagException) {
            throw IOException("Wrong backup passphrase or corrupted backup file.", err)
        } catch (err: Throwable) {
            throw IOException("Failed to decrypt backup file.", err)
        } finally {
            keyBytes.fill(0)
        }
        return try {
            val payload = json.decodeFromString(HearthBackupPayload.serializer(), plainBytes.toString(Charsets.UTF_8))
            payload.toData()
        } catch (err: Throwable) {
            throw IOException("Backup contents could not be parsed.", err)
        } finally {
            plainBytes.fill(0)
        }
    }

    private fun validatePassphrase(passphrase: String) {
        if (passphrase.length < MIN_PASSPHRASE_LENGTH) {
            throw IOException("Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters.")
        }
    }

    private fun aadBytes(version: Int, iterations: Int): ByteArray =
        "$FORMAT:v$version:$iterations".toByteArray(Charsets.UTF_8)

    private fun deriveKeyBytes(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun HearthBackupData.toPayload(): HearthBackupPayload = HearthBackupPayload(
        config = BackupConfigDto(
            ontUrl = config.ontUrl.trim(),
            switchUrl = config.switchUrl.trim(),
            openWrtWebUrl = config.openWrtWebUrl.trim(),
            armbianWebUrl = config.armbianWebUrl.trim(),
            armbianSshTarget = config.armbianSshTarget.trim(),
            armbianSshAuthMode = config.armbianSshAuthMode.name,
            glancesUrl = config.glancesUrl.trim(),
            portainerUrl = config.portainerUrl.trim(),
            portainerEndpointId = config.portainerEndpointId?.takeIf { it > 0 },
            piholeUrl = config.piholeUrl.trim(),
            adGuardUrl = config.adGuardUrl.trim(),
            openWrtUbusUrl = config.openWrtUbusUrl.trim(),
            openWrtSshTarget = config.openWrtSshTarget.trim(),
            openWrtSshAuthMode = config.openWrtSshAuthMode.name,
            adGuardUsername = config.adGuardUsername.trim(),
            openWrtUsername = config.openWrtUsername.trim().ifEmpty { "root" },
        ),
        secrets = BackupSecretsDto(
            portainerApiKey = secrets.portainerApiKey.trim(),
            piholePassword = secrets.piholePassword,
            adGuardPassword = secrets.adGuardPassword,
            openWrtPassword = secrets.openWrtPassword,
            armbianSshPassword = secrets.armbianSshPassword,
            armbianSshPrivateKey = secrets.armbianSshPrivateKey.trim(),
            armbianSshKeyPassphrase = secrets.armbianSshKeyPassphrase,
            openWrtSshPrivateKey = secrets.openWrtSshPrivateKey.trim(),
            openWrtSshKeyPassphrase = secrets.openWrtSshKeyPassphrase,
        ),
        themePreference = themePreference.name,
        dynamicColor = dynamicColor,
        terminalFontSizeSp = terminalFontSizeSp,
        notifications = BackupNotificationsDto(
            dockerUpdatesEnabled = notificationSettings.dockerUpdatesEnabled,
            dhcpNewDeviceEnabled = notificationSettings.dhcpNewDeviceEnabled,
            nodeDownEnabled = notificationSettings.nodeDownEnabled,
            intervalMinutes = notificationSettings.intervalMinutes,
        ),
        appLock = BackupAppLockDto(
            enabled = appLockSettings.enabled,
            autoLockSeconds = appLockSettings.autoLockSeconds,
            blockScreenshots = appLockSettings.blockScreenshots,
        ),
        knownHosts = knownHosts.values.map {
            BackupKnownHostDto(hostPort = it.hostPort, keyType = it.keyType, sha256 = it.sha256)
        },
        sshHistory = sshHistory.take(MAX_SSH_HISTORY),
    )

    private fun HearthBackupPayload.toData(): HearthBackupData {
        val cfg = DeviceEndpointConfig(
            ontUrl = config.ontUrl.trim(),
            switchUrl = config.switchUrl.trim(),
            openWrtWebUrl = config.openWrtWebUrl.trim(),
            armbianWebUrl = config.armbianWebUrl.trim(),
            armbianSshTarget = config.armbianSshTarget.trim(),
            armbianSshAuthMode = SshAuthMode.entries.firstOrNull { it.name == config.armbianSshAuthMode }
                ?: SshAuthMode.PASSWORD,
            glancesUrl = config.glancesUrl.trim(),
            portainerUrl = config.portainerUrl.trim(),
            portainerEndpointId = config.portainerEndpointId?.takeIf { it > 0 },
            piholeUrl = config.piholeUrl.trim(),
            adGuardUrl = config.adGuardUrl.trim(),
            openWrtUbusUrl = config.openWrtUbusUrl.trim(),
            openWrtSshTarget = config.openWrtSshTarget.trim(),
            openWrtSshAuthMode = SshAuthMode.entries.firstOrNull { it.name == config.openWrtSshAuthMode }
                ?: SshAuthMode.PASSWORD,
            adGuardUsername = config.adGuardUsername.trim(),
            openWrtUsername = config.openWrtUsername.trim().ifEmpty { "root" },
        )
        val sec = HearthSecrets(
            portainerApiKey = secrets.portainerApiKey.trim(),
            piholePassword = secrets.piholePassword,
            adGuardPassword = secrets.adGuardPassword,
            openWrtPassword = secrets.openWrtPassword,
            armbianSshPassword = secrets.armbianSshPassword,
            armbianSshPrivateKey = secrets.armbianSshPrivateKey.trim(),
            armbianSshKeyPassphrase = secrets.armbianSshKeyPassphrase,
            openWrtSshPrivateKey = secrets.openWrtSshPrivateKey.trim(),
            openWrtSshKeyPassphrase = secrets.openWrtSshKeyPassphrase,
        )
        val theme = ThemePreference.entries.firstOrNull { it.name == themePreference } ?: ThemePreference.SYSTEM
        val fontSp = terminalFontSizeSp.takeIf { it.isFinite() }
            ?.coerceIn(8f, 18f)
            ?: 11.5f
        val notifInterval = if (notifications.intervalMinutes in ALLOWED_NOTIF_INTERVALS) {
            notifications.intervalMinutes
        } else 60
        val lockDelay = if (appLock.autoLockSeconds in ALLOWED_LOCK_DELAYS) appLock.autoLockSeconds else 0
        val hosts = buildMap {
            for (h in knownHosts) {
                val hp = h.hostPort.trim()
                val kt = h.keyType.trim()
                val fp = h.sha256.trim()
                if (hp.isNotEmpty() && kt.isNotEmpty() && fp.isNotEmpty()) {
                    put(hp, SshKnownHost(hp, kt, fp))
                }
            }
        }
        val history = sshHistory.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_SSH_HISTORY)
        return HearthBackupData(
            config = cfg,
            secrets = sec,
            themePreference = theme,
            dynamicColor = dynamicColor,
            terminalFontSizeSp = fontSp,
            notificationSettings = NotificationSettings(
                dockerUpdatesEnabled = notifications.dockerUpdatesEnabled,
                dhcpNewDeviceEnabled = notifications.dhcpNewDeviceEnabled,
                nodeDownEnabled = notifications.nodeDownEnabled,
                intervalMinutes = notifInterval,
            ),
            appLockSettings = AppLockSettings(
                enabled = appLock.enabled,
                autoLockSeconds = lockDelay,
                blockScreenshots = appLock.blockScreenshots,
            ),
            knownHosts = hosts,
            sshHistory = history,
        )
    }
}
