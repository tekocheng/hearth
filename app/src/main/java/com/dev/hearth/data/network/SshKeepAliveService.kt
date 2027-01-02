package com.dev.hearth.data.network

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dev.hearth.MainActivity
import com.dev.hearth.R
import com.dev.hearth.data.model.SshKnownHost
import com.dev.hearth.data.model.SshTerminalState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * Process-scoped holder keeping the active SSH session alive across app switches and Activity recreations.
 */
object SshSessionHub {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // Serialize SSH writes so rapid keystrokes and shortcut taps always arrive in order.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val writeDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val client = ArmbianSshClient()
    private val buffer = TerminalTextBuffer()
    private val sessionLock = Any()
    private val flushScheduled = AtomicBoolean(false)
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var activeSession: SshLiveSession? = null
    @Volatile
    private var connectJob: Job? = null

    private val _state = MutableStateFlow(SshTerminalState())
    val state: StateFlow<SshTerminalState> = _state.asStateFlow()

    @Volatile
    var pendingInitialCommand: String? = null
        private set

    fun bindContext(context: Context) {
        appContext = context.applicationContext
    }

    private fun flushBufferNow() {
        flushScheduled.set(false)
        val (text, runs) = synchronized(buffer) {
            buffer.snapshot() to buffer.snapshotStyled()
        }
        _state.update { it.copy(output = text, styledOutput = runs) }
    }

    fun connect(
        target: SshTarget,
        credentials: SshCredentials,
        knownHost: SshKnownHost?,
        initialCommand: String?,
        onTrustRequired: (HostKeyTrustRequiredException) -> Unit,
    ) {
        val prevSession: SshLiveSession?
        val prevState = _state.value
        val job: Job
        synchronized(sessionLock) {
            connectJob?.cancel()
            prevSession = activeSession
            pendingInitialCommand = initialCommand
            _state.update {
                it.copy(
                    connecting = true,
                    awaitingTrust = false,
                    error = null,
                )
            }
            job = scope.launch {
                val myJob = coroutineContext[Job]
                try {
                    // Connect and verify TOFU before closing the existing session so a canceled trust prompt keeps it alive.
                    val live = client.openInteractiveSession(target, credentials, knownHost, initialCommand)
                    val accepted = synchronized(sessionLock) {
                        if (connectJob !== myJob) {
                            false
                        } else {
                            activeSession = live
                            synchronized(buffer) { buffer.clear() }
                            flushScheduled.set(false)
                            _state.value = SshTerminalState(
                                targetLabel = target.display,
                                initialCommand = initialCommand,
                                connecting = false,
                                connected = true,
                                awaitingTrust = false,
                                output = "",
                                styledOutput = emptyList(),
                                error = null,
                            )
                            true
                        }
                    }
                    if (!accepted) {
                        live.close()
                        return@launch
                    }
                    prevSession?.close()
                    if (synchronized(sessionLock) { activeSession === live }) {
                        appContext?.let { SshKeepAliveService.start(it, target.display) }
                    }
                    live.startReading(
                        onChunk = { chunk ->
                            if (synchronized(sessionLock) { activeSession === live }) {
                                synchronized(buffer) { buffer.append(chunk) }
                                // Coalesce rapid SSH output so heavy logs do not rebuild 800 styled lines per 4 KB chunk.
                                if (flushScheduled.compareAndSet(false, true)) {
                                    scope.launch {
                                        delay(40L)
                                        flushBufferNow()
                                    }
                                }
                            }
                        },
                        onClosed = { err ->
                            val cleared = synchronized(sessionLock) {
                                if (activeSession === live) {
                                    activeSession = null
                                    true
                                } else {
                                    false
                                }
                            }
                            if (cleared) {
                                flushBufferNow()
                                _state.update {
                                    it.copy(
                                        connecting = false,
                                        connected = false,
                                        error = err?.message,
                                    )
                                }
                                appContext?.let(SshKeepAliveService::stop)
                            }
                        },
                    )
                } catch (_: CancellationException) {
                    // Superseded by a newer connect or explicit disconnect.
                } catch (trust: HostKeyTrustRequiredException) {
                    val isCurrent = synchronized(sessionLock) { connectJob === myJob }
                    if (!isCurrent) return@launch
                    val stillAlive = synchronized(sessionLock) { activeSession?.isConnected == true }
                    _state.update {
                        it.copy(
                            connecting = false,
                            connected = stillAlive,
                            awaitingTrust = true,
                        )
                    }
                    onTrustRequired(trust)
                } catch (err: Throwable) {
                    val isCurrent = synchronized(sessionLock) { connectJob === myJob }
                    if (!isCurrent) return@launch
                    val stillAlive = synchronized(sessionLock) { activeSession?.isConnected == true }
                    _state.update {
                        it.copy(
                            targetLabel = if (stillAlive) prevState.targetLabel else target.display,
                            connecting = false,
                            connected = stillAlive,
                            awaitingTrust = false,
                            error = err.message ?: "Failed to open SSH session.",
                        )
                    }
                }
            }
            connectJob = job
        }
    }

    fun sendRaw(bytes: ByteArray) {
        val session = synchronized(sessionLock) { activeSession } ?: return
        scope.launch(writeDispatcher) {
            runCatching { session.sendBytes(bytes) }.onFailure { err ->
                val cleared = synchronized(sessionLock) {
                    if (activeSession === session) {
                        activeSession = null
                        true
                    } else {
                        false
                    }
                }
                if (cleared) {
                    session.close()
                    _state.update { it.copy(connected = false, error = err.message) }
                    appContext?.let(SshKeepAliveService::stop)
                }
            }
        }
    }

    fun clearOutput() {
        synchronized(buffer) { buffer.clear() }
        flushBufferNow()
    }

    fun markTrustDismissed(message: String) {
        _state.update { it.copy(awaitingTrust = false, error = message) }
    }

    fun clearAwaitingTrust() {
        _state.update { it.copy(awaitingTrust = false) }
    }

    fun disconnect(stopService: Boolean = true) {
        val oldJob: Job?
        val oldSession: SshLiveSession?
        synchronized(sessionLock) {
            oldJob = connectJob
            connectJob = null
            oldSession = activeSession
            activeSession = null
            pendingInitialCommand = null
        }
        oldJob?.cancel()
        // Close JSch socket off the main thread to avoid NetworkOnMainThreadException and UI stalls.
        oldSession?.let { s -> scope.launch { s.close() } }
        _state.update {
            it.copy(
                connecting = false,
                connected = false,
                awaitingTrust = false,
            )
        }
        if (stopService) {
            appContext?.let(SshKeepAliveService::stop)
        }
    }
}

class SshKeepAliveService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                SshSessionHub.disconnect(stopService = false)
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val target = intent.getStringExtra(EXTRA_TARGET).orEmpty().ifBlank { "Armbian" }
                ensureChannel()
                val notification = buildNotification(target)
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        startForeground(
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                }.onFailure {
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (!SshSessionHub.state.value.connected) {
                    stopForegroundCompat()
                    stopSelf()
                    return START_NOT_STICKY
                }
                acquireWakeLock()
            }
            else -> {
                stopForegroundCompat()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hearth:ssh_keepalive").apply {
            setReferenceCounted(false)
            // Bound lock duration so a stuck service cannot drain battery indefinitely.
            acquire(MAX_WAKELOCK_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Active SSH session",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps the SSH terminal session alive when switching apps."
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(target: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TERMINAL, true)
        }
        val openPending = PendingIntent.getActivity(
            this,
            1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val disconnectIntent = Intent(this, SshKeepAliveService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPending = PendingIntent.getService(
            this,
            2,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_homeserver_mark)
            .setContentTitle("SSH connected")
            .setContentText(target)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPending)
            .addAction(0, "Disconnect", disconnectPending)
            .build()
    }

    companion object {
        const val EXTRA_OPEN_TERMINAL = "extra_open_terminal"
        private const val EXTRA_TARGET = "extra_target"
        private const val ACTION_START = "com.dev.hearth.SSH_START"
        private const val ACTION_DISCONNECT = "com.dev.hearth.SSH_DISCONNECT"
        private const val CHANNEL_ID = "hearth_ssh_active"
        private const val NOTIFICATION_ID = 4101
        private const val MAX_WAKELOCK_MS = 6L * 60L * 60L * 1000L

        fun start(context: Context, target: String) {
            val intent = Intent(context, SshKeepAliveService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TARGET, target)
            }
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, SshKeepAliveService::class.java)) }
        }
    }
}
