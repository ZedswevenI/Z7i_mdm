package com.z7i.mdm.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.z7i.mdm.core.Mode
import com.z7i.mdm.service.MdmWebSocketService
import com.z7i.mdm.sync.Mdm

/**
 * After a restart or an update of this app. Android itself keeps the restrictions, the blocked apps, the kiosk list and
 * the home screen across a restart, so the tablet is protected before this runs. This repairs anything that differs.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        MdmWebSocketService.start(context)
        val mdm = Mdm.get(context)
        mdm.reconcile {
            // Not over a running exam app, when only this app was updated
            if (mdm.state.value.deviceOwner && (mdm.state.value.decision.mode != Mode.EXAM || intent.action == Intent.ACTION_BOOT_COMPLETED)) mdm.showHome()
            pending.finish()
        }
    }
}
