package app.virpn.android

import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class CircuitHop(
    val role: String,
    val nickname: String,
    val fingerprint: String,
    val ip: String,
    val countryCode: String = "--",
    val countryName: String = "Tor Network",
)

data class VirpnSnapshot(
    val state: String = "off", // off | connecting | connected | error
    val mode: String = "full_onion", // full_onion | split_onion | pc_hub
    val tunnelSource: String = "local_tor", // local_tor | pc_hub
    val pcHubAddress: String? = null, // e.g. 192.168.1.5:10808
    val bootstrapProgress: Int = 0,
    val connectedAtMs: Long = 0L,
    val rotating: Boolean = false,
    val exitIp: String? = null,
    val exitCountryName: String? = null,
    val verifiedTor: Boolean = false,
    val exitCountry: String = "ANY",
    val circuitId: String? = null,
    val hops: List<CircuitHop> = emptyList(),
    val bypassPackages: Set<String> = emptySet(),
    val ipv6Blocked: Boolean = false,
    val lanExcluded: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
    val batteryUnrestricted: Boolean = true,
    val txBytes: Long = 0L,
    val rxBytes: Long = 0L,
    val healthMessage: String? = null,
    val deviceName: String = resolveDeviceName(),
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
    val appVersion: String = "0.4.0",
    val protocolVersion: Int = 1,
    val lastError: String? = null,
) {
    fun toJson(): String {
        val obj = JSONObject()
        val uptimeSec = if (state == "connected" && connectedAtMs > 0L) {
            ((System.currentTimeMillis() - connectedAtMs) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }
        obj.put("state", state)
        obj.put("mode", mode)
        obj.put("tunnel_source", tunnelSource)
        obj.put("pc_hub_address", pcHubAddress ?: JSONObject.NULL)
        obj.put("bootstrap_progress", bootstrapProgress)
        obj.put("uptime_seconds", uptimeSec)
        obj.put("rotating", rotating)
        obj.put("exit_ip", exitIp ?: JSONObject.NULL)
        obj.put("exit_country_name", exitCountryName ?: JSONObject.NULL)
        obj.put("verified_tor", verifiedTor)
        obj.put("exit_country", exitCountry)
        obj.put("circuit_id", circuitId ?: JSONObject.NULL)
        obj.put("ipv6_blocked", ipv6Blocked)
        obj.put("lan_excluded", lanExcluded)
        obj.put("battery_unrestricted", batteryUnrestricted)
        obj.put("tx_bytes", txBytes)
        obj.put("rx_bytes", rxBytes)
        obj.put("health_message", healthMessage ?: JSONObject.NULL)
        obj.put("device_name", deviceName)
        obj.put("android_version", androidVersion)
        obj.put("app_version", appVersion)
        obj.put("protocol_version", protocolVersion)
        obj.put("last_error", lastError ?: JSONObject.NULL)

        val hopsArr = JSONArray()
        for (h in hops) {
            val ho = JSONObject()
            ho.put("role", h.role)
            ho.put("nickname", h.nickname)
            ho.put("fingerprint", h.fingerprint)
            ho.put("ip", h.ip)
            ho.put("country_code", h.countryCode)
            ho.put("country_name", h.countryName)
            hopsArr.put(ho)
        }
        obj.put("hops", hopsArr)

        val bypassArr = JSONArray()
        bypassPackages.sorted().forEach { bypassArr.put(it) }
        obj.put("bypass_packages", bypassArr)
        return obj.toString()
    }
}

private fun resolveDeviceName(): String {
    val mfg = Build.MANUFACTURER?.trim().orEmpty()
    val model = Build.MODEL?.trim().orEmpty()
    if (model.isBlank()) return "Android"
    return if (mfg.isNotBlank() && !model.startsWith(mfg, ignoreCase = true)) {
        "${mfg.replaceFirstChar { it.uppercase() }} $model"
    } else {
        model
    }
}

object VirpnStateStore {
    private val _state = MutableStateFlow(VirpnSnapshot())
    val state: StateFlow<VirpnSnapshot> = _state.asStateFlow()
    private var prefsLoaded = false

    fun loadPrefs(context: Context) {
        val appCtx = context.applicationContext
        val pm = appCtx.getSystemService(PowerManager::class.java)
        val unrestricted = try {
            pm?.isIgnoringBatteryOptimizations(appCtx.packageName) ?: true
        } catch (_: Exception) {
            true
        }
        if (prefsLoaded) {
            update { it.copy(batteryUnrestricted = unrestricted) }
            return
        }
        prefsLoaded = true
        val prefs = appCtx.getSharedPreferences("virpn_prefs", Context.MODE_PRIVATE)
        val savedCountry = prefs.getString("exit_country", "ANY") ?: "ANY"
        val savedMode = prefs.getString("mode", "full_onion") ?: "full_onion"
        val savedBypass = prefs.getStringSet("bypass_packages", emptySet())?.toSet() ?: emptySet()
        update {
            it.copy(
                exitCountry = savedCountry,
                mode = if (savedMode == "pc_hub") "full_onion" else savedMode,
                bypassPackages = savedBypass,
                batteryUnrestricted = unrestricted,
            )
        }
    }

    fun update(transform: (VirpnSnapshot) -> VirpnSnapshot) {
        _state.value = transform(_state.value)
    }

    fun current(): VirpnSnapshot = _state.value
}
