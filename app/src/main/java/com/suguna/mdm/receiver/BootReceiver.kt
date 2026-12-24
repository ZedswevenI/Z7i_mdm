package com.suguna.mdm.receiver

import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.suguna.mdm.admin.MdmDeviceAdminReceiver
import com.suguna.mdm.manager.LauncherManager
import com.suguna.mdm.service.MdmWebSocketService
import com.suguna.mdm.receiver.WatchdogReceiver

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            "android.intent.action.LOCKED_BOOT_COMPLETED" -> {
                Log.i(TAG, "Boot completed — starting MDM service")
                context.startForegroundService(Intent(context, MdmWebSocketService::class.java))
                WatchdogReceiver.schedule(context)
                reapplyLauncherIfNeeded(context)
                pendingPostBootReturn = true
            }
            Intent.ACTION_USER_PRESENT -> {
                // Fires on EVERY keyguard dismiss — not just after boot.
                // Only return to the launcher on the first unlock after boot;
                // subsequent unlocks must not interrupt students using allowed apps.
                Log.i(TAG, "Screen unlocked — ensuring MDM service is running")
                context.startForegroundService(Intent(context, MdmWebSocketService::class.java))
                if (pendingPostBootReturn) {
                    pendingPostBootReturn = false
                    returnToLauncher(context)
                }
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                // Sent only to us right after a silent self-update (e.g. via the
                // INSTALL_APP broadcast). The update briefly removes the
                // LauncherActivity component, during which Android falls back to
                // the OEM default home screen — re-claim it immediately instead of
                // leaving the device sitting on the stock launcher.
                Log.i(TAG, "MDM app updated — re-applying launcher and restarting service")
                context.startForegroundService(Intent(context, MdmWebSocketService::class.java))
                WatchdogReceiver.schedule(context)
                reapplyLauncherIfNeeded(context)
                returnToLauncher(context)
            }
        }
    }

    private fun returnToLauncher(context: Context) {
        // Debounce: if MY_PACKAGE_REPLACED fires more than once in quick succession
        // (e.g. a stale duplicate connection re-delivering the same INSTALL_APP
        // command), repeated calls here used to each spin up a brand-new task —
        // CLEAR_TASK doesn't reliably collapse onto the existing singleTask
        // instance when launched from a non-Activity context, so multiple calls
        // could leave several competing LauncherActivity tasks fighting for the
        // foreground (seen as a black-screen flicker loop).
        val now = System.currentTimeMillis()
        if (now - lastReturnToLauncherAt < MIN_RETURN_INTERVAL_MS) {
            Log.w(TAG, "Skipping duplicate returnToLauncher call (${now - lastReturnToLauncherAt}ms since last)")
            return
        }
        lastReturnToLauncherAt = now
        try {
            // NEW_TASK alone is enough — LauncherActivity is launchMode="singleTask",
            // so Android routes this to the existing task and brings it forward
            // instead of creating a new one.
            val homeIntent = Intent(context, com.suguna.mdm.LauncherActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(homeIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to relaunch kiosk launcher after update: ${e.message}")
        }
    }

    private fun reapplyLauncherIfNeeded(context: Context) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (!dpm.isDeviceOwnerApp(context.packageName)) return

        // Clear any leftover LockTask packages from before reboot
        try {
            val adminComponent = ComponentName(context, MdmDeviceAdminReceiver::class.java)
            dpm.setLockTaskPackages(adminComponent, emptyArray())
            Log.i(TAG, "LockTask cleared on boot")
        } catch (_: Exception) {}

        val prefs = context.getSharedPreferences("mdm_launcher_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("mdm_launcher_enabled", false)) {
            LauncherManager(context).enableMdmLauncher()
            Log.i(TAG, "MDM launcher re-applied after boot")
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
        private const val MIN_RETURN_INTERVAL_MS = 5_000L
        @Volatile private var lastReturnToLauncherAt = 0L
        @Volatile var pendingPostBootReturn = false
    }
}
