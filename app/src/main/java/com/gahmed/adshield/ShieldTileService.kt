package com.gahmed.adshield

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile to toggle, pause, or resume Ad Shield from the shade. */
class ShieldTileService : TileService() {
    private val listener = { refresh() }

    override fun onStartListening() {
        super.onStartListening()
        app.addListener(listener)
        refresh()
    }

    override fun onStopListening() {
        app.removeListener(listener)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val state = if (!app.store.enabled) State.OFF else app.state
        when (state) {
            State.BLOCKING -> ShieldService.pause(this)
            State.PAUSED, State.WAITING -> ShieldService.send(this, ShieldService.ACTION_RESUME)
            State.OFF -> {
                if (!NetworkWatch.otherVpnActive(this) && VpnService.prepare(this) == null) {
                    ShieldService.send(this, ShieldService.ACTION_ON)
                } else {
                    openMain()
                }
            }
            State.PRIVATE_DNS, State.NEEDS_PERMISSION, State.OTHER_VPN, State.STARTING -> openMain()
        }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val state = if (!app.store.enabled) State.OFF else app.state
        tile.label = getString(R.string.app_name)
        when (state) {
            State.BLOCKING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = "Blocking ads"
            }
            State.PAUSED -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Paused"
            }
            State.OTHER_VPN -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Your VPN is on"
            }
            State.WAITING -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Waiting"
            }
            State.STARTING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = "Starting"
            }
            State.PRIVATE_DNS -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Private DNS on"
            }
            State.NEEDS_PERMISSION -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Open to allow"
            }
            State.OFF -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Off"
            }
        }
        tile.updateTile()
    }

    private fun openMain() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            val pending = PendingIntent.getActivity(
                this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
