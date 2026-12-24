package com.suguna.mdm.tile

import android.content.Intent
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.suguna.mdm.R
import com.suguna.mdm.ui.WifiConnectActivity

class WifiTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            label = "MDM Wi-Fi"
            icon = Icon.createWithResource(applicationContext, R.drawable.ic_qs_wifi)
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, WifiConnectActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivityAndCollapse(intent)
    }
}
