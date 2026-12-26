package app.virpn.android

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

/**
 * Universal Android Quick Settings Tile (Samsung One UI, OnePlus OxygenOS, Pixel, HyperOS).
 * Swipe down from anywhere on the phone -> 1 tap toggles Virpn ON/OFF.
 */
class VirpnTileService : TileService() {

    companion object {
        fun requestRefresh(context: Context) {
            try {
                requestListeningState(
                    context,
                    ComponentName(context, VirpnTileService::class.java),
                )
            } catch (_: Exception) {
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        VirpnStateStore.loadPrefs(this)
        syncTileUi()
    }

    override fun onClick() {
        super.onClick()
        VirpnStateStore.loadPrefs(this)
        val current = VirpnStateStore.current()
        if (current.state == "connected" || current.state == "connecting") {
            if (VirpnVpnService.isRunning) {
                try {
                    startService(
                        Intent(this, VirpnVpnService::class.java).apply {
                            action = VirpnVpnService.ACTION_STOP
                        },
                    )
                } catch (_: Exception) {
                }
            } else {
                VirpnStateStore.update { it.copy(state = "off", bootstrapProgress = 0) }
            }
            syncTileUi()
            return
        }

        // If Android VPN consent hasn't been granted yet, open MainActivity to prompt user
        val prep = try {
            VpnService.prepare(this)
        } catch (_: Exception) {
            null
        }
        if (prep != null) {
            val openApp = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("auto_connect", true)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = PendingIntent.getActivity(
                        this,
                        10,
                        openApp,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(openApp)
                }
            } catch (_: Exception) {
            }
            return
        }

        try {
            val startIntent = Intent(this, VirpnVpnService::class.java).apply {
                action = VirpnVpnService.ACTION_START
            }
            ContextCompat.startForegroundService(this, startIntent)
        } catch (_: Exception) {
        }
        syncTileUi()
    }

    private fun syncTileUi() {
        val tile = qsTile ?: return
        val snap = VirpnStateStore.current()
        when (snap.state) {
            "connected" -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "Virpn"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = snap.exitCountryName ?: snap.exitIp ?: "Protected"
                }
            }
            "connecting" -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "Virpn"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Linking ${snap.bootstrapProgress}%"
                }
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "Virpn"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "Off"
                }
            }
        }
        tile.updateTile()
    }
}
