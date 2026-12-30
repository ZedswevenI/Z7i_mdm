package com.z7i.mdm.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import com.z7i.mdm.core.Mode
import com.z7i.mdm.sync.Mdm

/**
 * A SIM card is for the internet only: a call that comes in is ended at once, or somebody could tell answers during an exam.
 * Calls out are blocked by a restriction of Android, except emergency calls, which are not touched here either.
 */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED || intent.getStringExtra(TelephonyManager.EXTRA_STATE) != TelephonyManager.EXTRA_STATE_RINGING) return
        val mdm = Mdm.get(context)
        // Staff who opened the tablet may test the SIM card
        if (!mdm.enforcer.isDeviceOwner || mdm.state.value.decision.mode == Mode.MAINTENANCE) return
        val ended = try {
            @Suppress("DEPRECATION") // Its replacement needs a role that only a person can give
            context.getSystemService(TelecomManager::class.java)?.endCall() == true
        } catch (e: SecurityException) {
            Log.w("CallReceiver", "Not allowed to end calls")
            false
        }
        mdm.event("CALL_REJECTED", "ended" to ended)
    }
}
