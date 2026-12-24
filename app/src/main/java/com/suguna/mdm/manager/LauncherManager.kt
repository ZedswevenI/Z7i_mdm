package com.suguna.mdm.manager

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.util.Log
import com.suguna.mdm.LauncherActivity
import com.suguna.mdm.admin.MdmDeviceAdminReceiver

class LauncherManager(private val context: Context) {

    private val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val adminComponent = ComponentName(context, MdmDeviceAdminReceiver::class.java)
    private val launcherComponent = ComponentName(context, LauncherActivity::class.java)
    private val prefs: SharedPreferences =
        context.getSharedPreferences(LauncherActivity.PREFS_NAME, Context.MODE_PRIVATE)
    private val launcherPrefs: SharedPreferences =
        context.getSharedPreferences("mdm_launcher_prefs", Context.MODE_PRIVATE)
    private val appManager = AppManager(context)

    /**
     * Saves the list of allowed packages and broadcasts a refresh to the launcher.
     * @return the number of apps set.
     */
    fun setLauncherApps(packages: List<String>): Int {
        prefs.edit()
            .putStringSet(LauncherActivity.KEY_LAUNCHER_APPS, packages.toSet())
            .apply()

        // Un-hide and enable these apps so they're visible and launchable
        if (dpm.isDeviceOwnerApp(context.packageName)) {
            packages.forEach { pkg ->
                try {
                    // Un-hide if hidden by HIDE_ALL_APPS
                    if (dpm.isApplicationHidden(adminComponent, pkg)) {
                        dpm.setApplicationHidden(adminComponent, pkg, false)
                        Log.i(TAG, "Un-hid app for launcher: $pkg")
                    }

                    // Enable the app if it was disabled
                    try {
                        dpm.enableSystemApp(adminComponent, pkg)
                    } catch (_: Exception) {
                        // Not a system app — that's fine, ignore
                    }

                    // Unsuspend if suspended
                    dpm.setPackagesSuspended(adminComponent, arrayOf(pkg), false)

                } catch (e: Exception) {
                    Log.w(TAG, "Could not prepare $pkg for launcher: ${e.message}")
                }
            }
            
            // If LockTask is currently active, we need to update the allowed packages whitelist
            try {
                val currentLockTaskPackages = dpm.getLockTaskPackages(adminComponent)
                if (currentLockTaskPackages.isNotEmpty()) {
                    val newLockTaskPackages = packages.toMutableSet()
                    newLockTaskPackages.add(context.packageName)
                    newLockTaskPackages.add(context.packageName) // WifiConnectActivity is in same package
                    dpm.setLockTaskPackages(adminComponent, newLockTaskPackages.toTypedArray())
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not update lock task packages: ${e.message}")
            }
        }

        // Broadcast to refresh the launcher UI
        context.sendBroadcast(Intent(LauncherActivity.ACTION_REFRESH_LAUNCHER).setPackage(context.packageName))
        Log.i(TAG, "Launcher apps set: $packages")
        return packages.size
    }

    /**
     * Forces the MDM app as the device's permanent home screen.
     * 1. Re-enables the LauncherActivity component (in case it was disabled)
     * 2. Sets it as the persistent preferred HOME activity via DPM
     */
    fun enableMdmLauncher(): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "Not device owner — cannot set persistent launcher")
            return false
        }
        return try {
            // 1. Ensure the LauncherActivity component is enabled
            context.packageManager.setComponentEnabledSetting(
                launcherComponent,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )

            // 2. Set as persistent preferred home screen — user cannot change it
            val filter = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
            }
            dpm.addPersistentPreferredActivity(adminComponent, filter, launcherComponent)
            launcherPrefs.edit().putBoolean("mdm_launcher_enabled", true).apply()

            // KEYGUARD only — no HOME feature so the Home button is blocked whenever
            // any whitelisted app (including the exam app) is in lock task mode.
            // The MDM launcher itself IS the home screen so losing the HOME feature
            // has zero visible effect on it; it matters for the exam app.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dpm.setLockTaskFeatures(
                    adminComponent,
                    DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD
                )
            }
            // Hard-block status bar expansion (notification shade + quick settings)
            dpm.setStatusBarDisabled(adminComponent, true)
            // Disable all lock screen features — prevents notification shade bypass from keyguard
            dpm.setKeyguardDisabledFeatures(adminComponent, DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_ALL)
            // Block safe mode — prevents booting into safe mode to bypass kiosk
            dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_SAFE_BOOT)
            // Block APK sideloading from file managers or any unknown source
            dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
            dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
            // Block ADB install via USB cable
            dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES)
            applyUserRestrictions()
            // Samsung: disable edge panel dock
            try { dpm.setSystemSetting(adminComponent, "edge_panel_enabled", "0") } catch (_: Exception) {}

            // Hide Settings, browsers, app stores — specific packages only, safe on Samsung
            Thread { appManager.hideMandatoryRestrictedApps() }.start()

            Log.i(TAG, "MDM launcher set as persistent home screen")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set MDM launcher: ${e.message}")
            false
        }
    }

    /**
     * Removes the persistent preferred activity AND disables the LauncherActivity
     * component so Android has no choice but to revert to the stock launcher.
     */
    fun disableMdmLauncher(): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "Not device owner — cannot clear persistent launcher")
            return false
        }
        return try {
            // 1. Clear the DPM persistent preferred activity
            dpm.clearPackagePersistentPreferredActivities(adminComponent, context.packageName)

            // 2. Disable the LauncherActivity component — removes it as a launcher candidate
            context.packageManager.setComponentEnabledSetting(
                launcherComponent,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )

            // Restore all restrictions when MDM is removed
            dpm.setStatusBarDisabled(adminComponent, false)
            dpm.setKeyguardDisabledFeatures(adminComponent, DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_NONE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dpm.setLockTaskFeatures(adminComponent, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            }
            dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
            dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
            dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES)
            USER_RESTRICTIONS.forEach { dpm.clearUserRestriction(adminComponent, it) }
            try { dpm.setSystemSetting(adminComponent, "edge_panel_enabled", "1") } catch (_: Exception) {}

            appManager.showAllApps()
            appManager.showMandatoryRestrictedApps()

            launcherPrefs.edit().putBoolean("mdm_launcher_enabled", false).apply()
            Log.i(TAG, "MDM launcher disabled + component removed — stock launcher restored")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove MDM launcher: ${e.message}")
            false
        }
    }

    /**
     * Disables the recent apps button by placing the launcher into LockTask mode.
     */
    fun setRecentAppsDisabled(disabled: Boolean): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return try {
            if (disabled) {
                // Get all allowed apps so they can be launched while in Kiosk mode
                val allowedApps = prefs.getStringSet(LauncherActivity.KEY_LAUNCHER_APPS, emptySet())?.toMutableSet() ?: mutableSetOf()
                allowedApps.add(context.packageName) // Add our launcher
                
                dpm.setLockTaskPackages(adminComponent, allowedApps.toTypedArray())
                
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    dpm.setLockTaskFeatures(
                        adminComponent,
                        DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD
                    )
                }

                // Save state so LauncherActivity applies LockTask on next open
                prefs.edit().putBoolean(LauncherActivity.KEY_LOCK_TASK_ENABLED, true).apply()
                // Send broadcast to LauncherActivity to start LockTask if it's already running
                context.sendBroadcast(Intent(LauncherActivity.ACTION_DISABLE_RECENTS).setPackage(context.packageName))
                Log.i(TAG, "Recent apps disabled (Kiosk mode started with Home button enabled)")
            } else {
                prefs.edit().putBoolean(LauncherActivity.KEY_LOCK_TASK_ENABLED, false).apply()
                context.sendBroadcast(Intent(LauncherActivity.ACTION_ENABLE_RECENTS).setPackage(context.packageName))
                // Remove from lock task packages
                dpm.setLockTaskPackages(adminComponent, emptyArray())
                Log.i(TAG, "Recent apps enabled (Kiosk mode stopped)")
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to toggle recent apps restriction: ${e.message}")
            false
        }
    }

    fun reapplyLockTask() {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return
        try {
            val allowedApps = prefs.getStringSet(LauncherActivity.KEY_LAUNCHER_APPS, emptySet())
                ?.toMutableSet() ?: mutableSetOf()
            allowedApps.add(context.packageName)
            dpm.setLockTaskPackages(adminComponent, allowedApps.toTypedArray())

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dpm.setLockTaskFeatures(
                    adminComponent,
                    DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD
                )
            }
            dpm.setStatusBarDisabled(adminComponent, true)
            dpm.setKeyguardDisabledFeatures(adminComponent, DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_ALL)
            dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_SAFE_BOOT)
            applyUserRestrictions()

            // Re-hide restricted apps after boot
            Thread { appManager.hideMandatoryRestrictedApps() }.start()

            Log.i(TAG, "LockTask features re-applied after boot")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reapply LockTask: ${e.message}")
        }
    }

    /**
     * Blocks the guest/multi-user escape route: even if a student reaches Settings,
     * they cannot add a guest, switch users, or factory reset. Also removes any
     * secondary user that already exists on the device.
     */
    private fun applyUserRestrictions() {
        USER_RESTRICTIONS.forEach { restriction ->
            try { dpm.addUserRestriction(adminComponent, restriction) } catch (e: Exception) {
                Log.w(TAG, "Could not apply $restriction: ${e.message}")
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                dpm.setLogoutEnabled(adminComponent, false)
                dpm.getSecondaryUsers(adminComponent).forEach { user ->
                    dpm.removeUser(adminComponent, user)
                    Log.i(TAG, "Removed secondary user: $user")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not remove secondary users: ${e.message}")
            }
        }
    }

    companion object {
        private const val TAG = "LauncherManager"

        private val USER_RESTRICTIONS = buildList {
            add(UserManager.DISALLOW_ADD_USER)
            add(UserManager.DISALLOW_REMOVE_USER)
            add(UserManager.DISALLOW_FACTORY_RESET)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) add(UserManager.DISALLOW_ADD_MANAGED_PROFILE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) add(UserManager.DISALLOW_USER_SWITCH)
        }
    }
}
