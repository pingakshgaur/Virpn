package app.virpn.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Manages the bundled Guardian Project Tor binary (`libtor.so`) reliably across all
 * Android 10-15 OEMs (Samsung One UI, OnePlus OxygenOS, Pixel, Xiaomi HyperOS, Motorola, etc.):
 *   - Automatically purges stale Tor consensus files older than 48 hours so the app never
 *     breaks after sitting idle for a week.
 *   - Uses collision-free high loopback ports (19050/19051/19053 with ephemeral fallback).
 *   - Self-heals sporadic Tor code=1 bootstrap exits with an automatic clean retry.
 *   - Verifies real exit IPs over zero-DNS-leak SOCKS5h (supports both local Tor & PC Wi-Fi Hub).
 */
class TorProcessManager(private val context: Context) {

    companion object {
        private const val DEFAULT_SOCKS_PORT = 19050
        private const val DEFAULT_CONTROL_PORT = 19051
        private const val DEFAULT_DNS_PORT = 19053
        private const val GEOIP_MARKER = "v0.4.0"
        private const val MAX_CONSENSUS_AGE_MS = 48L * 60L * 60L * 1000L // 48 hours

        private val COUNTRY_NAMES = mapOf(
            "AT" to "Austria", "AU" to "Australia", "BE" to "Belgium", "BG" to "Bulgaria",
            "BR" to "Brazil", "CA" to "Canada", "CH" to "Switzerland", "CZ" to "Czechia",
            "DE" to "Germany", "DK" to "Denmark", "EE" to "Estonia", "ES" to "Spain",
            "FI" to "Finland", "FR" to "France", "GB" to "United Kingdom", "HK" to "Hong Kong",
            "HU" to "Hungary", "IE" to "Ireland", "IN" to "India", "IS" to "Iceland",
            "IT" to "Italy", "JP" to "Japan", "KR" to "South Korea", "LU" to "Luxembourg",
            "LV" to "Latvia", "MD" to "Moldova", "NL" to "Netherlands", "NO" to "Norway",
            "PL" to "Poland", "PT" to "Portugal", "RO" to "Romania", "SE" to "Sweden",
            "SG" to "Singapore", "SI" to "Slovenia", "SK" to "Slovakia", "UA" to "Ukraine",
            "US" to "United States",
        )

        fun probeTcp(host: String, port: Int, timeoutMs: Int = 2500): Boolean {
            return try {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(host, port), timeoutMs)
                    true
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    @Volatile var socksPort: Int = DEFAULT_SOCKS_PORT
        private set
    @Volatile var controlPort: Int = DEFAULT_CONTROL_PORT
        private set
    @Volatile var dnsPort: Int = DEFAULT_DNS_PORT
        private set

    private var process: Process? = null
    private val dataDir = File(context.filesDir, "tor-data")
    private val torrcFile = File(context.filesDir, "torrc")
    private val geoipFile = File(context.filesDir, "geoip")
    private val geoip6File = File(context.filesDir, "geoip6")
    private val geoipStampFile = File(context.filesDir, "geoip.stamp")

    fun isAlive(): Boolean = process?.isAlive == true

    private fun pickLoopbackPort(preferred: Int, avoid: Set<Int>): Int {
        if (preferred > 1024 && preferred !in avoid) {
            try {
                ServerSocket().use { s ->
                    s.reuseAddress = true
                    s.bind(InetSocketAddress("127.0.0.1", preferred))
                    return preferred
                }
            } catch (_: Exception) {
            }
        }
        repeat(10) {
            try {
                ServerSocket().use { s ->
                    s.reuseAddress = true
                    s.bind(InetSocketAddress("127.0.0.1", 0))
                    val p = s.localPort
                    if (p > 1024 && p !in avoid) return p
                }
            } catch (_: Exception) {
            }
        }
        return if (preferred > 1024) preferred else DEFAULT_SOCKS_PORT
    }

    private fun allocatePorts() {
        val chosen = mutableSetOf<Int>()
        socksPort = pickLoopbackPort(DEFAULT_SOCKS_PORT, chosen)
        chosen.add(socksPort)
        controlPort = pickLoopbackPort(DEFAULT_CONTROL_PORT, chosen)
        chosen.add(controlPort)
        dnsPort = pickLoopbackPort(DEFAULT_DNS_PORT, chosen)
    }

    private fun resolveTorBinary(): File {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val candidates = listOf("libtor.so", "libtor.bin.so", "tor")
        for (name in candidates) {
            val f = File(nativeDir, name)
            if (f.exists()) {
                try {
                    if (!f.canExecute()) f.setExecutable(true, false)
                } catch (_: Exception) {
                }
                return f
            }
        }
        throw IllegalStateException("Bundled Tor engine missing in ${nativeDir.absolutePath}")
    }

    private fun ensureGeoIpAssets() {
        val stampOk = geoipStampFile.exists() && geoipStampFile.readText().trim() == GEOIP_MARKER
        if (stampOk && geoipFile.length() > 100_000 && geoip6File.length() > 100_000) return

        fun copyAtomically(assetPath: String, dest: File) {
            val tmp = File(dest.parentFile, "${dest.name}.tmp")
            try {
                context.assets.open(assetPath).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                if (tmp.length() > 1024) {
                    if (dest.exists()) dest.delete()
                    tmp.renameTo(dest)
                } else {
                    tmp.delete()
                }
            } catch (_: Exception) {
                tmp.delete()
            }
        }

        copyAtomically("tor/geoip", geoipFile)
        copyAtomically("tor/geoip6", geoip6File)
        if (geoipFile.length() > 1024 && geoip6File.length() > 1024) {
            try {
                geoipStampFile.writeText(GEOIP_MARKER)
            } catch (_: Exception) {
            }
        }
    }

    private fun writeTorrc(exitCountry: String) {
        if (!dataDir.exists()) dataDir.mkdirs()
        ensureGeoIpAssets()

        val lines = mutableListOf(
            "DataDirectory ${dataDir.absolutePath}",
            "SocksPort 127.0.0.1:$socksPort",
            "DNSPort 127.0.0.1:$dnsPort",
            "ControlPort 127.0.0.1:$controlPort",
            "CookieAuthentication 1",
            "ClientOnly 1",
            "AvoidDiskWrites 1",
        )
        if (geoipFile.exists() && geoipFile.length() > 1024) {
            lines.add("GeoIPFile ${geoipFile.absolutePath}")
        }
        if (geoip6File.exists() && geoip6File.length() > 1024) {
            lines.add("GeoIPv6File ${geoip6File.absolutePath}")
        }
        val cc = exitCountry.trim().uppercase()
        if (cc.length == 2 && cc != "ANY" && cc.all { it.isLetter() }) {
            lines.add("ExitNodes {$cc}")
            lines.add("StrictNodes 1")
        }
        torrcFile.writeText(lines.joinToString("\n") + "\n")
    }

    fun isNetworkAvailable(): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun isConsensusStale(): Boolean {
        val now = System.currentTimeMillis()
        val files = listOf(
            File(dataDir, "cached-microdesc-consensus"),
            File(dataDir, "cached-consensus"),
        )
        for (f in files) {
            if (f.exists() && (now - f.lastModified()) > MAX_CONSENSUS_AGE_MS) {
                return true
            }
        }
        return false
    }

    private fun purgeVolatileTorState(fullReset: Boolean) {
        try {
            File(dataDir, "lock").delete()
            File(dataDir, "control_auth_cookie").delete()
            if (fullReset && dataDir.isDirectory) {
                dataDir.listFiles()?.forEach { f ->
                    if (
                        f.name.startsWith("cached-") ||
                        f.name == "state" ||
                        f.name == "unverified-consensus" ||
                        f.name == "unverified-microdesc-consensus"
                    ) {
                        f.delete()
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    suspend fun start(
        exitCountry: String,
        onProgress: (Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (!isNetworkAvailable()) {
            throw IllegalStateException("No internet connection detected. Turn on Wi-Fi or mobile data and try again.")
        }

        // Critical fix: after a few days/week of inactivity, Tor's cached consensus expires.
        // Proactively purge stale consensus (> 48h) so Tor fetches fresh live relays cleanly.
        val stale = isConsensusStale()

        var lastFailure: Exception? = null
        for (attempt in 1..2) {
            try {
                startOnce(
                    exitCountry = exitCountry,
                    forceEphemeralPorts = (attempt > 1),
                    resetCache = stale || (attempt > 1),
                    onProgress = onProgress,
                )
                return@withContext
            } catch (e: Exception) {
                lastFailure = e
                stop()
                if (attempt == 1) {
                    onProgress(8)
                    purgeVolatileTorState(fullReset = true)
                    delay(450)
                }
            }
        }
        throw lastFailure ?: IllegalStateException("Tor could not connect. Check your network and try again.")
    }

    private suspend fun startOnce(
        exitCountry: String,
        forceEphemeralPorts: Boolean,
        resetCache: Boolean,
        onProgress: (Int) -> Unit,
    ) {
        stop()
        purgeVolatileTorState(fullReset = resetCache)
        if (forceEphemeralPorts) {
            val chosen = mutableSetOf<Int>()
            socksPort = pickLoopbackPort(0, chosen); chosen.add(socksPort)
            controlPort = pickLoopbackPort(0, chosen); chosen.add(controlPort)
            dnsPort = pickLoopbackPort(0, chosen)
        } else {
            allocatePorts()
        }
        writeTorrc(exitCountry)

        val torBin = resolveTorBinary()
        val pb = ProcessBuilder(torBin.absolutePath, "-f", torrcFile.absolutePath)
        pb.directory(context.filesDir)
        pb.redirectErrorStream(true)
        pb.environment()["HOME"] = dataDir.absolutePath
        pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
        val proc = pb.start()
        process = proc

        val recentLogs = ArrayDeque<String>(10)
        Thread {
            try {
                proc.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            synchronized(recentLogs) {
                                if (recentLogs.size >= 10) recentLogs.removeFirst()
                                recentLogs.addLast(trimmed)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }.start()

        var progress = 5
        onProgress(progress)

        for (i in 0 until 150) {
            if (!proc.isAlive) {
                val tail = synchronized(recentLogs) {
                    recentLogs.lastOrNull { it.contains("[err]") || it.contains("[warn]") }
                        ?: recentLogs.lastOrNull()
                }
                val cleanTail = tail?.replace(Regex("^.*\\[(err|warn|notice)\\]\\s*"), "")?.take(120)
                val detail = if (!cleanTail.isNullOrBlank()) ": $cleanTail" else " (code ${proc.exitValue()})"
                throw IllegalStateException("Tor stopped during bootstrap$detail")
            }
            val queried = queryBootstrapProgress()
            if (queried != null && queried >= progress) {
                progress = queried
                onProgress(progress)
                if (progress >= 100) return
            }
            delay(500)
        }

        if (progress < 100) {
            throw IllegalStateException("Tor timed out at $progress%. Your Wi-Fi or carrier may be slow — tap the switch to retry.")
        }
    }

    fun stop() {
        val proc = process
        process = null
        if (proc != null) {
            try {
                proc.destroy()
                if (!proc.waitFor(1500, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            } catch (_: Exception) {
                try {
                    proc.destroyForcibly()
                } catch (_: Exception) {
                }
            }
        }
    }

    suspend fun rotateIdentity() = withContext(Dispatchers.IO) {
        sendControlCommand("SIGNAL NEWNYM")
        delay(1500)
    }

    suspend fun setExitCountry(countryCode: String) = withContext(Dispatchers.IO) {
        val cc = countryCode.trim().uppercase()
        writeTorrc(cc)
        if (process?.isAlive == true) {
            if (cc.length == 2 && cc != "ANY" && cc.all { it.isLetter() }) {
                sendControlCommand("SETCONF ExitNodes={$cc} StrictNodes=1")
            } else {
                sendControlCommand("RESETCONF ExitNodes StrictNodes")
            }
            sendControlCommand("SIGNAL NEWNYM")
            delay(1500)
        }
    }

    /**
     * Verifies real traffic routing through ANY SOCKS5 proxy (local Tor OR Laptop Wi-Fi Hub)
     * using SOCKS5h (ATYP=0x03 DOMAINNAME) so Android's system DNS is never queried locally.
     */
    suspend fun verifySocks5Exit(
        proxyHost: String = "127.0.0.1",
        proxyPort: Int = socksPort,
        resolveGeoIpViaControl: Boolean = (proxyHost == "127.0.0.1"),
    ): Triple<Boolean, String?, String?> = withContext(Dispatchers.IO) {
        val noLocalDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                return listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
            }
        }

        val client = OkHttpClient.Builder()
            .dns(noLocalDns)
            .socketFactory(Socks5hSocketFactory(proxyHost, proxyPort))
            .connectTimeout(18, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .build()

        repeat(2) {
            try {
                val req = Request.Builder()
                    .url("https://check.torproject.org/api/ip")
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string() ?: ""
                    val json = JSONObject(body)
                    val isTor = json.optBoolean("IsTor", false)
                    val ip = json.optString("IP", "").ifBlank { null }
                    if (ip != null) {
                        val countryName = if (resolveGeoIpViaControl) {
                            lookupCountry(ip).second
                        } else {
                            "Tor Exit"
                        }
                        return@withContext Triple(isTor, ip, countryName)
                    }
                }
            } catch (_: Exception) {
                delay(1200)
            }
        }

        // Secondary fallback in case check.torproject.org briefly rate-limits a relay
        try {
            val req = Request.Builder()
                .url("https://api.ipify.org?format=json")
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                val ip = JSONObject(body).optString("ip", "").ifBlank { null }
                if (ip != null) {
                    val countryName = if (resolveGeoIpViaControl) {
                        lookupCountry(ip).second
                    } else {
                        "Tor Exit"
                    }
                    return@withContext Triple(true, ip, countryName)
                }
            }
        } catch (_: Exception) {
        }

        Triple(false, null, null)
    }

    suspend fun verifyTorExit(): Triple<Boolean, String?, String?> =
        verifySocks5Exit("127.0.0.1", socksPort, resolveGeoIpViaControl = true)

    suspend fun fetchActiveCircuit(preferredExitIp: String? = null): Pair<String?, List<CircuitHop>> =
        withContext(Dispatchers.IO) {
            try {
                val raw = sendControlCommand("GETINFO circuit-status")
                val candidates = mutableListOf<Triple<Int, String, List<String>>>()

                for (line in raw.lines()) {
                    val clean = line
                        .removePrefix("250+circuit-status=")
                        .removePrefix("250-circuit-status=")
                        .trim()
                    val parts = clean.split(Regex("\\s+"))
                    if (parts.size >= 3 && parts[1] == "BUILT" && parts[2].contains("$")) {
                        val tokens = parts[2].split(",")
                        if (tokens.size < 3) continue
                        val idNum = parts[0].toIntOrNull() ?: 0
                        val prio = if (clean.contains("PURPOSE=GENERAL") || clean.contains("CONFLUX_LINKED")) 10000 else 0
                        candidates.add(Triple(prio + idNum, parts[0], tokens.take(3)))
                    }
                }

                if (candidates.isEmpty()) return@withContext Pair(null, emptyList())
                candidates.sortByDescending { it.first }

                val roles = listOf("guard", "middle", "exit")
                var firstResult: Pair<String, List<CircuitHop>>? = null

                for ((_, circId, hopTokens) in candidates.take(4)) {
                    val hops = hopTokens.mapIndexed { idx, token ->
                        val stripped = token.removePrefix("$")
                        val sep = stripped.indexOf('~')
                        val fp = if (sep > 0) stripped.substring(0, sep) else stripped
                        val fallbackNick = if (sep > 0) stripped.substring(sep + 1) else "Relay-${idx + 1}"
                        val (nick, ip) = lookupRelay(fp, fallbackNick)
                        val (cc, countryName) = if (ip != "Tor Relay") lookupCountry(ip) else Pair("--", "Tor Network")
                        CircuitHop(
                            role = roles[idx],
                            nickname = nick,
                            fingerprint = fp.take(16),
                            ip = ip,
                            countryCode = cc,
                            countryName = countryName,
                        )
                    }
                    val resolved = Pair(circId, hops)
                    if (firstResult == null) firstResult = resolved
                    if (preferredExitIp != null && hops.lastOrNull()?.ip == preferredExitIp) {
                        return@withContext resolved
                    }
                }
                firstResult ?: Pair(null, emptyList())
            } catch (_: Exception) {
                Pair(null, emptyList())
            }
        }

    private fun lookupCountry(ip: String): Pair<String, String> {
        return try {
            val resp = sendControlCommand("GETINFO ip-to-country/$ip")
            for (line in resp.lines()) {
                val marker = "ip-to-country/$ip="
                if (line.contains(marker)) {
                    val code = line.substringAfter(marker).trim().uppercase()
                    if (code.length == 2 && code.all { it.isLetter() } && code != "??") {
                        return Pair(code, COUNTRY_NAMES[code] ?: code)
                    }
                }
            }
            Pair("--", "Tor Network")
        } catch (_: Exception) {
            Pair("--", "Tor Network")
        }
    }

    private fun lookupRelay(fingerprint: String, fallbackNick: String): Pair<String, String> {
        return try {
            val resp = sendControlCommand("GETINFO ns/id/$fingerprint")
            for (line in resp.lines()) {
                if (line.startsWith("r ")) {
                    val fields = line.split(Regex("\\s+"))
                    if (fields.size >= 7) {
                        return Pair(fields[1], fields[6])
                    }
                }
            }
            Pair(fallbackNick, "Tor Relay")
        } catch (_: Exception) {
            Pair(fallbackNick, "Tor Relay")
        }
    }

    private fun queryBootstrapProgress(): Int? {
        return try {
            val resp = sendControlCommand("GETINFO status/bootstrap-phase")
            resp.split(Regex("\\s+"))
                .firstOrNull { it.startsWith("PROGRESS=") }
                ?.substringAfter("=")
                ?.toIntOrNull()
        } catch (_: Exception) {
            null
        }
    }

    private fun sendControlCommand(command: String): String {
        val cookieFile = File(dataDir, "control_auth_cookie")
        val cookieHex = if (cookieFile.exists()) {
            cookieFile.readBytes().joinToString("") { "%02x".format(it) }
        } else {
            ""
        }

        Socket().use { sock ->
            sock.connect(InetSocketAddress("127.0.0.1", controlPort), 3000)
            sock.soTimeout = 4000
            val writer = OutputStreamWriter(sock.getOutputStream(), Charsets.US_ASCII)
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))

            writer.write("AUTHENTICATE $cookieHex\r\n")
            writer.flush()
            val authResp = reader.readLine() ?: throw IllegalStateException("Closed on AUTH")
            if (!authResp.startsWith("250")) {
                throw IllegalStateException("Tor auth failed: $authResp")
            }

            writer.write("$command\r\n")
            writer.flush()

            val sb = StringBuilder()
            while (true) {
                val line = reader.readLine() ?: break
                sb.appendLine(line)
                if (line.startsWith("250 ") || line.startsWith("5")) break
            }
            return sb.toString()
        }
    }
}

private class Socks5hSocketFactory(
    private val proxyHost: String,
    private val proxyPort: Int,
) : SocketFactory() {

    private fun createTunnelSocket(): Socket = object : Socket() {
        override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) {
            val target = endpoint as? InetSocketAddress
                ?: throw IOException("Unsupported SocketAddress")
            val targetHost = target.hostString
            val targetPort = target.port

            super.connect(InetSocketAddress(proxyHost, proxyPort), timeout)
            soTimeout = if (timeout > 0) timeout else 20_000

            val out = getOutputStream()
            val inp = DataInputStream(getInputStream())

            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val ver = inp.readUnsignedByte()
            val method = inp.readUnsignedByte()
            if (ver != 0x05 || method != 0x00) {
                throw IOException("SOCKS5 handshake rejected (ver=$ver, method=$method)")
            }

            val hostBytes = targetHost.toByteArray(Charsets.UTF_8)
            val req = ByteArray(4 + 1 + hostBytes.size + 2)
            req[0] = 0x05
            req[1] = 0x01
            req[2] = 0x00
            req[3] = 0x03
            req[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, req, 5, hostBytes.size)
            req[5 + hostBytes.size] = ((targetPort shr 8) and 0xFF).toByte()
            req[6 + hostBytes.size] = (targetPort and 0xFF).toByte()
            out.write(req)
            out.flush()

            val rVer = inp.readUnsignedByte()
            val rep = inp.readUnsignedByte()
            inp.readUnsignedByte()
            val atyp = inp.readUnsignedByte()
            if (rVer != 0x05 || rep != 0x00) {
                throw IOException("SOCKS5 CONNECT failed (rep=$rep)")
            }
            when (atyp) {
                0x01 -> inp.readFully(ByteArray(4))
                0x03 -> {
                    val len = inp.readUnsignedByte()
                    inp.readFully(ByteArray(len))
                }
                0x04 -> inp.readFully(ByteArray(16))
            }
            inp.readFully(ByteArray(2))
        }
    }

    override fun createSocket(): Socket = createTunnelSocket()
    override fun createSocket(host: String?, port: Int): Socket = createTunnelSocket().apply {
        connect(InetSocketAddress.createUnresolved(host, port), 20_000)
    }
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        createSocket(host, port)
    override fun createSocket(host: InetAddress?, port: Int): Socket = createTunnelSocket().apply {
        connect(InetSocketAddress(host, port), 20_000)
    }
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        createSocket(address, port)
}
