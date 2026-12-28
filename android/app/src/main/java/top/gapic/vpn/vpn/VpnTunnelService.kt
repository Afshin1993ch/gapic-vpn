package top.gapic.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import top.gapic.vpn.MainActivity
import top.gapic.vpn.R
import top.gapic.vpn.data.ServerRepository
import top.gapic.vpn.model.ServerItem
import java.util.Locale

class VpnTunnelService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "top.gapic.vpn.action.CONNECT"
        const val ACTION_DISCONNECT = "top.gapic.vpn.action.DISCONNECT"
        const val EXTRA_SERVER_JSON = "extra_server_json"
        const val EXTRA_COUNTRY_CODE = "extra_country_code"
        const val EXTRA_EXCLUDE_SERVER_ID = "extra_exclude_server_id"

        const val CHANNEL_ID = "gapic_vpn_channel"
        private const val NOTIFICATION_ID = 1001

        fun startConnect(
            context: Context,
            countryCode: String = "AUTO",
            specificServer: ServerItem? = null,
            excludeServerId: String? = null
        ) {
            val intent = Intent(context, VpnTunnelService::class.java).apply {
                action = ACTION_CONNECT
                putExtra(EXTRA_COUNTRY_CODE, countryCode)
                if (specificServer != null) {
                    putExtra(EXTRA_SERVER_JSON, Gson().toJson(specificServer))
                }
                if (excludeServerId != null) {
                    putExtra(EXTRA_EXCLUDE_SERVER_ID, excludeServerId)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopConnect(context: Context) {
            val intent = Intent(context, VpnTunnelService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            context.startService(intent)
        }
    }

    private val gson = Gson()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var coreController: CoreController? = null
    private var tunInterface: ParcelFileDescriptor? = null
    private var connectJob: Job? = null
    private var statsJob: Job? = null
    private var autoSyncJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var activeServerRef: ServerItem? = null
    private var activeBridgeRef: ServerItem? = null
    private var lastNetworkHandle: Long? = null
    @Volatile
    private var isHotReloading = false

    private val coreCallback = object : CoreCallbackHandler {
        override fun onEmitStatus(p0: Long, p1: String?): Long = 0L
        override fun shutdown(): Long = 0L
        override fun startup(): Long = 0L
    }

    override fun onCreate() {
        super.onCreate()
        ServerRepository.init(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                disconnectAndStop(null)
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val specificJson = intent.getStringExtra(EXTRA_SERVER_JSON)
                val countryCode = intent.getStringExtra(EXTRA_COUNTRY_CODE) ?: "AUTO"
                val excludeId = intent.getStringExtra(EXTRA_EXCLUDE_SERVER_ID)
                startForegroundCompat(buildNotification("در حال اتصال...", "انتخاب بهترین سرور"))
                connectJob?.cancel()
                connectJob = serviceScope.launch {
                    connectFlow(countryCode, specificJson, excludeId)
                }
                return START_STICKY
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    private suspend fun connectFlow(countryCode: String, specificJson: String?, excludeServerId: String? = null) {
        try {
            stopCoreOnly()
            XrayCoreEnv.ensureInit(applicationContext)

            val specificServer = specificJson?.let {
                try {
                    gson.fromJson(it, ServerItem::class.java)
                } catch (_: Exception) {
                    null
                }
            }

            var chosenServer: ServerItem? = specificServer
            var measuredPing: Long? = null

            if (chosenServer == null) {
                VpnStateHolder.setConnecting("در حال بررسی لیست سرورها...")
                var candidates = ServerRepository.getCandidatesForSelection(countryCode, excludeServerId)
                if (candidates.isEmpty()) {
                    ServerRepository.refreshServers()
                    candidates = ServerRepository.getCandidatesForSelection(countryCode, excludeServerId)
                }
                if (candidates.isEmpty()) {
                    disconnectAndStop("هیچ سرور فعالی برای این کشور پیدا نشد. لطفاً لیست را به‌روزرسانی کنید.")
                    return
                }

                VpnStateHolder.setConnecting("در حال تست سریع‌ترین سرور از اینترنت شما...")
                updateNotification("در حال انتخاب سرور...", "تست واقعی پینگ روی ${candidates.take(10).size} سرور")
                val best = ServerRepository.findFastestWorkingServer(candidates, maxCandidates = 10)
                if (best != null) {
                    chosenServer = best.first
                    measuredPing = best.second
                } else {
                    chosenServer = candidates.first()
                    measuredPing = chosenServer.delayMs.takeIf { it > 0 }?.toLong()
                }
            } else {
                VpnStateHolder.setConnecting("در حال اتصال به ${chosenServer.flag} ${chosenServer.name}...", chosenServer)
                measuredPing = ServerRepository.localPings.value[chosenServer.id]?.takeIf { it > 0 }
                    ?: chosenServer.delayMs.takeIf { it > 0 }?.toLong()
            }

            val server = chosenServer ?: run {
                disconnectAndStop("سرور معتبری انتخاب نشد.")
                return
            }
            val bridgeServer = if (!server.isPersonal) ServerRepository.pickCompatibleBridge(server) else null
            val proSettings = ServerRepository.proSettings.value
            val modeLabel = if (bridgeServer != null) " (پل توربو ⚡)" else ""
            VpnStateHolder.setConnecting("راه‌اندازی تونل امن ${server.flag} ${server.name}$modeLabel...", server)

            // Resolve BOTH server & bridge domains BEFORE opening TUN so Xray connects directly without DNS deadlock
            val resolvedIps = XrayConfigBuilder.resolveHostIps(server.host)
            val bridgeIps = bridgeServer?.let { XrayConfigBuilder.resolveHostIps(it.host) }.orEmpty()
            val configJson = XrayConfigBuilder.buildFullTunnelConfig(
                server = server,
                resolvedIps = resolvedIps,
                bridgeServer = bridgeServer,
                bridgeResolvedIps = bridgeIps,
                proSettings = proSettings
            )

            val (vpnDns1, vpnDns2) = when (proSettings.dnsPreset) {
                "GOOGLE" -> "8.8.8.8" to "8.8.4.4"
                "ADGUARD" -> "94.140.14.14" to "94.140.15.15"
                "QUAD9" -> "9.9.9.9" to "149.112.112.112"
                else -> "1.1.1.1" to "1.0.0.1"
            }

            val vpnBuilder = Builder()
                .setSession("${server.flag} ${server.name}")
                .setMtu(1500)
                .addAddress("10.10.10.1", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(vpnDns1)
                .addDnsServer(vpnDns2)

            // Per-app split tunneling: exclude GapicVPN itself + Iranian apps + user-selected bypass apps
            ServerRepository.getBypassedPackages().forEach { pkg ->
                try {
                    vpnBuilder.addDisallowedApplication(pkg)
                } catch (_: Exception) {
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vpnBuilder.setMetered(false)
            }

            val pfd = vpnBuilder.establish()
            if (pfd == null) {
                disconnectAndStop("مجوز VPN توسط اندروید لغو شد. دوباره روی اتصال بزنید.")
                return
            }
            tunInterface = pfd

            val controller = Libv2ray.newCoreController(coreCallback)
            coreController = controller
            controller.startLoop(configJson, pfd.fd)

            if (!controller.isRunning) {
                disconnectAndStop("هسته Xray با این سرور اجرا نشد. سرور دیگری را امتحان کنید.")
                return
            }

            activeServerRef = server
            activeBridgeRef = bridgeServer
            lastNetworkHandle = null
            registerNetworkHandoverCallback()
            val displayServer = if (bridgeServer != null) {
                server.copy(name = "${server.name} · پل توربو ⚡")
            } else {
                server
            }
            VpnStateHolder.setConnected(displayServer, measuredPing)
            GapicTileService.requestUpdate(this)
            updateNotification(
                "متصل · ${displayServer.flag} ${displayServer.name}",
                "${server.protoLabel}${measuredPing?.let { " · ${it}ms" } ?: ""}"
            )
            startStatsLoop(displayServer)
            startLiveAutoRefreshLoop()
        } catch (e: Exception) {
            disconnectAndStop("خطای اتصال: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun startStatsLoop(server: ServerItem) {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            while (isActive) {
                delay(1000L)
                val ctrl = coreController ?: break
                if (!ctrl.isRunning) {
                    disconnectAndStop("ارتباط تونل قطع شد")
                    break
                }
                val raw = try {
                    ctrl.queryAllOutboundTrafficStats()
                } catch (_: Exception) {
                    ""
                }
                var up = 0L
                var down = 0L
                if (raw.isNotBlank()) {
                    raw.split(";").forEach { entry ->
                        val parts = entry.split(",")
                        if (parts.size == 3 && parts[0] == "proxy") {
                            val v = parts[2].toLongOrNull() ?: 0L
                            if (parts[1] == "uplink") up += v
                            if (parts[1] == "downlink") down += v
                        }
                    }
                }
                VpnStateHolder.updateTraffic(up, down)
                if (up > 0 || down > 0) {
                    updateNotification(
                        "متصل · ${server.flag} ${server.name}",
                        "↓ ${formatSpeed(down)}   ↑ ${formatSpeed(up)}"
                    )
                }
            }
        }
    }

    private fun registerNetworkHandoverCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        unregisterNetworkCallback()
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    try {
                        setUnderlyingNetworks(arrayOf(network))
                    } catch (_: Exception) {
                    }
                    val handle = network.networkHandle
                    val prev = lastNetworkHandle
                    lastNetworkHandle = handle
                    // Recover automatically after phone calls or Wi-Fi <-> 4.5G handover!
                    if (prev != null && prev != handle && ServerRepository.proSettings.value.autoCallRecovery) {
                        serviceScope.launch {
                            delay(1500L)
                            recoverTunnelAfterHandover()
                        }
                    }
                }

                override fun onLost(network: Network) {
                    try {
                        setUnderlyingNetworks(null)
                    } catch (_: Exception) {
                    }
                }
            }
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        } catch (_: Exception) {
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private suspend fun recoverTunnelAfterHandover() {
        if (isHotReloading) return
        val ctrl = coreController ?: return
        val pfd = tunInterface ?: return
        val srv = activeServerRef ?: return
        if (!ctrl.isRunning) return

        // Quick probe through current core — if still alive, no reload needed!
        val aliveMs = try {
            ctrl.measureDelay("http://www.gstatic.com/generate_204")
        } catch (_: Exception) {
            -1L
        }
        if (aliveMs > 0L) return

        isHotReloading = true
        try {
            Log.i("GapicVPN", "Network handover detected stale tunnel — hot-reloading Xray core in place")
            val bridge = activeBridgeRef
            val resolvedIps = XrayConfigBuilder.resolveHostIps(srv.host)
            val bridgeIps = bridge?.let { XrayConfigBuilder.resolveHostIps(it.host) }.orEmpty()
            val configJson = XrayConfigBuilder.buildFullTunnelConfig(
                server = srv,
                resolvedIps = resolvedIps,
                bridgeServer = bridge,
                bridgeResolvedIps = bridgeIps,
                proSettings = ServerRepository.proSettings.value
            )
            try {
                ctrl.stopLoop()
            } catch (_: Exception) {
            }
            delay(150L)
            ctrl.startLoop(configJson, pfd.fd)
            Log.i("GapicVPN", "Hot-reload complete; running=${ctrl.isRunning}")
        } catch (e: Exception) {
            Log.w("GapicVPN", "Hot-reload error: ${e.message}")
        } finally {
            isHotReloading = false
        }
    }

    private fun startLiveAutoRefreshLoop() {
        autoSyncJob?.cancel()
        autoSyncJob = serviceScope.launch {
            delay(3000L)
            while (isActive) {
                val intervalMin = ServerRepository.getRefreshIntervalMinutes().coerceAtLeast(5L)
                val lastEpoch = ServerRepository.payload.value?.updatedEpoch ?: 0L
                val ageMin = (System.currentTimeMillis() / 1000L - lastEpoch) / 60L
                if (ageMin >= intervalMin) {
                    ServerRepository.refreshServers()
                }
                val subEpoch = ServerRepository.personalSubInfo.value?.updatedEpoch ?: 0L
                val subAgeMin = (System.currentTimeMillis() / 1000L - subEpoch) / 60L
                if (subEpoch > 0L && subAgeMin >= 30L) {
                    ServerRepository.refreshPersonalSubscription()
                }
                delay(intervalMin * 60_000L)
            }
        }
    }

    private fun stopCoreOnly() {
        statsJob?.cancel()
        statsJob = null
        autoSyncJob?.cancel()
        autoSyncJob = null
        unregisterNetworkCallback()

        val ctrl = coreController
        coreController = null
        if (ctrl != null) {
            try {
                if (ctrl.isRunning) {
                    ctrl.stopLoop()
                }
            } catch (_: Exception) {
            }
        }

        val pfd = tunInterface
        tunInterface = null
        if (pfd != null) {
            try {
                Thread.sleep(100)
                pfd.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun disconnectAndStop(errorMessage: String?) {
        connectJob?.cancel()
        connectJob = null
        activeServerRef = null
        activeBridgeRef = null
        stopCoreOnly()
        VpnStateHolder.setDisconnected(errorMessage)
        GapicTileService.requestUpdate(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
        stopSelf()
    }

    override fun onRevoke() {
        disconnectAndStop(null)
        super.onRevoke()
    }

    override fun onDestroy() {
        stopCoreOnly()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "وضعیت اتصال گپیک VPN",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "نمایش وضعیت اتصال و سرعت لحظه‌ای VPN"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(title: String, subtitle: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.notify(NOTIFICATION_ID, buildNotification(title, subtitle))
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(title: String, subtitle: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectIntent = Intent(this, VpnTunnelService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPending = PendingIntent.getService(
            this,
            1,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_notification)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, "قطع اتصال", disconnectPending)
            .build()
    }

    private fun formatSpeed(bytesPerSec: Long): String {
        return when {
            bytesPerSec >= 1_048_576 -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_048_576.0)
            bytesPerSec >= 1_024 -> String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1_024.0)
            else -> "$bytesPerSec B/s"
        }
    }
}
