package com.dev.hearth.data.storage

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import com.dev.hearth.data.model.AppLockSettings
import com.dev.hearth.data.model.CachedDockerUpdatesEnvelope
import com.dev.hearth.data.model.CachedImageUpdateDto
import com.dev.hearth.data.model.DeviceEndpointConfig
import com.dev.hearth.data.model.HearthSecrets
import com.dev.hearth.data.model.ImageUpdateInfo
import com.dev.hearth.data.model.ImageUpdateStatus
import com.dev.hearth.data.model.NotificationSettings
import com.dev.hearth.data.model.SshAuthMode
import com.dev.hearth.data.model.SshKnownHost
import com.dev.hearth.data.model.ThemePreference
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class HearthStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val vaultPrefs: SharedPreferences =
        appContext.getSharedPreferences(VAULT_PREFS_NAME, Context.MODE_PRIVATE)

    fun getConfig(): DeviceEndpointConfig = DeviceEndpointConfig(
        ontUrl = prefs.getString(KEY_ONT_URL, "").orEmpty().trim(),
        switchUrl = prefs.getString(KEY_SWITCH_URL, "").orEmpty().trim(),
        openWrtWebUrl = prefs.getString(KEY_OPENWRT_WEB_URL, "").orEmpty().trim(),
        armbianWebUrl = prefs.getString(KEY_ARMBIAN_WEB_URL, "").orEmpty().trim(),
        armbianSshTarget = prefs.getString(KEY_ARMBIAN_SSH_TARGET, "").orEmpty().trim(),
        armbianSshAuthMode = SshAuthMode.entries.firstOrNull {
            it.name == prefs.getString(KEY_ARMBIAN_SSH_AUTH_MODE, SshAuthMode.PASSWORD.name)
        } ?: SshAuthMode.PASSWORD,
        glancesUrl = prefs.getString(KEY_GLANCES_URL, "").orEmpty().trim(),
        portainerUrl = prefs.getString(KEY_PORTAINER_URL, "").orEmpty().trim(),
        portainerEndpointId = prefs.getInt(KEY_PORTAINER_ENDPOINT_ID, 0).takeIf { it > 0 },
        piholeUrl = prefs.getString(KEY_PIHOLE_URL, "").orEmpty().trim(),
        adGuardUrl = prefs.getString(KEY_ADGUARD_URL, "").orEmpty().trim(),
        openWrtUbusUrl = prefs.getString(KEY_OPENWRT_UBUS_URL, "").orEmpty().trim(),
        openWrtSshTarget = prefs.getString(KEY_OPENWRT_SSH_TARGET, "").orEmpty().trim(),
        openWrtSshAuthMode = SshAuthMode.entries.firstOrNull {
            it.name == prefs.getString(KEY_OPENWRT_SSH_AUTH_MODE, SshAuthMode.PASSWORD.name)
        } ?: SshAuthMode.PASSWORD,
        adGuardUsername = prefs.getString(KEY_ADGUARD_USER, "").orEmpty().trim(),
        openWrtUsername = prefs.getString(KEY_OPENWRT_USER, "root").orEmpty().trim().ifEmpty { "root" },
    )

    fun saveConfig(cfg: DeviceEndpointConfig) {
        prefs.edit {
            putString(KEY_ONT_URL, cfg.ontUrl.trim())
            putString(KEY_SWITCH_URL, cfg.switchUrl.trim())
            putString(KEY_OPENWRT_WEB_URL, cfg.openWrtWebUrl.trim())
            putString(KEY_ARMBIAN_WEB_URL, cfg.armbianWebUrl.trim())
            putString(KEY_ARMBIAN_SSH_TARGET, cfg.armbianSshTarget.trim())
            putString(KEY_ARMBIAN_SSH_AUTH_MODE, cfg.armbianSshAuthMode.name)
            putString(KEY_GLANCES_URL, cfg.glancesUrl.trim())
            putString(KEY_PORTAINER_URL, cfg.portainerUrl.trim())
            putInt(KEY_PORTAINER_ENDPOINT_ID, cfg.portainerEndpointId?.takeIf { it > 0 } ?: 0)
            putString(KEY_PIHOLE_URL, cfg.piholeUrl.trim())
            putString(KEY_ADGUARD_URL, cfg.adGuardUrl.trim())
            putString(KEY_OPENWRT_UBUS_URL, cfg.openWrtUbusUrl.trim())
            putString(KEY_OPENWRT_SSH_TARGET, cfg.openWrtSshTarget.trim())
            putString(KEY_OPENWRT_SSH_AUTH_MODE, cfg.openWrtSshAuthMode.name)
            putString(KEY_ADGUARD_USER, cfg.adGuardUsername.trim())
            putString(KEY_OPENWRT_USER, cfg.openWrtUsername.trim().ifEmpty { "root" })
        }
    }

    fun getSecrets(): HearthSecrets = synchronized(vaultLock) {
        HearthSecrets(
            portainerApiKey = readSecret(KEY_PORTAINER_API_KEY),
            piholePassword = readSecret(KEY_PIHOLE_PASSWORD),
            adGuardPassword = readSecret(KEY_ADGUARD_PASSWORD),
            openWrtPassword = readSecret(KEY_OPENWRT_PASSWORD),
            armbianSshPassword = readSecret(KEY_ARMBIAN_SSH_PASSWORD),
            armbianSshPrivateKey = readSecret(KEY_ARMBIAN_SSH_PRIVATE_KEY),
            armbianSshKeyPassphrase = readSecret(KEY_ARMBIAN_SSH_KEY_PASSPHRASE),
            openWrtSshPrivateKey = readSecret(KEY_OPENWRT_SSH_PRIVATE_KEY),
            openWrtSshKeyPassphrase = readSecret(KEY_OPENWRT_SSH_KEY_PASSPHRASE),
        )
    }

    fun saveSecrets(secrets: HearthSecrets): Boolean = synchronized(vaultLock) {
        val r1 = writeSecret(KEY_PORTAINER_API_KEY, secrets.portainerApiKey.trim())
        val r2 = writeSecret(KEY_PIHOLE_PASSWORD, secrets.piholePassword)
        val r3 = writeSecret(KEY_ADGUARD_PASSWORD, secrets.adGuardPassword)
        val r4 = writeSecret(KEY_OPENWRT_PASSWORD, secrets.openWrtPassword)
        val r5 = writeSecret(KEY_ARMBIAN_SSH_PASSWORD, secrets.armbianSshPassword)
        val r6 = writeSecret(KEY_ARMBIAN_SSH_PRIVATE_KEY, secrets.armbianSshPrivateKey.trim())
        val r7 = writeSecret(KEY_ARMBIAN_SSH_KEY_PASSPHRASE, secrets.armbianSshKeyPassphrase)
        val r8 = writeSecret(KEY_OPENWRT_SSH_PRIVATE_KEY, secrets.openWrtSshPrivateKey.trim())
        val r9 = writeSecret(KEY_OPENWRT_SSH_KEY_PASSPHRASE, secrets.openWrtSshKeyPassphrase)
        r1 && r2 && r3 && r4 && r5 && r6 && r7 && r8 && r9
    }

    fun getKnownHosts(): Map<String, SshKnownHost> = synchronized(prefsLock) {
        val raw = prefs.getString(KEY_SSH_KNOWN_HOSTS, "").orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val hostPort = keys.next()
                    val entry = obj.optString(hostPort)
                    val sep = entry.indexOf('|')
                    if (sep > 0 && sep < entry.lastIndex) {
                        put(
                            hostPort,
                            SshKnownHost(
                                hostPort = hostPort,
                                keyType = entry.substring(0, sep),
                                sha256 = entry.substring(sep + 1),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun saveKnownHost(host: SshKnownHost) = synchronized(prefsLock) {
        val obj = runCatching {
            JSONObject(prefs.getString(KEY_SSH_KNOWN_HOSTS, "{}").orEmpty().ifBlank { "{}" })
        }.getOrElse { JSONObject() }
        obj.put(host.hostPort, "${host.keyType}|${host.sha256}")
        prefs.edit { putString(KEY_SSH_KNOWN_HOSTS, obj.toString()) }
    }

    fun saveKnownHosts(hosts: Map<String, SshKnownHost>) = synchronized(prefsLock) {
        val obj = JSONObject()
        hosts.values.forEach { host ->
            if (host.hostPort.isNotBlank() && host.keyType.isNotBlank() && host.sha256.isNotBlank()) {
                obj.put(host.hostPort, "${host.keyType}|${host.sha256}")
            }
        }
        prefs.edit { putString(KEY_SSH_KNOWN_HOSTS, obj.toString()) }
    }

    fun clearKnownHost(hostPort: String) {
        synchronized(prefsLock) {
            val raw = prefs.getString(KEY_SSH_KNOWN_HOSTS, "").orEmpty()
            if (raw.isBlank()) return
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
            obj.remove(hostPort)
            prefs.edit { putString(KEY_SSH_KNOWN_HOSTS, obj.toString()) }
        }
    }

    fun getSshHistory(): List<String> = synchronized(prefsLock) {
        val raw = prefs.getString(KEY_SSH_HISTORY, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val cmd = arr.optString(i).trim()
                    if (cmd.isNotEmpty()) add(cmd)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveSshHistory(items: List<String>) = synchronized(prefsLock) {
        val arr = JSONArray()
        items.take(MAX_SSH_HISTORY).forEach { arr.put(it) }
        prefs.edit { putString(KEY_SSH_HISTORY, arr.toString()) }
    }

    fun getThemePreference(): ThemePreference {
        val raw = prefs.getString(KEY_THEME_MODE, ThemePreference.SYSTEM.name).orEmpty()
        return ThemePreference.entries.firstOrNull { it.name == raw } ?: ThemePreference.SYSTEM
    }

    fun setThemePreference(mode: ThemePreference) {
        prefs.edit { putString(KEY_THEME_MODE, mode.name) }
    }

    fun isDynamicColorEnabled(): Boolean = prefs.getBoolean(KEY_DYNAMIC_COLOR, false)

    fun setDynamicColorEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_DYNAMIC_COLOR, enabled) }
    }

    fun getTerminalFontSizeSp(): Float =
        prefs.getFloat(KEY_TERMINAL_FONT_SP, DEFAULT_TERMINAL_FONT_SP)
            .takeIf { it.isFinite() }
            ?.coerceIn(MIN_TERMINAL_FONT_SP, MAX_TERMINAL_FONT_SP)
            ?: DEFAULT_TERMINAL_FONT_SP

    fun setTerminalFontSizeSp(sp: Float) {
        val safe = sp.takeIf { it.isFinite() }
            ?.coerceIn(MIN_TERMINAL_FONT_SP, MAX_TERMINAL_FONT_SP)
            ?: DEFAULT_TERMINAL_FONT_SP
        prefs.edit { putFloat(KEY_TERMINAL_FONT_SP, safe) }
    }

    fun getNotificationSettings(): NotificationSettings = synchronized(prefsLock) {
        val rawInterval = prefs.getInt(KEY_NOTIF_INTERVAL_MIN, 60)
        val interval = if (rawInterval in ALLOWED_NOTIF_INTERVALS) rawInterval else 60
        NotificationSettings(
            dockerUpdatesEnabled = prefs.getBoolean(KEY_NOTIF_DOCKER, false),
            dhcpNewDeviceEnabled = prefs.getBoolean(KEY_NOTIF_DHCP, false),
            nodeDownEnabled = prefs.getBoolean(KEY_NOTIF_NODES, false),
            intervalMinutes = interval,
        )
    }

    fun saveNotificationSettings(settings: NotificationSettings) = synchronized(prefsLock) {
        val interval = settings.intervalMinutes.coerceAtLeast(15)
        prefs.edit {
            putBoolean(KEY_NOTIF_DOCKER, settings.dockerUpdatesEnabled)
            putBoolean(KEY_NOTIF_DHCP, settings.dhcpNewDeviceEnabled)
            putBoolean(KEY_NOTIF_NODES, settings.nodeDownEnabled)
            putInt(KEY_NOTIF_INTERVAL_MIN, interval)
        }
    }

    fun isDhcpSeenInitialized(): Boolean = synchronized(prefsLock) {
        prefs.getBoolean(KEY_DHCP_SEEN_INIT, false)
    }

    fun getKnownDhcpMacs(): Set<String> = synchronized(prefsLock) {
        readStringSet(KEY_DHCP_KNOWN_MACS)
    }

    fun saveKnownDhcpMacs(macs: Set<String>) = synchronized(prefsLock) {
        val arr = JSONArray()
        macs.take(MAX_KNOWN_MACS).forEach { arr.put(it) }
        prefs.edit {
            putBoolean(KEY_DHCP_SEEN_INIT, true)
            putString(KEY_DHCP_KNOWN_MACS, arr.toString())
        }
    }

    fun getLastDockerCheckMs(): Long = synchronized(prefsLock) {
        prefs.getLong(KEY_LAST_DOCKER_CHECK_MS, 0L)
    }

    fun saveLastDockerCheckMs(timestampMs: Long) = synchronized(prefsLock) {
        prefs.edit { putLong(KEY_LAST_DOCKER_CHECK_MS, timestampMs) }
    }

    fun getLastUiDockerCheckMs(): Long = synchronized(prefsLock) {
        prefs.getLong(KEY_LAST_UI_DOCKER_CHECK_MS, 0L)
    }

    fun saveLastUiDockerCheckMs(timestampMs: Long) = synchronized(prefsLock) {
        prefs.edit { putLong(KEY_LAST_UI_DOCKER_CHECK_MS, timestampMs) }
    }

    fun getCachedDockerUpdates(expectedEndpointId: Int? = null): Pair<Int, Map<String, ImageUpdateInfo>>? =
        synchronized(prefsLock) {
            val raw = prefs.getString(KEY_CACHED_DOCKER_UPDATES, "").orEmpty()
            decodeCachedDockerUpdates(raw, expectedEndpointId)
        }

    fun saveCachedDockerUpdates(endpointId: Int, updates: Map<String, ImageUpdateInfo>) {
        if (endpointId <= 0) return
        synchronized(prefsLock) {
            val encoded = encodeCachedDockerUpdates(endpointId, updates)
            prefs.edit { putString(KEY_CACHED_DOCKER_UPDATES, encoded) }
        }
    }

    fun clearCachedDockerUpdates() = synchronized(prefsLock) {
        prefs.edit {
            remove(KEY_CACHED_DOCKER_UPDATES)
            putLong(KEY_LAST_UI_DOCKER_CHECK_MS, 0L)
            putLong(KEY_LAST_DOCKER_CHECK_MS, 0L)
        }
    }

    fun getNotifiedDockerDigests(): Map<String, String> = synchronized(prefsLock) {
        val raw = prefs.getString(KEY_NOTIFIED_DOCKER_DIGESTS, "").orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k)
                    if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun saveNotifiedDockerDigests(map: Map<String, String>) = synchronized(prefsLock) {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit { putString(KEY_NOTIFIED_DOCKER_DIGESTS, obj.toString()) }
    }

    fun getOfflineNodes(): Set<String> = synchronized(prefsLock) {
        readStringSet(KEY_OFFLINE_NODES)
    }

    fun saveOfflineNodes(nodes: Set<String>) = synchronized(prefsLock) {
        val arr = JSONArray()
        nodes.forEach { arr.put(it) }
        prefs.edit { putString(KEY_OFFLINE_NODES, arr.toString()) }
    }

    fun getAppLockSettings(): AppLockSettings = synchronized(prefsLock) {
        val rawDelay = prefs.getInt(KEY_LOCK_AUTO_SECONDS, 0)
        val delay = if (rawDelay in ALLOWED_LOCK_DELAYS) rawDelay else 0
        AppLockSettings(
            enabled = prefs.getBoolean(KEY_LOCK_ENABLED, false),
            autoLockSeconds = delay,
            blockScreenshots = prefs.getBoolean(KEY_LOCK_BLOCK_SCREENSHOTS, true),
        )
    }

    fun saveAppLockSettings(settings: AppLockSettings) = synchronized(prefsLock) {
        prefs.edit {
            putBoolean(KEY_LOCK_ENABLED, settings.enabled)
            putInt(KEY_LOCK_AUTO_SECONDS, if (settings.autoLockSeconds in ALLOWED_LOCK_DELAYS) settings.autoLockSeconds else 0)
            putBoolean(KEY_LOCK_BLOCK_SCREENSHOTS, settings.blockScreenshots)
        }
    }

    fun hasCompletedWizard(): Boolean = synchronized(prefsLock) {
        prefs.getBoolean(KEY_WIZARD_COMPLETED, false)
    }

    fun setCompletedWizard(completed: Boolean) = synchronized(prefsLock) {
        prefs.edit { putBoolean(KEY_WIZARD_COMPLETED, completed) }
    }

    fun isOwnerVerified(): Boolean = synchronized(prefsLock) {
        prefs.getBoolean(KEY_OWNER_VERIFIED, false)
    }

    fun setOwnerVerified(verified: Boolean) = synchronized(prefsLock) {
        prefs.edit { putBoolean(KEY_OWNER_VERIFIED, verified) }
    }

    private fun readStringSet(key: String): Set<String> {
        val raw = prefs.getString(key, "").orEmpty()
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            buildSet {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun readSecret(keyName: String): String {
        val encoded = vaultPrefs.getString(keyName, "").orEmpty().trim()
        if (encoded.isEmpty()) return ""
        return try {
            decryptAesGcm(encoded, getOrCreateSecretKey(), keyName)
        } catch (err: Throwable) {
            // Drop unreadable entries only on permanent key/data corruption so transient keystore errors never wipe secrets.
            if (isPermanentDecryptFailure(err)) {
                vaultPrefs.edit { remove(keyName) }
            }
            ""
        }
    }

    private fun isPermanentDecryptFailure(err: Throwable): Boolean =
        err is AEADBadTagException ||
            err is BadPaddingException ||
            err is IllegalArgumentException ||
            err is UnrecoverableKeyException

    @SuppressLint("ApplySharedPref")
    private fun writeSecret(keyName: String, value: String): Boolean {
        if (value.isEmpty()) {
            vaultPrefs.edit(commit = true) { remove(keyName) }
            return true
        }
        return runCatching {
            val encoded = encryptAesGcm(value, getOrCreateSecretKey(), keyName)
            vaultPrefs.edit(commit = true) { putString(keyName, encoded) }
            true
        }.getOrDefault(false)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE)
        ks.load(null)
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun encryptAesGcm(plaintext: String, key: SecretKey, aad: String): String {
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        val enc = Base64.getEncoder()
        return "${enc.encodeToString(cipher.iv)}:${enc.encodeToString(cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)))}"
    }

    private fun decryptAesGcm(encoded: String, key: SecretKey, aad: String): String {
        val parts = encoded.split(':')
        require(parts.size == 2) { "Malformed encrypted secret" }
        val dec = Base64.getDecoder()
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, dec.decode(parts[0])))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(dec.decode(parts[1])).toString(Charsets.UTF_8)
    }

    companion object {
        // Shared across ViewModel and WorkManager store instances so prefs/vault writes serialize properly.
        private val vaultLock = Any()
        private val prefsLock = Any()

        private const val PREFS_NAME = "hearth_prefs"
        private const val VAULT_PREFS_NAME = "hearth_vault"
        private const val KEY_ALIAS = "hearth_vault_key_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"

        private const val KEY_ONT_URL = "ont_url"
        private const val KEY_SWITCH_URL = "switch_url"
        private const val KEY_OPENWRT_WEB_URL = "openwrt_web_url"
        private const val KEY_ARMBIAN_WEB_URL = "armbian_web_url"
        private const val KEY_ARMBIAN_SSH_TARGET = "armbian_ssh_target"
        private const val KEY_ARMBIAN_SSH_AUTH_MODE = "armbian_ssh_auth_mode"
        private const val KEY_SSH_KNOWN_HOSTS = "ssh_known_hosts"
        private const val KEY_SSH_HISTORY = "ssh_command_history"
        private const val MAX_SSH_HISTORY = 30
        private const val KEY_GLANCES_URL = "glances_url"
        private const val KEY_PORTAINER_URL = "portainer_url"
        private const val KEY_PORTAINER_ENDPOINT_ID = "portainer_endpoint_id"
        private const val KEY_PIHOLE_URL = "pihole_url"
        private const val KEY_ADGUARD_URL = "adguard_url"
        private const val KEY_OPENWRT_UBUS_URL = "openwrt_ubus_url"
        private const val KEY_OPENWRT_SSH_TARGET = "openwrt_ssh_target"
        private const val KEY_OPENWRT_SSH_AUTH_MODE = "openwrt_ssh_auth_mode"
        private const val KEY_ADGUARD_USER = "adguard_user"
        private const val KEY_OPENWRT_USER = "openwrt_user"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
        private const val KEY_TERMINAL_FONT_SP = "terminal_font_size_sp"
        const val DEFAULT_TERMINAL_FONT_SP = 11.5f
        const val MIN_TERMINAL_FONT_SP = 8f
        const val MAX_TERMINAL_FONT_SP = 18f
        private const val KEY_NOTIF_DOCKER = "notif_docker_updates"
        private const val KEY_NOTIF_DHCP = "notif_dhcp_new"
        private const val KEY_NOTIF_NODES = "notif_node_down"
        private const val KEY_NOTIF_INTERVAL_MIN = "notif_interval_min"
        private const val KEY_DHCP_SEEN_INIT = "dhcp_seen_initialized"
        private const val KEY_DHCP_KNOWN_MACS = "dhcp_known_macs"
        private const val KEY_LAST_DOCKER_CHECK_MS = "last_docker_check_ms"
        private const val KEY_LAST_UI_DOCKER_CHECK_MS = "last_ui_docker_check_ms"
        private const val KEY_CACHED_DOCKER_UPDATES = "cached_docker_updates"
        private const val KEY_NOTIFIED_DOCKER_DIGESTS = "notified_docker_digests"

        private val cacheJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }

        internal fun encodeCachedDockerUpdates(
            endpointId: Int,
            updates: Map<String, ImageUpdateInfo>,
        ): String {
            val items = updates.entries
                .filter { (id, _) -> id.isNotBlank() }
                .associate { (id, info) ->
                    id to CachedImageUpdateDto(
                        s = info.status.name,
                        l = info.localDigest,
                        r = info.remoteDigest,
                        m = info.message,
                    )
                }
            return cacheJson.encodeToString(
                CachedDockerUpdatesEnvelope.serializer(),
                CachedDockerUpdatesEnvelope(ep = endpointId, items = items),
            )
        }

        internal fun decodeCachedDockerUpdates(
            raw: String,
            expectedEndpointId: Int? = null,
        ): Pair<Int, Map<String, ImageUpdateInfo>>? {
            if (raw.isBlank()) return null
            val env = runCatching {
                cacheJson.decodeFromString(CachedDockerUpdatesEnvelope.serializer(), raw)
            }.getOrNull() ?: return null
            if (env.ep <= 0) return null
            if (expectedEndpointId != null && env.ep != expectedEndpointId) return null
            val decoded = buildMap {
                env.items.forEach { (id, dto) ->
                    val status = ImageUpdateStatus.entries.firstOrNull { it.name == dto.s } ?: return@forEach
                    if (id.isNotBlank()) {
                        put(
                            id,
                            ImageUpdateInfo(
                                status = status,
                                localDigest = dto.l,
                                remoteDigest = dto.r,
                                message = dto.m,
                            ),
                        )
                    }
                }
            }
            return env.ep to decoded
        }
        private const val KEY_OFFLINE_NODES = "offline_nodes"
        private const val KEY_LOCK_ENABLED = "app_lock_enabled"
        private const val KEY_LOCK_AUTO_SECONDS = "app_lock_auto_seconds"
        private const val KEY_LOCK_BLOCK_SCREENSHOTS = "app_lock_block_screenshots"
        private const val KEY_WIZARD_COMPLETED = "setup_wizard_completed"
        private const val KEY_OWNER_VERIFIED = "owner_github_verified"
        private const val MAX_KNOWN_MACS = 500
        private val ALLOWED_NOTIF_INTERVALS = setOf(15, 30, 60, 180, 360)
        private val ALLOWED_LOCK_DELAYS = setOf(0, 60, 300)

        private const val KEY_PORTAINER_API_KEY = "portainer_api_key"
        private const val KEY_PIHOLE_PASSWORD = "pihole_password"
        private const val KEY_ADGUARD_PASSWORD = "adguard_password"
        private const val KEY_OPENWRT_PASSWORD = "openwrt_password"
        private const val KEY_ARMBIAN_SSH_PASSWORD = "armbian_ssh_password"
        private const val KEY_ARMBIAN_SSH_PRIVATE_KEY = "armbian_ssh_private_key"
        private const val KEY_ARMBIAN_SSH_KEY_PASSPHRASE = "armbian_ssh_key_passphrase"
        private const val KEY_OPENWRT_SSH_PRIVATE_KEY = "openwrt_ssh_private_key"
        private const val KEY_OPENWRT_SSH_KEY_PASSPHRASE = "openwrt_ssh_key_passphrase"
    }
}
