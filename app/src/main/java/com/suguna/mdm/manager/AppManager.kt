package com.suguna.mdm.manager

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.suguna.mdm.admin.MdmDeviceAdminReceiver

class AppManager(private val context: Context) {

    private val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val adminComponent = ComponentName(context, MdmDeviceAdminReceiver::class.java)

    fun setAppAllowlist(allowedPackages: List<String>): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "Not device owner — cannot set app allowlist")
            return false
        }
        return try {
            val fullList = (allowedPackages + context.packageName).distinct()
            val allApps = context.packageManager.getInstalledPackages(0).map { it.packageName }
            allApps.forEach { pkg ->
                if (pkg !in fullList && !isProtected(pkg)) {
                    hideApp(pkg)
                } else {
                    showApp(pkg)
                }
            }
            Log.i(TAG, "App allowlist applied: ${fullList.size} allowed, ${allApps.size - fullList.size} hidden")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set app allowlist: ${e.message}")
            false
        }
    }

    fun clearAppAllowlist(): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return try {
            @Suppress("DEPRECATION")
            val allApps = context.packageManager.getInstalledPackages(
                PackageManager.GET_UNINSTALLED_PACKAGES
            ).map { it.packageName }
            allApps.forEach { showApp(it) }
            Log.i(TAG, "App allowlist cleared — all apps visible")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear allowlist: ${e.message}")
            false
        }
    }

    fun disableApp(packageName: String): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return hideApp(packageName)
    }

    /**
     * Hides the Play Store and Galaxy Store so students can't install apps
     * outside the MDM-managed catalog. Safe to call repeatedly — hiding an
     * already-hidden or not-installed app is a no-op.
     */
    fun disableAppStores(): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        var ok = true
        for (pkg in APP_STORE_PACKAGES) {
            if (!hideApp(pkg)) ok = false
        }
        return ok
    }

    fun enableAppStores(): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        var ok = true
        for (pkg in APP_STORE_PACKAGES) {
            if (!showApp(pkg)) ok = false
        }
        return ok
    }

    fun enableApp(packageName: String): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return showApp(packageName)
    }

    private fun hideApp(packageName: String): Boolean {
        return try {
            if (packageName == context.packageName) return true // never hide ourselves
            dpm.setApplicationHidden(adminComponent, packageName, true)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to hide $packageName: ${e.message}")
            false
        }
    }

    private fun showApp(packageName: String): Boolean {
        return try {
            dpm.setApplicationHidden(adminComponent, packageName, false)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show $packageName: ${e.message}")
            false
        }
    }

    // ── Bulk app visibility ─────────────────────────────────────────────────

    /** Returns true if a package is a pre-installed system app. */
    private fun isSystemApp(packageName: String): Boolean {
        return try {
            val flags = context.packageManager.getApplicationInfo(packageName, 0).flags
            (flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
        } catch (_: Exception) {
            true // can't check — assume protected
        }
    }

    /** Returns true if a package must never be hidden. */
    private fun isProtected(packageName: String): Boolean {
        if (packageName == context.packageName) return true
        return isSystemApp(packageName)
    }

    /**
     * Hides all installed apps except protected system packages and the MDM app.
     * @return number of apps hidden, or -1 on failure.
     */
    fun hideAllApps(): Int {
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "Not device owner — cannot hide apps")
            return -1
        }
        return try {
            val allApps = context.packageManager.getInstalledPackages(0).map { it.packageName }
            var count = 0
            allApps.forEach { pkg ->
                if (!isProtected(pkg)) {
                    if (dpm.setApplicationHidden(adminComponent, pkg, true)) {
                        count++
                    }
                }
            }
            Log.i(TAG, "Hidden $count apps (${allApps.size} total, ${allApps.size - count} protected)")
            count
        } catch (e: Exception) {
            Log.e(TAG, "Failed to hide all apps: ${e.message}")
            -1
        }
    }

    /**
     * Un-hides all previously hidden apps.
     * Uses GET_UNINSTALLED_PACKAGES to discover hidden apps too.
     * @return number of apps restored, or -1 on failure.
     */
    fun showAllApps(): Int {
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "Not device owner — cannot show apps")
            return -1
        }
        return try {
            @Suppress("DEPRECATION")
            val allApps = context.packageManager.getInstalledPackages(
                PackageManager.GET_UNINSTALLED_PACKAGES
            ).map { it.packageName }
            var count = 0
            allApps.forEach { pkg ->
                if (dpm.isApplicationHidden(adminComponent, pkg)) {
                    dpm.setApplicationHidden(adminComponent, pkg, false)
                    count++
                }
            }
            Log.i(TAG, "Restored $count hidden apps")
            count
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show all apps: ${e.message}")
            -1
        }
    }

    // ── App Configuration (Managed Configurations) ──────────────────────────

    /**
     * Injects configuration data (App Restrictions) into the specified packages.
     * If packages list is null or empty, it defaults to all apps currently allowed on the MDM launcher.
     * @return number of apps successfully configured.
     */
    fun setAppConfig(packages: List<String>?, config: Map<String, Any>): Int {
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "Not device owner — cannot set app config")
            return -1
        }

        // If no specific packages provided, apply to all launcher apps
        val targetPackages = if (packages.isNullOrEmpty()) {
            val prefs = context.getSharedPreferences(com.suguna.mdm.LauncherActivity.PREFS_NAME, Context.MODE_PRIVATE)
            prefs.getStringSet(com.suguna.mdm.LauncherActivity.KEY_LAUNCHER_APPS, emptySet())?.toList() ?: emptyList()
        } else {
            packages
        }

        // Always save student info and refresh launcher regardless of target packages
        val mdmPrefs = context.getSharedPreferences(com.suguna.mdm.LauncherActivity.PREFS_NAME, Context.MODE_PRIVATE)
        mdmPrefs.edit().apply {
            val name = config["student_name"]?.toString() ?: config["name"]?.toString()
            val enrollmentNumber = config["enrollment_number"]?.toString() ?: config["enrollmentNumber"]?.toString()
            val studentId = config["student_id"]?.toString() ?: config["studentId"]?.toString()
            if (!name.isNullOrEmpty()) putString(com.suguna.mdm.LauncherActivity.KEY_STUDENT_NAME, name)
            if (!enrollmentNumber.isNullOrEmpty()) putString(com.suguna.mdm.LauncherActivity.KEY_ENROLLMENT_NUMBER, enrollmentNumber)
            if (!studentId.isNullOrEmpty()) putString(com.suguna.mdm.LauncherActivity.KEY_STUDENT_ID, studentId)
        }.apply()

        if (targetPackages.isEmpty()) {
            context.sendBroadcast(android.content.Intent(com.suguna.mdm.LauncherActivity.ACTION_REFRESH_LAUNCHER).setPackage(context.packageName))
            return 0
        }

        // Convert the JSON map to an Android Bundle
        val bundle = android.os.Bundle()
        config.forEach { (key, value) ->
            when (value) {
                is String -> bundle.putString(key, value)
                is Boolean -> bundle.putBoolean(key, value)
                is Int -> bundle.putInt(key, value)
                is Double -> bundle.putDouble(key, value)
                // Numbers from Gson/Jackson are often parsed as Double even if they are integers
                is Number -> bundle.putInt(key, value.toInt())
                else -> bundle.putString(key, value.toString()) // Fallback for lists/objects
            }
        }

        var successCount = 0
        targetPackages.forEach { pkg ->
            try {
                dpm.setApplicationRestrictions(adminComponent, pkg, bundle)
                successCount++
                Log.i(TAG, "Applied managed config to $pkg")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to apply config to $pkg: ${e.message}")
            }
        }
        
        // Refresh launcher UI to show new student info
        context.sendBroadcast(android.content.Intent(com.suguna.mdm.LauncherActivity.ACTION_REFRESH_LAUNCHER).setPackage(context.packageName))
        
        return successCount
    }

    /**
     * Clears user data for the specified app package (API 28+).
     */
    fun clearAppData(packageName: String): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "Not device owner — cannot clear app data")
            return false
        }
        
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            return try {
                dpm.clearApplicationUserData(adminComponent, packageName, context.mainExecutor) { pkg, succeeded ->
                    Log.i(TAG, "Clear data for $pkg finished: $succeeded")
                }
                Log.i(TAG, "Clear app data requested for $packageName")
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to clear app data for $packageName: ${e.message}")
                false
            }
        } else {
            Log.w(TAG, "Clear app data requires Android 9 (API 28) or higher")
            return false
        }
    }

    /**
     * Blocks mandatory restricted apps (Settings, browsers, stores, etc.).
     * First tries setPackagesSuspended (safe — boot services still run).
     * For packages that cannot be suspended (e.g. Play Store), falls back
     * to setApplicationHidden — those are pure UI apps with no boot services.
     */
    fun hideMandatoryRestrictedApps(): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        val installed = MANDATORY_HIDDEN_PACKAGES.filter { isPackageInstalled(it) }.toTypedArray()
        if (installed.isEmpty()) return true

        // Try suspension first — safe for apps with system services
        val failedToSuspend = try {
            dpm.setPackagesSuspended(adminComponent, installed, true) ?: emptyArray()
        } catch (e: Exception) {
            Log.w(TAG, "setPackagesSuspended failed: ${e.message}")
            installed // treat all as failed, fall through to hide
        }

        // For packages that couldn't be suspended, fall back to setApplicationHidden
        for (pkg in failedToSuspend) {
            try {
                dpm.setApplicationHidden(adminComponent, pkg, true)
                Log.i(TAG, "Fallback hidden (not suspendable): $pkg")
            } catch (e: Exception) {
                Log.w(TAG, "Could not hide $pkg: ${e.message}")
            }
        }

        Log.i(TAG, "Restricted apps blocked: ${installed.size - failedToSuspend.size} suspended, ${failedToSuspend.size} hidden")
        return true
    }

    /**
     * Restores all mandatory restricted apps (called when MDM is disabled).
     */
    fun showMandatoryRestrictedApps(): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        val installed = MANDATORY_HIDDEN_PACKAGES.filter { isPackageInstalled(it) }.toTypedArray()
        if (installed.isEmpty()) return true
        try {
            dpm.setPackagesSuspended(adminComponent, installed, false)
        } catch (e: Exception) {
            Log.w(TAG, "setPackagesSuspended restore failed: ${e.message}")
        }
        for (pkg in installed) {
            try { dpm.setApplicationHidden(adminComponent, pkg, false) } catch (_: Exception) {}
        }
        Log.i(TAG, "Restored ${installed.size} restricted apps")
        return true
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            context.packageManager.getApplicationInfo(packageName, 0)
            true
        } catch (_: Exception) { false }
    }

    companion object {
        private const val TAG = "AppManager"
        private val APP_STORE_PACKAGES = listOf(
            "com.android.vending",
            "com.sec.android.app.samsungapps"
        )

        // Specific known UI apps that are always hidden in kiosk mode.
        // Safe to hide — none of these are boot-critical services.
        // Verified against Samsung Z7i device package list.
        val MANDATORY_HIDDEN_PACKAGES = listOf(
            // Settings
            "com.android.settings",
            "com.android.settings.intelligence",
            "com.samsung.android.settings",       // alternate Samsung Settings package
            // Browsers
            "com.android.chrome",
            "com.sec.android.app.sbrowser",       // Samsung Internet (not on all devices)
            "com.google.android.googlequicksearchbox", // Google app — has built-in browser
            "com.samsung.android.app.spage",      // Samsung Free panel — shows web content
            "org.mozilla.firefox",
            "com.brave.browser",
            "com.microsoft.emmx",                 // Edge
            "com.opera.browser",
            // App stores
            "com.android.vending",                // Google Play Store
            "com.sec.android.app.samsungapps",    // Samsung Galaxy Store
            // File manager — students can use to install APKs from Downloads
            "com.sec.android.app.myfiles",
            // Game launcher overlay
            "com.samsung.android.game.gamehome",
            // Gallery
            "com.sec.android.gallery3d",
            // Messages
            "com.samsung.android.messaging",
            "com.google.android.apps.messaging",
            // Camera
            "com.sec.android.app.camera",
            // YouTube
            "com.google.android.youtube",
            // Calendar
            "com.samsung.android.calendar",
            "com.google.android.calendar",
            // Phone / Dialer
            "com.samsung.android.dialer",
            "com.android.dialer",
            // Samsung Notes
            "com.samsung.android.app.notes",
            // My Galaxy
            "com.mygalaxy",
            // Maps
            "com.google.android.apps.maps",
            // OneDrive
            "com.microsoft.skydrive",
            // Gmail
            "com.google.android.gm",
            // Social media — WhatsApp
            "com.whatsapp",
            "com.whatsapp.w4b",                    // WhatsApp Business
            // Facebook family
            "com.facebook.katana",                 // Facebook
            "com.facebook.lite",                   // Facebook Lite
            "com.facebook.orca",                   // Messenger
            "com.facebook.mlite",                  // Messenger Lite
            // Instagram
            "com.instagram.android",
            // Snapchat
            "com.snapchat.android",
            // Twitter / X
            "com.twitter.android",
            "com.x.android",
            // TikTok
            "com.zhiliaoapp.musically",            // TikTok (global)
            "com.ss.android.ugc.trill",            // TikTok (alternate)
            // Telegram
            "org.telegram.messenger",
            "org.telegram.plus",
            // Discord
            "com.discord",
            // LinkedIn
            "com.linkedin.android",
            // Pinterest
            "com.pinterest",
            // Reddit
            "com.reddit.frontpage",
            // ShareChat & short-video apps (popular in India)
            "in.sharechat.sharechat",
            "com.sharechat.moj",                   // Moj
            "com.josh.android",                    // Josh
            "com.roposo.android",                  // Roposo
            // YouTube Shorts (covered by YouTube above, but alias package)
            "com.google.android.apps.youtube.music", // YouTube Music
        )
    }
}

