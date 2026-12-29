package com.suguna.mdm.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.suguna.mdm.service.MdmWebSocketService
import com.suguna.mdm.sync.Mdm

/** Regular check: restarts the service if needed, repairs settings and asks the server for news. */
class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        MdmWebSocketService.start(context)
        val mdm = Mdm.get(context)
        if (intent.action != ACTION_MODE) { schedule(context); mdm.sync() }
        mdm.reconcile { pending.finish() }
    }

    companion object {
        /** A class or exam starts or ends now. */
        const val ACTION_MODE = "com.suguna.mdm.MODE"
        private const val INTERVAL_MS = 15 * 60 * 1000L

        fun schedule(context: Context) {
            val intent = PendingIntent.getBroadcast(context, 1, Intent(context, WatchdogReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + INTERVAL_MS, intent)
        }
    }
}
