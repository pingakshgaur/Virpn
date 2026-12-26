package app.virpn.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pageReady = false
    private var lastInsets = InsetsPayload(0, 0, 0, 0, false)
    private var pendingPcHub: Pair<String, Int>? = null

    private data class InsetsPayload(
        val topDp: Int,
        val bottomDp: Int,
        val leftDp: Int,
        val rightDp: Int,
        val imeOpen: Boolean,
    )

    private val prefs by lazy { getSharedPreferences("virpn_prefs", Context.MODE_PRIVATE) }

    private val lanHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val vpnConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val hub = pendingPcHub
        pendingPcHub = null
        if (result.resultCode == RESULT_OK) {
            if (hub != null) {
                launchPcHubVpnService(hub.first, hub.second)
            } else {
                launchVpnService()
            }
        } else {
            VirpnStateStore.update {
                it.copy(lastError = "Android VPN permission was declined.")
            }
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        VirpnStateStore.loadPrefs(this)
        reconcileLiveVpnState()
        requestNotifPermissionIfNeeded()

        val initialDark = prefs.getString("theme", "light") == "dark"
        applySystemBars(initialDark)

        webView = WebView(this).apply {
            setBackgroundColor(if (initialDark) Color.parseColor("#09090A") else Color.parseColor("#F4F4F1"))
            overScrollMode = WebView.OVER_SCROLL_NEVER
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.allowFileAccess = true
            settings.useWideViewPort = false
            settings.loadWithOverviewMode = false
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            settings.displayZoomControls = false
            settings.textZoom = 100
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                settings.isAlgorithmicDarkeningAllowed = false
            } else {
                @Suppress("DEPRECATION")
                settings.forceDark = WebSettings.FORCE_DARK_OFF
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    pageReady = true
                    pushInsetsToWebView()
                    pushStateToWebView(VirpnStateStore.current())
                }
            }
            addJavascriptInterface(VirpnJsBridge(), "VirpnNative")
        }

        setContentView(webView)

        ViewCompat.setOnApplyWindowInsetsListener(webView) { _, windowInsets ->
            val sys = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cut = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val gest = windowInsets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val imeVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime()) || ime.bottom > 0

            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            val topDp = (maxOf(sys.top, cut.top) / density).roundToInt()
            val bottomDp = (maxOf(sys.bottom, cut.bottom, gest.bottom) / density).roundToInt()
            val leftDp = (maxOf(sys.left, cut.left) / density).roundToInt()
            val rightDp = (maxOf(sys.right, cut.right) / density).roundToInt()

            lastInsets = InsetsPayload(topDp, bottomDp, leftDp, rightDp, imeVisible)
            pushInsetsToWebView()
            windowInsets
        }
        ViewCompat.requestApplyInsets(webView)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (!pageReady) {
                        finish()
                        return
                    }
                    webView.evaluateJavascript("window.__onBackPressed ? window.__onBackPressed() : false;") { res ->
                        if (res != "true") {
                            isEnabled = false
                            onBackPressedDispatcher.onBackPressed()
                        }
                    }
                }
            },
        )

        webView.loadUrl("file:///android_asset/index.html")

        lifecycleScope.launch {
            VirpnStateStore.state.collectLatest { snap ->
                pushStateToWebView(snap)
            }
        }

        if (intent?.getBooleanExtra("auto_connect", false) == true) {
            requestVpnStart()
        }
    }

    override fun onResume() {
        super.onResume()
        VirpnStateStore.loadPrefs(this)
        reconcileLiveVpnState()
        if (::webView.isInitialized) {
            ViewCompat.requestApplyInsets(webView)
            pushStateToWebView(VirpnStateStore.current())
        }
    }

    /**
     * Never display a stale fake "PROTECTED" screen if Android killed the VpnService or Tor
     * while the app was closed.
     */
    private fun reconcileLiveVpnState() {
        val cur = VirpnStateStore.current()
        if (cur.state == "connected" && !VirpnVpnService.isTrulyActive()) {
            VirpnStateStore.update {
                it.copy(
                    state = "off",
                    bootstrapProgress = 0,
                    connectedAtMs = 0L,
                    rotating = false,
                    exitIp = null,
                    exitCountryName = null,
                    verifiedTor = false,
                    circuitId = null,
                    hops = emptyList(),
                    txBytes = 0L,
                    rxBytes = 0L,
                    lastError = "VPN session ended in background — tap switch to reconnect.",
                )
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::webView.isInitialized) {
            ViewCompat.requestApplyInsets(webView)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("auto_connect", false)) {
            requestVpnStart()
        }
    }

    private fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun requestVpnStart() {
        pendingPcHub = null
        val prep = try {
            VpnService.prepare(this)
        } catch (e: Exception) {
            VirpnStateStore.update { it.copy(lastError = "VPN prepare failed: ${e.message}") }
            return
        }
        if (prep != null) {
            vpnConsentLauncher.launch(prep)
        } else {
            launchVpnService()
        }
    }

    private fun requestPcHubVpnStart(host: String, port: Int) {
        pendingPcHub = Pair(host, port)
        val prep = try {
            VpnService.prepare(this)
        } catch (e: Exception) {
            pendingPcHub = null
            VirpnStateStore.update { it.copy(lastError = "VPN prepare failed: ${e.message}") }
            return
        }
        if (prep != null) {
            vpnConsentLauncher.launch(prep)
        } else {
            pendingPcHub = null
            launchPcHubVpnService(host, port)
        }
    }

    private fun launchVpnService() {
        try {
            val intent = Intent(this, VirpnVpnService::class.java).apply {
                action = VirpnVpnService.ACTION_START
            }
            ContextCompat.startForegroundService(this, intent)
        } catch (e: Exception) {
            VirpnStateStore.update {
                it.copy(state = "error", lastError = "Could not start VPN service: ${e.message}")
            }
        }
    }

    private fun launchPcHubVpnService(host: String, port: Int) {
        try {
            val intent = Intent(this, VirpnVpnService::class.java).apply {
                action = VirpnVpnService.ACTION_START_PC_HUB
                putExtra(VirpnVpnService.EXTRA_PC_HOST, host)
                putExtra(VirpnVpnService.EXTRA_PC_PORT, port)
            }
            ContextCompat.startForegroundService(this, intent)
        } catch (e: Exception) {
            VirpnStateStore.update {
                it.copy(state = "error", lastError = "Could not start PC Hub VPN: ${e.message}")
            }
        }
    }

    private fun sendRunningServiceAction(action: String) {
        if (!VirpnVpnService.isRunning) {
            if (action == VirpnVpnService.ACTION_STOP) {
                VirpnStateStore.update { it.copy(state = "off", bootstrapProgress = 0, rotating = false) }
            }
            return
        }
        try {
            startService(Intent(this, VirpnVpnService::class.java).apply { this.action = action })
        } catch (_: Exception) {
        }
    }

    private fun parsePcAddress(raw: String): Triple<String, Int, Int> {
        val cleaned = raw.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore("/")
        val parts = cleaned.split(":")
        val host = parts[0].trim()
        val givenPort = parts.getOrNull(1)?.toIntOrNull()
        return when {
            givenPort == 10808 -> Triple(host, 8787, 10808)
            givenPort != null && givenPort > 0 -> Triple(host, givenPort, 10808)
            else -> Triple(host, 8787, 10808)
        }
    }

    /**
     * Cross-version PC Virpn Link discovery (works across v0.1.x, v0.2.x, v0.3.x, v0.4.x+!):
     *   1. Tries /api/virpn/link (v0.4+ unified protocol)
     *   2. Gracefully falls back to /api/mobile/sync + /api/vpn/status (v0.1 - v0.3 PCs)
     *   3. Actively tests TCP reachability on the Wi-Fi Hub proxy port (10808) so Windows
     *      Firewall blocks are detected immediately instead of failing silently.
     */
    private fun probePcHubBlocking(rawInput: String): JSONObject {
        val res = JSONObject()
        val (host, apiPort, defaultProxyPort) = parsePcAddress(rawInput)
        if (host.isBlank()) {
            return res.put("ok", false).put("error", "Enter your Laptop IP address (e.g. 192.168.1.5)")
        }

        val apiBase = "http://$host:$apiPort"
        var proxyHost = host
        var proxyPort = defaultProxyPort
        var pcVersion = "legacy"
        var pcState = "unknown"
        var pcMode = "unknown"
        var wifiActive = false
        var exitIp: String? = null
        var exitCountry: String? = null
        var apiReachable = false

        // Step 1: Try v0.4+ cross-version handshake endpoint
        try {
            val req = Request.Builder().url("$apiBase/api/virpn/link").build()
            lanHttpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val j = JSONObject(resp.body?.string() ?: "{}")
                    apiReachable = true
                    pcVersion = j.optString("app_version", "0.4.0")
                    pcState = j.optString("state", "off")
                    pcMode = j.optString("mode", "full_onion")
                    proxyPort = j.optInt("wifi_proxy_port", defaultProxyPort)
                    wifiActive = j.optBoolean("wifi_gateway_active", false)
                    exitIp = j.optString("exit_ip", "").ifBlank { null }
                    exitCountry = j.optString("exit_country", "").ifBlank { null }
                }
            }
        } catch (_: Exception) {
        }

        // Step 2: Backward-compatible fallback for v0.1 / v0.2 / v0.3 PC Virpn apps
        if (!apiReachable) {
            try {
                val req = Request.Builder().url("$apiBase/api/vpn/status").build()
                lanHttpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val j = JSONObject(resp.body?.string() ?: "{}")
                        apiReachable = true
                        pcVersion = "0.2.x"
                        pcState = j.optString("state", "off")
                        pcMode = j.optString("mode", "full_onion")
                        wifiActive = (pcState == "connected" && pcMode == "wifi_gateway")
                        val ls = j.optJSONObject("leak_shield")
                        exitIp = ls?.optString("exit_ip", "")?.ifBlank { null }
                        exitCountry = ls?.optString("exit_country", "")?.ifBlank { null }
                        val proxyAddr = j.optString("wifi_proxy_address", "")
                        if (proxyAddr.contains(":")) {
                            proxyPort = proxyAddr.substringAfterLast(":").toIntOrNull() ?: defaultProxyPort
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }

        // Step 3: Real TCP reachability test to the Laptop Wi-Fi Hub proxy port (10808)
        val proxyReachable = TorProcessManager.probeTcp(proxyHost, proxyPort, timeoutMs = 2500)

        val hint = when {
            !apiReachable && !proxyReachable ->
                "Cannot reach $host on Wi-Fi. Confirm Laptop Virpn is running, both devices are on the same Wi-Fi, and Windows Firewall allows ports 8787 & $proxyPort."
            apiReachable && !wifiActive ->
                "Laptop Virpn (v$pcVersion) is reachable, but Wi-Fi Hub mode is not active yet. Tap 'Enable PC Hub & Connect' below."
            apiReachable && wifiActive && !proxyReachable ->
                "Laptop Virpn API is reachable, but Windows Firewall is blocking proxy port $proxyPort (common when Windows Wi-Fi is set to Public). Install Virpn Setup v0.4.0 on PC or switch Windows Wi-Fi to Private."
            else ->
                "Laptop Wi-Fi Hub ($proxyHost:$proxyPort) is LIVE and reachable! Tap Connect to tunnel this phone through your laptop."
        }

        return res
            .put("ok", proxyReachable || apiReachable)
            .put("api_reachable", apiReachable)
            .put("proxy_reachable", proxyReachable)
            .put("wifi_active", wifiActive || (!apiReachable && proxyReachable))
            .put("host", proxyHost)
            .put("api_port", apiPort)
            .put("proxy_port", proxyPort)
            .put("pc_version", pcVersion)
            .put("pc_state", pcState)
            .put("pc_mode", pcMode)
            .put("exit_ip", exitIp ?: JSONObject.NULL)
            .put("exit_country", exitCountry ?: JSONObject.NULL)
            .put("hint", hint)
    }

    private fun pushInsetsToWebView() {
        if (!pageReady) return
        val p = lastInsets
        runOnUiThread {
            webView.evaluateJavascript(
                "window.__onInsets && window.__onInsets(${p.topDp},${p.bottomDp},${p.leftDp},${p.rightDp},${p.imeOpen});",
                null,
            )
        }
    }

    private fun pushStateToWebView(snap: VirpnSnapshot) {
        if (!pageReady) return
        val json = snap.toJson()
        runOnUiThread {
            webView.evaluateJavascript(
                "window.__onVirpnState && window.__onVirpnState($json);",
                null,
            )
        }
    }

    private fun applySystemBars(dark: Boolean) {
        runOnUiThread {
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
            if (::webView.isInitialized) {
                webView.setBackgroundColor(if (dark) Color.parseColor("#09090A") else Color.parseColor("#F4F4F1"))
            }
        }
    }

    inner class VirpnJsBridge {
        @JavascriptInterface
        fun getState(): String = VirpnStateStore.current().toJson()

        @JavascriptInterface
        fun getSavedTheme(): String = prefs.getString("theme", "light") ?: "light"

        @JavascriptInterface
        fun toggle(enabled: Boolean, mode: String) {
            val normalizedMode = if (mode == "split_onion") "split_onion" else "full_onion"
            prefs.edit().putString("mode", normalizedMode).apply()
            VirpnStateStore.update { it.copy(mode = normalizedMode, lastError = null) }
            runOnUiThread {
                if (enabled) {
                    requestVpnStart()
                } else {
                    sendRunningServiceAction(VirpnVpnService.ACTION_STOP)
                }
            }
        }

        @JavascriptInterface
        fun setMode(mode: String) {
            if (VirpnStateStore.current().state == "connecting") return
            val normalizedMode = if (mode == "split_onion") "split_onion" else "full_onion"
            prefs.edit().putString("mode", normalizedMode).apply()
            val wasConnected = VirpnStateStore.current().state == "connected"
            VirpnStateStore.update { it.copy(mode = normalizedMode) }
            if (wasConnected) {
                runOnUiThread { sendRunningServiceAction(VirpnVpnService.ACTION_RELOAD_RULES) }
            }
        }

        @JavascriptInterface
        fun rotateIp() {
            runOnUiThread { sendRunningServiceAction(VirpnVpnService.ACTION_ROTATE) }
        }

        @JavascriptInterface
        fun setExitCountry(countryCode: String) {
            if (VirpnStateStore.current().state == "connecting") return
            val cc = countryCode.trim().uppercase().ifBlank { "ANY" }
            prefs.edit().putString("exit_country", cc).apply()
            val wasConnected = VirpnStateStore.current().state == "connected"
            VirpnStateStore.update { it.copy(exitCountry = cc) }
            if (wasConnected && VirpnStateStore.current().tunnelSource == "local_tor") {
                runOnUiThread { sendRunningServiceAction(VirpnVpnService.ACTION_RELOAD_RULES) }
            }
        }

        @JavascriptInterface
        fun toggleBypassApp(pkg: String) {
            val current = VirpnStateStore.current().bypassPackages.toMutableSet()
            val added = if (current.contains(pkg)) {
                current.remove(pkg)
                false
            } else {
                current.add(pkg)
                true
            }
            // UX polish: automatically enable Split mode when the user picks an app to bypass!
            val nextMode = if (added && current.isNotEmpty()) "split_onion" else VirpnStateStore.current().mode
            prefs.edit()
                .putStringSet("bypass_packages", current)
                .putString("mode", nextMode)
                .apply()
            val wasConnected = VirpnStateStore.current().state == "connected"
            VirpnStateStore.update { it.copy(bypassPackages = current, mode = nextMode) }
            if (wasConnected && nextMode == "split_onion") {
                runOnUiThread { sendRunningServiceAction(VirpnVpnService.ACTION_RELOAD_RULES) }
            }
        }

        @JavascriptInterface
        fun probePcHub(rawInput: String) {
            lifecycleScope.launch {
                val report = withContext(Dispatchers.IO) { probePcHubBlocking(rawInput) }
                runOnUiThread {
                    webView.evaluateJavascript(
                        "window.__onPcHubProbe && window.__onPcHubProbe(${report});",
                        null,
                    )
                }
            }
        }

        @JavascriptInterface
        fun enablePcHubAndConnect(rawInput: String) {
            lifecycleScope.launch {
                val (host, apiPort, defaultProxyPort) = parsePcAddress(rawInput)
                if (host.isBlank()) {
                    VirpnStateStore.update { it.copy(lastError = "Enter your Laptop IP address first.") }
                    return@launch
                }
                val report = withContext(Dispatchers.IO) {
                    val apiBase = "http://$host:$apiPort"
                    val jsonMedia = "application/json; charset=utf-8".toMediaType()
                    // Try v0.4+ enable-hub first, fallback to universal v0.1-v0.4 /api/vpn/toggle!
                    var switched = false
                    for (endpoint in listOf(
                        Pair("$apiBase/api/virpn/enable-hub", "{}"),
                        Pair("$apiBase/api/vpn/toggle", """{"enabled":true,"mode":"wifi_gateway"}"""),
                    )) {
                        try {
                            val req = Request.Builder()
                                .url(endpoint.first)
                                .post(endpoint.second.toRequestBody(jsonMedia))
                                .build()
                            lanHttpClient.newCall(req).execute().use { resp ->
                                if (resp.isSuccessful) switched = true
                            }
                            if (switched) break
                        } catch (_: Exception) {
                        }
                    }
                    probePcHubBlocking(rawInput)
                }
                runOnUiThread {
                    webView.evaluateJavascript(
                        "window.__onPcHubProbe && window.__onPcHubProbe(${report});",
                        null,
                    )
                    if (report.optBoolean("proxy_reachable", false)) {
                        val h = report.optString("host", host)
                        val p = report.optInt("proxy_port", defaultProxyPort)
                        requestPcHubVpnStart(h, p)
                    } else {
                        VirpnStateStore.update {
                            it.copy(lastError = report.optString("hint", "Could not connect to Laptop Wi-Fi Hub."))
                        }
                    }
                }
            }
        }

        @JavascriptInterface
        fun connectPcHub(rawInput: String) {
            val (host, _, proxyPort) = parsePcAddress(rawInput)
            if (host.isBlank()) {
                VirpnStateStore.update { it.copy(lastError = "Enter your Laptop IP address first.") }
                return
            }
            runOnUiThread { requestPcHubVpnStart(host, proxyPort) }
        }

        @JavascriptInterface
        fun clearError() {
            VirpnStateStore.update { it.copy(lastError = null) }
        }

        @JavascriptInterface
        fun openBatterySettings() {
            runOnUiThread {
                val intents = listOf(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    },
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    },
                )
                for (i in intents) {
                    try {
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        startActivity(i)
                        return@runOnUiThread
                    } catch (_: Exception) {
                    }
                }
            }
        }

        @JavascriptInterface
        fun openExternalUrl(rawUrl: String): Boolean {
            val trimmed = rawUrl.trim()
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
            return try {
                val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(viewIntent)
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun loadInstalledApps() {
            lifecycleScope.launch {
                val arr = withContext(Dispatchers.IO) {
                    val pm = packageManager
                    val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_LAUNCHER)
                    }
                    val resolved = pm.queryIntentActivities(launcherIntent, 0)
                    val seen = HashSet<String>()
                    val list = mutableListOf<Pair<String, String>>()
                    for (ri in resolved) {
                        val pkg = ri.activityInfo.packageName ?: continue
                        if (pkg == packageName || !seen.add(pkg)) continue
                        val label = ri.loadLabel(pm).toString().ifBlank { pkg }
                        list.add(Pair(label, pkg))
                    }
                    list.sortBy { it.first.lowercase() }
                    JSONArray().apply {
                        for ((label, pkg) in list) {
                            put(JSONObject().put("label", label).put("pkg", pkg))
                        }
                    }
                }
                runOnUiThread {
                    webView.evaluateJavascript(
                        "window.__onInstalledApps && window.__onInstalledApps(${arr});",
                        null,
                    )
                }
            }
        }

        @JavascriptInterface
        fun copyText(text: String) {
            runOnUiThread {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Virpn", text))
            }
        }

        @JavascriptInterface
        fun setTheme(theme: String) {
            val normalized = if (theme == "dark") "dark" else "light"
            prefs.edit().putString("theme", normalized).apply()
            applySystemBars(normalized == "dark")
        }
    }
}
