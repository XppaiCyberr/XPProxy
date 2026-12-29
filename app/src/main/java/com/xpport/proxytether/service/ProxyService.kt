package com.xpport.proxytether.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.xpport.proxytether.R
import com.xpport.proxytether.data.SettingsStore
import com.xpport.proxytether.data.UsageStore
import com.xpport.proxytether.proxy.ProxyServer
import com.xpport.proxytether.proxy.ProxyTrafficStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogEntry(
    val id: Long,
    val timestamp: String,
    val message: String,
)

data class ProxyServiceState(
    val isRunning: Boolean = false,
    val isStarting: Boolean = false,
    val httpPort: Int? = null,
    val socksPort: Int? = null,
    val activeConnections: Int = 0,
    val bytesUp: Long = 0L,
    val bytesDown: Long = 0L,
    val unflushedBytesUp: Long = 0L,
    val unflushedBytesDown: Long = 0L,
    val lastError: String? = null,
    val logs: List<LogEntry> = emptyList(),
)

class ProxyService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flushMutex = Mutex()
    private lateinit var settingsStore: SettingsStore
    private lateinit var usageStore: UsageStore

    private var proxyServer: ProxyServer? = null
    private var startJob: Job? = null
    private var monitorJob: Job? = null

    @Volatile
    private var lastFlushedUp: Long = 0L

    @Volatile
    private var lastFlushedDown: Long = 0L

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(applicationContext)
        usageStore = UsageStore(applicationContext)
        Notifications.ensureChannel(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopProxyInternal(clearError = true)
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                startProxyInternal()
                return START_REDELIVER_INTENT
            }
            else -> return START_NOT_STICKY
        }
    }

    private fun startProxyInternal() {
        if (!hasLocalNetworkPermission(this)) {
            val message = getString(R.string.error_local_network_not_granted)
            appendLog(message)
            _state.update {
                it.copy(
                    isRunning = false,
                    isStarting = false,
                    httpPort = null,
                    socksPort = null,
                    lastError = message,
                )
            }
            stopSelf()
            return
        }

        val initialNotification = Notifications.buildRunningNotification(
            context = this,
            httpPort = null,
            socksPort = null,
            activeConnections = 0,
            bytesUp = 0L,
            bytesDown = 0L,
        )
        startForegroundCompat(initialNotification)

        startJob?.cancel()
        startJob = serviceScope.launch {
            flushPendingUsage(proxyServer)
            stopServerAndLocksOnly()
            lastFlushedUp = 0L
            lastFlushedDown = 0L

            _state.update {
                it.copy(
                    isStarting = true,
                    isRunning = false,
                    lastError = null,
                    activeConnections = 0,
                    bytesUp = 0L,
                    bytesDown = 0L,
                    unflushedBytesUp = 0L,
                    unflushedBytesDown = 0L,
                )
            }

            val settings = settingsStore.settingsFlow.first()
            val validationError = settings.validationError()?.message(this@ProxyService)
            if (validationError != null) {
                appendLog("Start aborted: $validationError")
                _state.update {
                    it.copy(isStarting = false, isRunning = false, lastError = validationError)
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }

            var lastUiStatsPushMs = 0L
            var lastActiveConnections = -1
            val server = ProxyServer(
                config = settings.toServerConfig(),
                onLog = { msg -> appendLog(msg) },
                onStatsChanged = { stats ->
                    val now = SystemClock.elapsedRealtime()
                    if (stats.activeConnections != lastActiveConnections || now - lastUiStatsPushMs >= 250L) {
                        lastActiveConnections = stats.activeConnections
                        lastUiStatsPushMs = now
                        _state.update { current ->
                            current.copy(
                                activeConnections = stats.activeConnections,
                                bytesUp = stats.bytesUp,
                                bytesDown = stats.bytesDown,
                                unflushedBytesUp = (stats.bytesUp - lastFlushedUp).coerceAtLeast(0L),
                                unflushedBytesDown = (stats.bytesDown - lastFlushedDown).coerceAtLeast(0L),
                            )
                        }
                    }
                },
            )

            try {
                acquireLocks()
                server.start()
                proxyServer = server

                val httpPort = server.boundHttpPort
                val socksPort = server.boundSocksPort
                _state.update {
                    it.copy(
                        isStarting = false,
                        isRunning = true,
                        httpPort = httpPort,
                        socksPort = socksPort,
                        lastError = null,
                    )
                }
                updateNotification(
                    httpPort = httpPort,
                    socksPort = socksPort,
                    stats = server.currentStats(),
                )
                startNotificationMonitor(server)
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                appendLog("Failed to start proxy: $msg")
                try {
                    server.stop()
                } catch (_: Exception) {
                }
                releaseLocks()
                _state.update {
                    it.copy(
                        isStarting = false,
                        isRunning = false,
                        httpPort = null,
                        socksPort = null,
                        lastError = getString(R.string.error_start_failed, msg),
                    )
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun startNotificationMonitor(server: ProxyServer) {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            var lastStats = ProxyTrafficStats(-1, -1L, -1L)
            var tickCount = 0
            while (isActive && proxyServer === server) {
                val stats = server.currentStats()
                if (stats != lastStats) {
                    lastStats = stats
                    _state.update { current ->
                        current.copy(
                            activeConnections = stats.activeConnections,
                            bytesUp = stats.bytesUp,
                            bytesDown = stats.bytesDown,
                            unflushedBytesUp = (stats.bytesUp - lastFlushedUp).coerceAtLeast(0L),
                            unflushedBytesDown = (stats.bytesDown - lastFlushedDown).coerceAtLeast(0L),
                        )
                    }
                    updateNotification(
                        httpPort = server.boundHttpPort,
                        socksPort = server.boundSocksPort,
                        stats = stats,
                    )
                }
                tickCount++
                if (tickCount % 3 == 0) {
                    flushPendingUsage(server)
                }
                delay(1500L)
            }
        }
    }

    private suspend fun flushPendingUsage(server: ProxyServer?) {
        if (server == null) return
        withContext(NonCancellable) {
            flushMutex.withLock {
                val stats = server.currentStats()
                val deltaUp = (stats.bytesUp - lastFlushedUp).coerceAtLeast(0L)
                val deltaDown = (stats.bytesDown - lastFlushedDown).coerceAtLeast(0L)
                if (deltaUp > 0L || deltaDown > 0L) {
                    try {
                        usageStore.recordTraffic(deltaUp, deltaDown)
                        lastFlushedUp += deltaUp
                        lastFlushedDown += deltaDown
                        _state.update { current ->
                            current.copy(
                                unflushedBytesUp = (current.bytesUp - lastFlushedUp).coerceAtLeast(0L),
                                unflushedBytesDown = (current.bytesDown - lastFlushedDown).coerceAtLeast(0L),
                            )
                        }
                    } catch (_: Exception) {
                        // Retry on next flush cycle.
                    }
                }
            }
        }
    }

    private fun updateNotification(
        httpPort: Int?,
        socksPort: Int?,
        stats: ProxyTrafficStats,
    ) {
        val notification = Notifications.buildRunningNotification(
            context = this,
            httpPort = httpPort,
            socksPort = socksPort,
            activeConnections = stats.activeConnections,
            bytesUp = stats.bytesUp,
            bytesDown = stats.bytesDown,
        )
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(Notifications.NOTIFICATION_ID, notification)
    }

    private fun stopProxyInternal(clearError: Boolean) {
        startJob?.cancel()
        startJob = null
        val activeServer = proxyServer
        stopServerAndLocksOnly()
        if (activeServer != null) {
            runBlocking(Dispatchers.IO) {
                flushPendingUsage(activeServer)
            }
        }
        lastFlushedUp = 0L
        lastFlushedDown = 0L
        _state.update { current ->
            current.copy(
                isRunning = false,
                isStarting = false,
                httpPort = null,
                socksPort = null,
                activeConnections = 0,
                unflushedBytesUp = 0L,
                unflushedBytesDown = 0L,
                lastError = if (clearError) null else current.lastError,
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopServerAndLocksOnly() {
        monitorJob?.cancel()
        monitorJob = null
        proxyServer?.let { server ->
            proxyServer = null
            try {
                server.stop()
            } catch (_: Exception) {
            }
        }
        releaseLocks()
    }

    private fun startForegroundCompat(notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                Notifications.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(Notifications.NOTIFICATION_ID, notification)
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && wakeLock == null) {
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "XPProxy::ProxyWakeLock",
                ).apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            appendLog("Wake lock unavailable: ${e.message ?: e.javaClass.simpleName}")
        }

        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null && wifiLock == null) {
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "XPProxy::WifiLock").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (_: Exception) {
            // Wi-Fi lock is best-effort.
        }
    }

    private fun releaseLocks() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        } finally {
            wakeLock = null
        }

        try {
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        } finally {
            wifiLock = null
        }
    }

    override fun onDestroy() {
        val activeServer = proxyServer
        stopServerAndLocksOnly()
        if (activeServer != null) {
            runBlocking(Dispatchers.IO) {
                flushPendingUsage(activeServer)
            }
        }
        serviceScope.cancel()
        _state.update {
            it.copy(
                isRunning = false,
                isStarting = false,
                httpPort = null,
                socksPort = null,
                activeConnections = 0,
                unflushedBytesUp = 0L,
                unflushedBytesDown = 0L,
            )
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.xpport.proxytether.action.START"
        const val ACTION_STOP = "com.xpport.proxytether.action.STOP"

        const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        const val ANDROID_17_API_LEVEL = 37
        private const val MAX_LOG_ENTRIES = 100

        private val _state = MutableStateFlow(ProxyServiceState())
        val state: StateFlow<ProxyServiceState> = _state.asStateFlow()

        private var nextLogId = 0L
        private val logLock = Any()

        fun hasLocalNetworkPermission(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < ANDROID_17_API_LEVEL) return true
            return ContextCompat.checkSelfPermission(
                context,
                PERMISSION_ACCESS_LOCAL_NETWORK,
            ) == PackageManager.PERMISSION_GRANTED
        }

        fun start(context: Context) {
            val intent = Intent(context, ProxyService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ProxyService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun appendLog(message: String) {
            synchronized(logLock) {
                val id = ++nextLogId
                val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
                val entry = LogEntry(id = id, timestamp = ts, message = message)
                _state.update { current ->
                    val updated = buildList(minOf(current.logs.size + 1, MAX_LOG_ENTRIES)) {
                        add(entry)
                        val takeCount = (MAX_LOG_ENTRIES - 1).coerceAtLeast(0)
                        for (i in 0 until minOf(current.logs.size, takeCount)) {
                            add(current.logs[i])
                        }
                    }
                    current.copy(logs = updated)
                }
            }
        }

        fun clearLogs() {
            synchronized(logLock) {
                _state.update { it.copy(logs = emptyList()) }
            }
        }
    }
}
