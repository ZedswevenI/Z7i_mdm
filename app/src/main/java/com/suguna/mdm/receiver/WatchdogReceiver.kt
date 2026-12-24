package com.suguna.mdm.receiver

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.suguna.mdm.service.MdmWebSocketService

class WatchdogReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "Watchdog fired — ensuring MDM service is running")
        context.startForegroundService(Intent(context, MdmWebSocketService::class.java))
        scheduleNext(context)
    }

    companion object {
        private const val TAG = "WatchdogReceiver"
        private const val INTERVAL_MS = 2 * 60 * 1000L // 2 minutes
        private const val REQUEST_CODE = 9001

        fun schedule(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = pendingIntent(context)
            am.cancel(pi)
            am.setExactAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + INTERVAL_MS,
                pi
            )
            Log.i(TAG, "Watchdog scheduled in ${INTERVAL_MS / 1000}s")
        }

        fun cancel(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(pendingIntent(context))
        }

        private fun scheduleNext(context: Context) = schedule(context)

        private fun pendingIntent(context: Context) = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, WatchdogReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
