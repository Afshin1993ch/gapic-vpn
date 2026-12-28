package top.gapic.vpn.vpn

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import top.gapic.vpn.MainActivity
import top.gapic.vpn.data.ServerRepository

class GapicTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        ServerRepository.init(applicationContext)
        val status = VpnStateHolder.state.value.status
        if (status == ConnectionStatus.CONNECTED || status == ConnectionStatus.CONNECTING) {
            VpnTunnelService.stopConnect(this)
        } else {
            val prep = VpnService.prepare(this)
            if (prep != null) {
                // Need first-time VPN permission -> open app
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = android.app.PendingIntent.getActivity(
                        this,
                        42,
                        openIntent,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                    )
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(openIntent)
                }
            } else {
                val target = ServerRepository.selectedCountry.value
                VpnTunnelService.startConnect(this, target, null, null)
            }
        }
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val cur = VpnStateHolder.state.value
        tile.label = "گپیک VPN"
        when (cur.status) {
            ConnectionStatus.CONNECTED -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = cur.activeServer?.let { "${it.flag} ${it.countryNameFa}" } ?: "متصل"
                }
            }
            ConnectionStatus.CONNECTING -> {
                tile.state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "در حال اتصال..."
                }
            }
            ConnectionStatus.DISCONNECTED -> {
                tile.state = Tile.STATE_INACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    tile.subtitle = "قطع"
                }
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestUpdate(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, GapicTileService::class.java)
                )
            } catch (_: Exception) {
            }
        }
    }
}
