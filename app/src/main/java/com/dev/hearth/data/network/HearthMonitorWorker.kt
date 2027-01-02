package com.dev.hearth.data.network

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.dev.hearth.MainActivity
import com.dev.hearth.R
import com.dev.hearth.data.model.DeviceKind
import com.dev.hearth.data.model.DeviceReachability
import com.dev.hearth.data.model.DhcpLeaseItem
import com.dev.hearth.data.model.DockerContainerItem
import com.dev.hearth.data.model.ImageUpdateInfo
import com.dev.hearth.data.model.ImageUpdateStatus
import com.dev.hearth.data.model.NotificationSettings
import com.dev.hearth.data.storage.HearthStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

object HearthMonitorScheduler {
    const val UNIQUE_WORK_NAME = "hearth_monitor"

    fun syncSchedule(context: Context, settings: NotificationSettings) {
        val wm = WorkManager.getInstance(context.applicationContext)
        if (!settings.anyEnabled) {
            wm.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }
        val interval = settings.intervalMinutes.coerceAtLeast(15).toLong()
        val request = PeriodicWorkRequestBuilder<HearthMonitorWorker>(interval, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()
        wm.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}

class HearthMonitorWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val store = HearthStore(applicationContext)
        val settings = store.getNotificationSettings()
        if (!settings.anyEnabled) return Result.success()
        if (!canPostNotifications(applicationContext)) return Result.success()

        val cfg = store.getConfig()
        val sec = store.getSecrets()

        if (settings.nodeDownEnabled) {
            try {
                checkNodes(store, cfg.ontUrl, cfg.switchUrl, cfg.openWrtWebUrl.ifBlank { cfg.openWrtUbusUrl }, cfg.armbianWebUrl.ifBlank { cfg.glancesUrl.ifBlank { cfg.portainerUrl } })
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Skip transient network failures; periodic worker retries on the next tick.
            }
        }

        if (settings.dhcpNewDeviceEnabled && cfg.openWrtUbusUrl.isNotBlank() && sec.openWrtPassword.isNotBlank()) {
            try {
                val openWrt = OpenWrtUbusClient()
                val leases = openWrt.fetchDhcpLeases(cfg.openWrtUbusUrl, cfg.openWrtUsername, sec.openWrtPassword)
                val initialized = store.isDhcpSeenInitialized()
                val (newDevices, nextKnown) = diffNewDhcpDevices(
                    leases = leases,
                    knownMacs = store.getKnownDhcpMacs(),
                    initialized = initialized,
                )
                // Do not seal an empty baseline on first run if OpenWrt returned no leases yet.
                if (initialized || nextKnown.isNotEmpty()) {
                    store.saveKnownDhcpMacs(nextKnown)
                }
                if (newDevices.isNotEmpty()) {
                    val title = if (newDevices.size == 1) {
                        "New DHCP device: ${newDevices[0].hostname}"
                    } else {
                        "${newDevices.size} new DHCP devices"
                    }
                    val body = newDevices.take(4).joinToString("\n") { d ->
                        "${d.hostname} (${d.ipAddress})"
                    }
                    postNotification(
                        channelId = CHANNEL_DHCP,
                        channelName = "New DHCP devices",
                        notificationId = NOTIF_ID_DHCP,
                        title = title,
                        body = body,
                        targetTab = 2,
                        requestCode = 4202,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Phone may be off LAN/Tailscale; keep existing known MACs untouched.
            }
        }

        val nowMs = System.currentTimeMillis()
        if (
            settings.dockerUpdatesEnabled &&
            cfg.portainerUrl.isNotBlank() &&
            sec.portainerApiKey.isNotBlank() &&
            shouldRunDockerCheck(store.getLastDockerCheckMs(), nowMs)
        ) {
            try {
                checkDockerUpdates(store, cfg.portainerUrl, sec.portainerApiKey, cfg.portainerEndpointId, nowMs)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Avoid updating lastDockerCheckMs on failure so the next tick can retry once reachable.
            }
        }

        return Result.success()
    }

    private suspend fun checkNodes(
        store: HearthStore,
        ontUrl: String,
        switchUrl: String,
        openWrtUrl: String,
        armbianUrl: String,
    ) {
        val results = coroutineScope {
            listOf(
                async { ReachabilityChecker.check(DeviceKind.ONT, ontUrl) },
                async { ReachabilityChecker.check(DeviceKind.SWITCH, switchUrl) },
                async { ReachabilityChecker.check(DeviceKind.OPENWRT, openWrtUrl) },
                async { ReachabilityChecker.check(DeviceKind.ARMBIAN, armbianUrl) },
            ).awaitAll()
        }
        val (newlyOffline, nextOffline) = diffOfflineTransitions(results, store.getOfflineNodes())
        store.saveOfflineNodes(nextOffline)
        if (newlyOffline.isNotEmpty()) {
            val title = if (newlyOffline.size == 1) {
                "Node offline: ${newlyOffline[0].kind.label}"
            } else {
                "${newlyOffline.size} nodes offline"
            }
            val body = newlyOffline.joinToString(", ") { it.kind.label }
            postNotification(
                channelId = CHANNEL_NODES,
                channelName = "Node offline alerts",
                notificationId = NOTIF_ID_NODES,
                title = title,
                body = body,
                targetTab = 0,
                requestCode = 4203,
            )
        }
    }

    private suspend fun checkDockerUpdates(
        store: HearthStore,
        portainerUrl: String,
        apiKey: String,
        preferredEndpointId: Int?,
        nowMs: Long,
    ) {
        val portainer = PortainerClient()
        val eps = portainer.fetchEndpoints(portainerUrl, apiKey)
        if (eps.isEmpty()) return
        val epId = preferredEndpointId?.takeIf { id -> eps.any { it.id == id } } ?: eps.first().id
        val containers = portainer.listContainers(portainerUrl, apiKey, epId)
        if (containers.isEmpty()) return
        val sem = Semaphore(3)
        val updates = coroutineScope {
            containers.map { container ->
                async {
                    container.id to sem.withPermit {
                        LabHttp.runSuspendCatching {
                            val digests = portainer.fetchImageRepoDigests(portainerUrl, apiKey, epId, container.id)
                            RegistryUpdateChecker.checkImageUpdate(container.image, digests)
                        }.getOrElse {
                            ImageUpdateInfo(ImageUpdateStatus.ERROR)
                        }
                    }
                }
            }.awaitAll().toMap()
        }
        if (updates.values.any { it.status != ImageUpdateStatus.ERROR }) {
            store.saveCachedDockerUpdates(epId, updates)
            store.saveLastUiDockerCheckMs(nowMs)
            store.saveLastDockerCheckMs(nowMs)
        }
        val (freshUpdates, nextNotified) = diffNewDockerUpdates(
            containers = containers,
            updates = updates,
            alreadyNotified = store.getNotifiedDockerDigests(),
        )
        store.saveNotifiedDockerDigests(nextNotified)
        if (freshUpdates.isNotEmpty()) {
            val title = if (freshUpdates.size == 1) {
                "Docker update: ${freshUpdates[0].first.name}"
            } else {
                "${freshUpdates.size} Docker updates available"
            }
            val body = freshUpdates.take(5).joinToString(", ") { it.first.name }
            postNotification(
                channelId = CHANNEL_DOCKER,
                channelName = "Docker updates",
                notificationId = NOTIF_ID_DOCKER,
                title = title,
                body = body,
                targetTab = 1,
                requestCode = 4201,
            )
        }
    }

    private fun postNotification(
        channelId: String,
        channelName: String,
        notificationId: Int,
        title: String,
        body: String,
        targetTab: Int,
        requestCode: Int,
    ) {
        if (!canPostNotifications(applicationContext)) return
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(channelId) == null) {
            nm.createNotificationChannel(
                NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_TAB, targetTab)
        }
        val pending = PendingIntent.getActivity(
            applicationContext,
            requestCode,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setSmallIcon(R.drawable.ic_homeserver_mark)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        nm.notify(notificationId, notification)
    }

    companion object {
        const val CHANNEL_DOCKER = "hearth_docker_updates"
        const val CHANNEL_DHCP = "hearth_dhcp_new"
        const val CHANNEL_NODES = "hearth_node_alerts"
        private const val NOTIF_ID_DOCKER = 4201
        private const val NOTIF_ID_DHCP = 4202
        private const val NOTIF_ID_NODES = 4203
        const val DOCKER_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

        fun canPostNotifications(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED

        internal fun shouldRunDockerCheck(lastCheckMs: Long, nowMs: Long): Boolean =
            lastCheckMs <= 0L || nowMs < lastCheckMs || nowMs - lastCheckMs >= DOCKER_CHECK_INTERVAL_MS

        internal fun diffNewDhcpDevices(
            leases: List<DhcpLeaseItem>,
            knownMacs: Set<String>,
            initialized: Boolean,
            maxKnown: Int = 500,
        ): Pair<List<DhcpLeaseItem>, Set<String>> {
            val normalizedLeases = leases.mapNotNull { lease ->
                val mac = lease.macAddress.trim().uppercase(Locale.ROOT)
                if (mac.isEmpty()) null else mac to lease
            }
            val currentMacs = normalizedLeases.map { it.first }.toSet()
            // Keep most recent MACs first when capping so active devices are never evicted.
            val nextKnown = (currentMacs + knownMacs).take(maxKnown).toSet()
            if (!initialized) return emptyList<DhcpLeaseItem>() to nextKnown
            val fresh = normalizedLeases
                .filter { (mac, _) -> mac !in knownMacs }
                .distinctBy { it.first }
                .map { it.second }
            return fresh to nextKnown
        }

        internal fun diffNewDockerUpdates(
            containers: List<DockerContainerItem>,
            updates: Map<String, ImageUpdateInfo>,
            alreadyNotified: Map<String, String>,
        ): Pair<List<Pair<DockerContainerItem, String>>, Map<String, String>> {
            val fresh = mutableListOf<Pair<DockerContainerItem, String>>()
            val nextMap = mutableMapOf<String, String>()
            for (container in containers) {
                val info = updates[container.id] ?: continue
                when {
                    info.status == ImageUpdateStatus.UPDATE_AVAILABLE && info.remoteDigest.isNotBlank() -> {
                        nextMap[container.name] = info.remoteDigest
                        if (alreadyNotified[container.name] != info.remoteDigest) {
                            fresh += container to info.remoteDigest
                        }
                    }
                    info.status == ImageUpdateStatus.ERROR || info.status == ImageUpdateStatus.UNKNOWN -> {
                        // Preserve prior digest on transient registry errors so recovery does not re-alert.
                        alreadyNotified[container.name]?.let { prev -> nextMap[container.name] = prev }
                    }
                }
            }
            return fresh to nextMap
        }

        internal fun diffOfflineTransitions(
            results: List<DeviceReachability>,
            previouslyOffline: Set<String>,
        ): Pair<List<DeviceReachability>, Set<String>> {
            val configured = results.filter { it.configured }
            if (configured.isEmpty()) return emptyList<DeviceReachability>() to emptySet()
            val offlineNow = configured.filter { !it.online }
            // Treat all configured nodes going offline at once as phone leaving LAN/Tailscale.
            if (configured.size >= 2 && offlineNow.size == configured.size) {
                return emptyList<DeviceReachability>() to previouslyOffline
            }
            val newlyOffline = offlineNow.filter { it.kind.name !in previouslyOffline }
            return newlyOffline to offlineNow.map { it.kind.name }.toSet()
        }
    }
}
