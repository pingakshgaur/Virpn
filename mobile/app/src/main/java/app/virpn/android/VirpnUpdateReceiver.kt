package app.virpn.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.io.File

/**
 * Runs automatically when Virpn is upgraded in-place (via Virpn-v0.3.0-Update.apk).
 * Clears stale Tor lockfiles and cached tunnel configs from older versions while
 * preserving all user preferences (theme, mode, exit country, bypassed apps).
 */
class VirpnUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        try {
            File(context.filesDir, "tor-data/lock").delete()
            File(context.filesDir, "hev-tunnel.yml").delete()
            File(context.filesDir, "geoip.tmp").delete()
            File(context.filesDir, "geoip6.tmp").delete()
        } catch (_: Exception) {
        }
        VirpnTileService.requestRefresh(context)
    }
}
