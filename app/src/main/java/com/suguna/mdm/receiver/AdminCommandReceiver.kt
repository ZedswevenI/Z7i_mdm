package com.suguna.mdm.receiver

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log

class AdminCommandReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_SHOW_ICON -> {
                try {
                    val component = ComponentName(context, Class.forName("com.suguna.mdm.MainActivity"))
                    context.packageManager.setComponentEnabledSetting(
                        component,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                    )
                    Log.i(TAG, "App icon re-enabled")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to show icon: ${e.message}")
                }
            }
        }
    }

    companion object {
        const val ACTION_SHOW_ICON = "com.suguna.mdm.SHOW_ICON"
        private const val TAG = "AdminCommandReceiver"
    }
}
