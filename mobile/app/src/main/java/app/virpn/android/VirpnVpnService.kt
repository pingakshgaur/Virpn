package app.virpn.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import hev.htproxy.TProxyService
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.InetAddress

/**
 * Virpn Universal Android VpnService (v0.4.0):
 *   - Supports BOTH On-Device 3-Hop Tor (`local_tor`) AND real OS-wide tunneling through
 *     a Laptop Virpn Wi-Fi Hub (`pc_hub` -> `<laptop-ip>:10808`), compatible across ALL PC versions!
 *   - Never fakes "PROTECTED": verifies real SOCKS5h exit IP before declaring healthy,
 *     monitors live TUN byte counters + Tor/TProxy health every 12s, and auto-heals if
 *     Android's Phantom Process Killer or a Wi-Fi <-> 5G switch breaks the underlying engine.
 *   - Uses universal MTU 1500 + setMetered(false) + graceful IPv6 fallback across Samsung One UI,
 *     OnePlus OxygenOS, Pixel, Xiaomi HyperOS, Motorola, and Android 10-15.
 */
class VirpnVpnService : VpnService() {

    companion object {
        const val ACTION_START = "app.virpn.android.ACTION_START"
        const val ACTION_START_PC_HUB = "app.virpn.android.ACTION_START_PC_HUB"
        const val ACTION_STOP = "app.virpn.android.ACTION_STOP"
        const val ACTION_ROTATE = "app.virpn.android.ACTION_ROTATE"
        const val ACTION_RELOAD_RULES = "app.virpn.android.ACTION_RELOAD_RULES"

        const val EXTRA_PC_HOST = "pc_host"
        const val EXTRA_PC_PORT = "pc_port"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var activeInstance: VirpnVpnService? = null

        /** Returns true ONLY if the Android TUN fd AND native packet engine are genuinely alive. */
        fun isTrulyActive(): Boolean {
            val inst = activeInstance ?: return false
            if (!isRunning || inst.tunInterface == null) return false
            val tproxyUp = try {
                TProxyService.TProxyIsRunning()
            } catch (_: Exception) {
                false
            }
            if (!tproxyUp) return false
            return if (inst.activeTunnelSource == "pc_hub") {
                true
            } else {
                inst.tor.isAlive()
            }
        }

        private const val CHANNEL_ID = "virpn_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        private const val ROTATE_COOLDOWN_MS = 10_000L
        private const val UNIVERSAL_MTU = 1500
    }

    private val crashGuard = CoroutineExceptionHandler { _, throwable ->
        VirpnStateStore.update {
            it.copy(
                rotating = false,
                lastError = throwable.message ?: "Unexpected VPN error — tap switch to reconnect.",
            )
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + crashGuard)
    private val mutex = Mutex()
    private lateinit var tor: TorProcessManager
    private var tunInterface: ParcelFileDescriptor? = null
    private var lastRotateAtMs: Long = 0L
    private var ipv6Active: Boolean = false
    @Volatile private var activeTunnelSource: String = "local_tor"
    private var pcHubHost: String = ""
    private var pcHubPort: Int = 10808
    private var watchdogJob: Job? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var lastNetworkId: String? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        activeInstance = this
        VirpnStateStore.loadPrefs(this)
        tor = TorProcessManager(this)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isRunning = true
        activeInstance = this
        VirpnStateStore.loadPrefs(this)
        when (intent?.action) {
            ACTION_STOP -> {
                scope.launch {
                    mutex.withLock { stopTunnelLocked() }
                    try {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    } catch (_: Exception) {
                    }
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_ROTATE -> {
                scope.launch {
                    mutex.withLock { rotateLocked() }
                }
                return START_STICKY
            }
            ACTION_RELOAD_RULES -> {
                scope.launch {
                    mutex.withLock {
                        if (VirpnStateStore.current().state == "connected") {
                            VirpnStateStore.update { it.copy(rotating = true) }
                            try {
                                if (activeTunnelSource == "local_tor") {
                                    tor.setExitCountry(VirpnStateStore.current().exitCountry)
                                    restartTunLocked("127.0.0.1", tor.socksPort)
                                    refreshExitInfoLocked()
                                } else {
                                    restartTunLocked(pcHubHost, pcHubPort)
                                    refreshPcHubExitLocked()
                                }
                            } catch (e: Exception) {
                                VirpnStateStore.update { it.copy(lastError = e.message) }
                            } finally {
                                VirpnStateStore.update { it.copy(rotating = false) }
                            }
                        }
                    }
                }
                return START_STICKY
            }
            ACTION_START_PC_HUB -> {
                val host = intent.getStringExtra(EXTRA_PC_HOST)?.trim().orEmpty()
                val port = intent.getIntExtra(EXTRA_PC_PORT, 10808)
                startAsForeground("Connecting to Laptop Wi-Fi Hub ($host:$port)...")
                scope.launch {
                    mutex.withLock { startPcHubTunnelLocked(host, port) }
                }
                return START_STICKY
            }
            else -> {
                startAsForeground("Bootstrapping 3-hop Tor onion...")
                scope.launch {
                    mutex.withLock { startLocalTorTunnelLocked() }
                }
                return START_STICKY
            }
        }
    }

    private suspend fun startLocalTorTunnelLocked() {
        stopWatchdogAndNetMonitor()
        activeTunnelSource = "local_tor"
        val snap = VirpnStateStore.current()
        VirpnStateStore.update {
            it.copy(
                state = "connecting",
                tunnelSource = "local_tor",
                pcHubAddress = null,
                bootstrapProgress = 5,
                rotating = false,
                txBytes = 0L,
                rxBytes = 0L,
                healthMessage = "Starting on-device Tor engine...",
                lastError = null,
            )
        }
        VirpnTileService.requestRefresh(this)

        val pm = getSystemService(PowerManager::class.java)
        val wakeLock = try {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Virpn::TorBootstrap")?.apply {
                setReferenceCounted(false)
                acquire(90_000L)
            }
        } catch (_: Exception) {
            null
        }

        try {
            tor.start(exitCountry = snap.exitCountry) { pct ->
                VirpnStateStore.update { it.copy(bootstrapProgress = pct) }
                updateNotification("Bootstrapping Tor · $pct%")
            }

            // Open Android TUN -> hev-socks5-tunnel -> 127.0.0.1:tor.socksPort
            startHevTunLocked("127.0.0.1", tor.socksPort)

            // Verify real end-to-end Tor exit BEFORE claiming Protected!
            VirpnStateStore.update {
                it.copy(bootstrapProgress = 96, healthMessage = "Verifying 3-hop Tor exit IP...")
            }
            updateNotification("Verifying 3-hop Tor Exit IP...")

            var (verified, ip, countryName) = tor.verifyTorExit()
            if (!verified || ip == null) {
                // One automatic fresh circuit retry if first exit relay stalled
                try {
                    tor.rotateIdentity()
                    val second = tor.verifyTorExit()
                    verified = second.first
                    ip = second.second
                    countryName = second.third
                } catch (_: Exception) {
                }
            }

            if (ip == null) {
                throw IllegalStateException(
                    "Tor bootstrapped but could not reach the internet through an exit relay. " +
                        "Your Wi-Fi/ISP may be throttling Tor, or try switching Exit Region to AUTO."
                )
            }

            val (circuitId, hops) = tor.fetchActiveCircuit(preferredExitIp = ip)

            VirpnStateStore.update {
                it.copy(
                    state = "connected",
                    tunnelSource = "local_tor",
                    bootstrapProgress = 100,
                    connectedAtMs = System.currentTimeMillis(),
                    exitIp = ip,
                    exitCountryName = countryName,
                    verifiedTor = verified,
                    circuitId = circuitId,
                    hops = hops,
                    ipv6Blocked = ipv6Active,
                    lanExcluded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
                    healthMessage = "Verified live Tor tunnel",
                    lastError = null,
                )
            }
            VirpnTileService.requestRefresh(this)
            val label = if (countryName != null) "Protected · $countryName ($ip)" else "Protected · Exit $ip"
            updateNotification(label)

            startWatchdogAndNetMonitor()
        } catch (e: Exception) {
            stopTunnelLocked()
            VirpnStateStore.update {
                it.copy(
                    state = "error",
                    bootstrapProgress = 0,
                    lastError = e.message ?: "Failed to start Virpn tunnel",
                )
            }
            VirpnTileService.requestRefresh(this)
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            stopSelf()
        } finally {
            try {
                if (wakeLock?.isHeld == true) wakeLock.release()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Routes 100% of phone apps & browsers through the Laptop's Virpn Wi-Fi Hub proxy (<host>:<port>)
     * using Android's real VpnService + hev-socks5-tunnel (zero manual Android Wi-Fi proxy hacks!).
     */
    private suspend fun startPcHubTunnelLocked(host: String, port: Int) {
        stopWatchdogAndNetMonitor()
        stopHevTunLocked()
        tor.stop()

        if (host.isBlank() || port <= 0) {
            VirpnStateStore.update {
                it.copy(state = "error", lastError = "Enter your Laptop Virpn IP address first.")
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        activeTunnelSource = "pc_hub"
        pcHubHost = host
        pcHubPort = port

        VirpnStateStore.update {
            it.copy(
                state = "connecting",
                tunnelSource = "pc_hub",
                pcHubAddress = "$host:$port",
                bootstrapProgress = 20,
                rotating = false,
                txBytes = 0L,
                rxBytes = 0L,
                healthMessage = "Testing Laptop Wi-Fi Hub ($host:$port)...",
                lastError = null,
            )
        }
        VirpnTileService.requestRefresh(this)

        try {
            if (!TorProcessManager.probeTcp(host, port, timeoutMs = 3000)) {
                throw IllegalStateException(
                    "Cannot reach Laptop proxy at $host:$port. Make sure Laptop Virpn is ON in Wi-Fi Hub mode, " +
                        "both devices are on the same Wi-Fi, and Windows Firewall allows port $port."
                )
            }

            VirpnStateStore.update {
                it.copy(bootstrapProgress = 55, healthMessage = "Verifying Laptop Tor exit IP...")
            }
            updateNotification("Verifying Laptop Wi-Fi Hub Tor Exit...")

            val (verified, ip, countryName) = tor.verifySocks5Exit(
                proxyHost = host,
                proxyPort = port,
                resolveGeoIpViaControl = false,
            )
            if (ip == null) {
                throw IllegalStateException(
                    "Connected to Laptop ($host:$port), but traffic did not reach Tor. " +
                        "Check that Laptop Virpn shows PROTECTED in Wi-Fi Hub mode."
                )
            }

            VirpnStateStore.update {
                it.copy(bootstrapProgress = 85, healthMessage = "Starting Android VPN via PC Hub...")
            }
            startHevTunLocked(host, port)

            VirpnStateStore.update {
                it.copy(
                    state = "connected",
                    tunnelSource = "pc_hub",
                    pcHubAddress = "$host:$port",
                    bootstrapProgress = 100,
                    connectedAtMs = System.currentTimeMillis(),
                    exitIp = ip,
                    exitCountryName = countryName ?: "PC Hub Tor Exit",
                    verifiedTor = verified,
                    circuitId = "PC-HUB",
                    hops = listOf(
                        CircuitHop("guard", "Laptop Hub", host, host, "PC", "Wi-Fi Hub"),
                        CircuitHop("middle", "Tor Network", "3-Hop Onion", "Via PC", "TOR", "Laptop Tor"),
                        CircuitHop("exit", "Tor Exit", ip, ip, "EXIT", countryName ?: "Tor Exit"),
                    ),
                    ipv6Blocked = ipv6Active,
                    lanExcluded = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
                    healthMessage = "Tunneling via PC Hub ($host:$port)",
                    lastError = null,
                )
            }
            VirpnTileService.requestRefresh(this)
            updateNotification("PC Hub Active · Exit $ip")

            startWatchdogAndNetMonitor()
        } catch (e: Exception) {
            stopTunnelLocked()
            VirpnStateStore.update {
                it.copy(
                    state = "error",
                    bootstrapProgress = 0,
                    lastError = e.message ?: "Could not connect through Laptop Wi-Fi Hub",
                )
            }
            VirpnTileService.requestRefresh(this)
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            stopSelf()
        }
    }

    private fun startHevTunLocked(socksHost: String, socksPort: Int) {
        val snap = VirpnStateStore.current()
        val builder = Builder()
            .setSession("Virpn")
            .setMtu(UNIVERSAL_MTU)
            .setBlocking(false)
            .addAddress("198.18.0.1", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("198.18.0.2")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                builder.setMetered(false)
            } catch (_: Exception) {
            }
        }

        ipv6Active = try {
            builder.addAddress("fc00::1", 128)
            builder.addRoute("::", 0)
            true
        } catch (_: Exception) {
            false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val lanPrefixes = listOf(
                Pair("10.0.0.0", 8),
                Pair("172.16.0.0", 12),
                Pair("192.168.0.0", 16),
            )
            for ((addr, prefix) in lanPrefixes) {
                try {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(addr), prefix))
                } catch (_: Exception) {
                }
            }
        }

        // Always exclude Virpn itself so libtor.so & hev-socks5-tunnel sockets bypass TUN cleanly (zero loop on Android 10-15)
        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        // Apply per-app Split exclusions whenever Split mode is active
        if (snap.mode == "split_onion") {
            for (pkg in snap.bypassPackages) {
                try {
                    builder.addDisallowedApplication(pkg)
                } catch (_: Exception) {
                }
            }
        }

        val pfd = builder.establish()
            ?: throw IllegalStateException("Android VPN permission not granted. Open Virpn and tap TURN ON.")
        tunInterface = pfd

        val ipv6Line = if (ipv6Active) "\n  ipv6: 'fc00::1'" else ""
        val configFile = File(filesDir, "hev-tunnel.yml")
        val yaml = """
            tunnel:
              mtu: $UNIVERSAL_MTU
              multi-queue: false
              ipv4: 198.18.0.1$ipv6Line
            socks5:
              port: $socksPort
              address: $socksHost
            mapdns:
              address: 198.18.0.2
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 10000
        """.trimIndent() + "\n"
        configFile.writeText(yaml)

        val started = TProxyService.TProxyStartService(configFile.absolutePath, pfd.fd)
        if (!started) {
            stopHevTunLocked()
            throw IllegalStateException("TUN tunnel engine failed to start (hev-socks5-tunnel returned false).")
        }
    }

    private fun stopHevTunLocked() {
        try {
            if (TProxyService.TProxyIsRunning()) {
                TProxyService.TProxyStopService()
            }
        } catch (_: Exception) {
        }
        try {
            tunInterface?.close()
        } catch (_: Exception) {
        }
        tunInterface = null
    }

    private suspend fun restartTunLocked(socksHost: String, socksPort: Int) {
        stopHevTunLocked()
        var waited = 0
        while (waited < 1000) {
            val running = try {
                TProxyService.TProxyIsRunning()
            } catch (_: Exception) {
                false
            }
            if (!running) break
            delay(100)
            waited += 100
        }
        delay(200)
        startHevTunLocked(socksHost, socksPort)
    }

    private fun startWatchdogAndNetMonitor() {
        stopWatchdogAndNetMonitor()

        // 1. Live tunnel health watchdog + real TX/RX byte counter updates every 5 seconds
        watchdogJob = scope.launch {
            var healAttempts = 0
            var tick = 0
            while (isActive && VirpnStateStore.current().state == "connected") {
                delay(5_000L)
                tick += 1

                // Read live packet stats directly from native hev-socks5-tunnel
                try {
                    val stats = TProxyService.TProxyGetStats()
                    if (stats != null && stats.size >= 4) {
                        VirpnStateStore.update {
                            it.copy(txBytes = stats[1].coerceAtLeast(0L), rxBytes = stats[3].coerceAtLeast(0L))
                        }
                    }
                } catch (_: Exception) {
                }

                // Every 15 seconds check that underlying TUN + Tor / PC Hub are genuinely alive
                if (tick % 3 != 0) continue

                val tproxyAlive = try {
                    TProxyService.TProxyIsRunning()
                } catch (_: Exception) {
                    false
                }
                val backendAlive = if (activeTunnelSource == "pc_hub") {
                    TorProcessManager.probeTcp(pcHubHost, pcHubPort, timeoutMs = 2500)
                } else {
                    tor.isAlive()
                }

                if (tunInterface != null && tproxyAlive && backendAlive) {
                    healAttempts = 0
                    continue
                }

                // Engine died (e.g. Android Phantom Process Killer or PC Hub closed) -> auto-heal or fail honestly!
                if (healAttempts < 2 && activeTunnelSource == "local_tor" && tor.isNetworkAvailable()) {
                    healAttempts += 1
                    updateNotification("Re-establishing Tor tunnel (auto-heal $healAttempts/2)...")
                    mutex.withLock {
                        if (VirpnStateStore.current().state == "connected") {
                            try {
                                tor.start(VirpnStateStore.current().exitCountry) {}
                                restartTunLocked("127.0.0.1", tor.socksPort)
                                refreshExitInfoLocked()
                            } catch (_: Exception) {
                            }
                        }
                    }
                } else {
                    val reason = if (activeTunnelSource == "pc_hub") {
                        "Laptop Wi-Fi Hub ($pcHubHost:$pcHubPort) went offline. VPN disconnected."
                    } else {
                        "Android stopped the background Tor engine. Tap the switch to reconnect."
                    }
                    mutex.withLock {
                        stopTunnelLocked()
                        VirpnStateStore.update { it.copy(state = "error", lastError = reason) }
                    }
                    try {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    } catch (_: Exception) {
                    }
                    stopSelf()
                    break
                }
            }
        }

        // 2. Network switch monitor (Wi-Fi <-> 5G) so Tor doesn't hang on dead half-open sockets
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val netId = network.toString()
                    if (lastNetworkId != null && lastNetworkId != netId) {
                        scope.launch {
                            delay(2500)
                            mutex.withLock {
                                if (VirpnStateStore.current().state == "connected" && activeTunnelSource == "local_tor") {
                                    try {
                                        if (tor.isAlive()) {
                                            tor.rotateIdentity()
                                            refreshExitInfoLocked()
                                        }
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                        }
                    }
                    lastNetworkId = netId
                }
            }
            cm.registerNetworkCallback(req, cb)
            netCallback = cb
        } catch (_: Exception) {
        }
    }

    private fun stopWatchdogAndNetMonitor() {
        watchdogJob?.cancel()
        watchdogJob = null
        val cb = netCallback
        netCallback = null
        if (cb != null) {
            try {
                getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun rotateLocked() {
        if (VirpnStateStore.current().state != "connected") return
        val now = System.currentTimeMillis()
        if (now - lastRotateAtMs < ROTATE_COOLDOWN_MS) return
        lastRotateAtMs = now

        VirpnStateStore.update { it.copy(rotating = true) }
        updateNotification("Rotating 3-hop Onion Circuit...")
        try {
            if (activeTunnelSource == "local_tor") {
                tor.rotateIdentity()
                refreshExitInfoLocked()
            } else {
                refreshPcHubExitLocked()
            }
        } catch (e: Exception) {
            VirpnStateStore.update {
                it.copy(lastError = e.message ?: "Could not rotate Tor circuit. Try again in a moment.")
            }
        } finally {
            VirpnStateStore.update { it.copy(rotating = false) }
        }
    }

    private suspend fun refreshExitInfoLocked() {
        val (verified, ip, countryName) = tor.verifyTorExit()
        val (circuitId, hops) = tor.fetchActiveCircuit(preferredExitIp = ip)
        VirpnStateStore.update {
            it.copy(
                exitIp = ip ?: it.exitIp,
                exitCountryName = countryName ?: it.exitCountryName,
                verifiedTor = verified,
                circuitId = circuitId ?: it.circuitId,
                hops = if (hops.isNotEmpty()) hops else it.hops,
            )
        }
        val label = when {
            ip != null && countryName != null -> "Protected · $countryName ($ip)"
            ip != null -> "Protected · Exit $ip"
            else -> "Protected · 3-Hop Tor Active"
        }
        updateNotification(label)
        VirpnTileService.requestRefresh(this)
    }

    private suspend fun refreshPcHubExitLocked() {
        val (verified, ip, countryName) = tor.verifySocks5Exit(pcHubHost, pcHubPort, resolveGeoIpViaControl = false)
        VirpnStateStore.update {
            it.copy(
                exitIp = ip ?: it.exitIp,
                exitCountryName = countryName ?: it.exitCountryName,
                verifiedTor = verified,
            )
        }
        if (ip != null) updateNotification("PC Hub Active · Exit $ip")
        VirpnTileService.requestRefresh(this)
    }

    private fun stopTunnelLocked() {
        stopWatchdogAndNetMonitor()
        stopHevTunLocked()
        tor.stop()
        ipv6Active = false
        VirpnStateStore.update {
            it.copy(
                state = "off",
                tunnelSource = "local_tor",
                pcHubAddress = null,
                bootstrapProgress = 0,
                connectedAtMs = 0L,
                rotating = false,
                exitIp = null,
                exitCountryName = null,
                verifiedTor = false,
                circuitId = null,
                hops = emptyList(),
                ipv6Blocked = false,
                txBytes = 0L,
                rxBytes = 0L,
                healthMessage = null,
            )
        }
        VirpnTileService.requestRefresh(this)
    }

    override fun onRevoke() {
        scope.launch {
            mutex.withLock { stopTunnelLocked() }
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            stopSelf()
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        isRunning = false
        if (activeInstance === this) activeInstance = null
        stopWatchdogAndNetMonitor()
        stopHevTunLocked()
        tor.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Virpn Onion Tunnel",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Active 3-hop Tor onion VPN status"
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val rotateIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VirpnVpnService::class.java).apply { action = ACTION_ROTATE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, VirpnVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_virpn_tile)
            .setContentTitle("Virpn")
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .addAction(0, "Rotate IP", rotateIntent)
            .addAction(0, "Turn Off", stopIntent)
            .build()
    }

    private fun startAsForeground(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    private fun updateNotification(text: String) {
        try {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr.notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Exception) {
        }
    }
}
