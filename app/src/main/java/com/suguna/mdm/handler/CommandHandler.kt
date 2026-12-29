package com.suguna.mdm.handler

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.suguna.mdm.admin.MdmDeviceAdminReceiver
import com.suguna.mdm.manager.AppInstallerManager
import com.suguna.mdm.manager.AppManager
import com.suguna.mdm.manager.DeviceInfoManager
import com.suguna.mdm.manager.LauncherManager
import com.suguna.mdm.manager.NetworkManager
import com.suguna.mdm.manager.UiRestrictionManager
import com.suguna.mdm.model.CommandResult
import com.suguna.mdm.model.CommandType
import com.suguna.mdm.model.CommandType.*
import com.suguna.mdm.model.MdmCommand
import com.suguna.mdm.model.ResultStatus

class CommandHandler(private val context: Context) {

    private val networkManager = NetworkManager(context)
    private val appManager = AppManager(context)
    private val uiRestrictionManager = UiRestrictionManager(context)
    private val launcherManager = LauncherManager(context)
    private val deviceInfoManager = DeviceInfoManager(context)
    private val appInstallerManager = AppInstallerManager(context)
    private val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val adminComponent = ComponentName(context, MdmDeviceAdminReceiver::class.java)
    private val deviceId = deviceInfoManager.getDeviceId()

    fun handle(command: MdmCommand): CommandResult {
        Log.i(TAG, "Handling command: ${command.type} [${command.commandId}]")

        val (success, message) = when (command.type) {
            ENABLE_WIFI ->
                networkManager.setWifiEnabled(true) to "Wi-Fi enabled"
            DISABLE_WIFI ->
                networkManager.setWifiEnabled(false) to "Wi-Fi disabled"
            
            CONNECT_WIFI -> {
                val ssid = command.payload["ssid"] as? String ?: ""
                val password = command.payload["password"] as? String
                networkManager.connectWifi(ssid, password) to "Connected to $ssid"
            }

            ENABLE_MOBILE_DATA ->
                networkManager.setMobileDataEnabled(true) to "Mobile data enabled"
            DISABLE_MOBILE_DATA ->
                networkManager.setMobileDataEnabled(false) to "Mobile data disabled"

            ENABLE_STATUS_BAR ->
                uiRestrictionManager.setStatusBarDisabled(false) to "Status bar enabled"
            DISABLE_STATUS_BAR ->
                uiRestrictionManager.setStatusBarDisabled(true) to "Status bar disabled"

            LOCK_SCREEN ->
                uiRestrictionManager.lockScreen() to "Screen locked"

            SET_APP_ALLOWLIST -> {
                @Suppress("UNCHECKED_CAST")
                val apps = command.payload["apps"] as? List<Map<String, Any>> ?: emptyList()
                val packages = apps.mapNotNull { it["packageName"] as? String }

                // Queue installs for apps not yet on the device
                apps.forEach { app ->
                    val pkg = app["packageName"] as? String ?: return@forEach
                    val url = app["appUrl"] as? String ?: return@forEach
                    if (url.isNotBlank() && !isAppInstalled(pkg)) {
                        appInstallerManager.installAppFromUrl(url, pkg)
                    }
                }

                // Update launcher grid
                val prefs = context.getSharedPreferences(
                    com.suguna.mdm.LauncherActivity.PREFS_NAME, Context.MODE_PRIVATE
                )
                prefs.edit()
                    .putStringSet(com.suguna.mdm.LauncherActivity.KEY_LAUNCHER_APPS, packages.toSet())
                    .apply()
                // Save pkg→url map so info dialog can trigger installs/updates
                val urlMap = org.json.JSONObject()
                apps.forEach { app ->
                    val pkg = app["packageName"] as? String ?: return@forEach
                    val url = app["appUrl"] as? String ?: return@forEach
                    if (url.isNotBlank()) urlMap.put(pkg, url)
                }
                prefs.edit().putString(com.suguna.mdm.LauncherActivity.KEY_LAUNCHER_APP_URLS, urlMap.toString()).apply()
                context.sendBroadcast(
                    android.content.Intent(com.suguna.mdm.LauncherActivity.ACTION_REFRESH_LAUNCHER)
                        .setPackage(context.packageName)
                )
                true to "App allowlist set with ${packages.size} apps"
            }

            CLEAR_APP_ALLOWLIST -> {
                appManager.clearAppAllowlist()
                true to "App allowlist cleared — all apps visible"
            }

            ENABLE_APP -> {
                val pkg = command.payload["packageName"] as? String ?: ""
                appManager.enableApp(pkg) to "App enabled: $pkg"
            }

            DISABLE_APP -> {
                val pkg = command.payload["packageName"] as? String ?: ""
                appManager.disableApp(pkg) to "App disabled: $pkg"
            }

            SET_APP_CONFIG -> {
                @Suppress("UNCHECKED_CAST")
                val packages = command.payload["packages"] as? List<String>
                @Suppress("UNCHECKED_CAST")
                val config = command.payload["config"] as? Map<String, Any> ?: emptyMap()
                val count = appManager.setAppConfig(packages, config)
                (count >= 0) to if (count >= 0) "Applied config to $count apps" else "Not device owner"
            }
            CLEAR_APP_DATA -> {
                val pkg = command.payload["packageName"] as? String ?: ""
                appManager.clearAppData(pkg) to "Clearing app data for $pkg"
            }

            INSTALL_APP -> {
                val url = command.payload["url"] as? String ?: ""
                appInstallerManager.installAppFromUrl(url) to "Download started for APK"
            }

            GET_DEVICE_INFO ->
                true to deviceInfoManager.getDeviceInfo().toString()

            REBOOT -> {
                rebootDevice() to "Reboot initiated"
            }

            BLOCK_USB_DEBUGGING ->
                uiRestrictionManager.setUsbDebuggingBlocked(true) to "USB debugging blocked"
            ALLOW_USB_DEBUGGING ->
                uiRestrictionManager.setUsbDebuggingBlocked(false) to "USB debugging allowed"

            BLOCK_FACTORY_RESET ->
                uiRestrictionManager.setFactoryResetBlocked(true) to "Factory reset blocked"
            ALLOW_FACTORY_RESET ->
                uiRestrictionManager.setFactoryResetBlocked(false) to "Factory reset allowed"

            BLOCK_SAFE_BOOT ->
                uiRestrictionManager.setSafeBootBlocked(true) to "Safe mode blocked"
            ALLOW_SAFE_BOOT ->
                uiRestrictionManager.setSafeBootBlocked(false) to "Safe mode allowed"

            BLOCK_APP_STORES ->
                appManager.disableAppStores() to "App stores blocked"
            ALLOW_APP_STORES ->
                appManager.enableAppStores() to "App stores allowed"

            SET_LAUNCHER_APPS -> {
                @Suppress("UNCHECKED_CAST")
//                val packages = command.payload["packages"] as? List<String> ?: emptyList()
//                val count = launcherManager.setLauncherApps(packages)
                true to "Launcher set with 0 apps"
            }
            ENABLE_MDM_LAUNCHER ->
                launcherManager.enableMdmLauncher() to "MDM launcher enabled as home screen"
            DISABLE_MDM_LAUNCHER ->
                launcherManager.disableMdmLauncher() to "Stock launcher restored"

            DISABLE_RECENT_APPS ->
                launcherManager.setRecentAppsDisabled(true) to "Recent apps disabled"
            ENABLE_RECENT_APPS ->
                launcherManager.setRecentAppsDisabled(false) to "Recent apps enabled"

            DISABLE_VOLUME_BUTTONS ->
                uiRestrictionManager.setVolumeButtonDisabled(true) to "Volume buttons disabled"
            ENABLE_VOLUME_BUTTONS ->
                uiRestrictionManager.setVolumeButtonDisabled(false) to "Volume buttons enabled"

            SET_VOLUME -> {
                val level = (command.payload["level"] as? Number)?.toInt() ?: 50
                uiRestrictionManager.setVolume(level) to "Volume set to $level%"
            }
            SET_BRIGHTNESS -> {
                val level = (command.payload["level"] as? Number)?.toInt() ?: 50
                uiRestrictionManager.setBrightness(level) to "Brightness set to $level%"
            }

            REMOVE_MDM ->
                removeMdm() to "MDM removed — device is now normal"

            FACTORY_RESET ->
                factoryReset() to "Factory reset initiated"

            REQUEST_SCREENSHOT ->
                false to "Handled asynchronously"

            CommandType.SET_WALLPAPER -> {
                val url = command.payload["url"] as? String ?: ""
                setWallpaper(url) to "Wallpaper set"
            }

            CommandType.CLEAR_DOWNLOADS -> {
                val deleted = clearDownloads()
                true to "Cleared $deleted downloaded file(s) from cache"
            }

            GET_LOCATION ->
                false to "Handled asynchronously"
        }

        return CommandResult(
            commandId = command.commandId,
            deviceId = deviceId,
            status = if (success) ResultStatus.SUCCESS else ResultStatus.FAILURE,
            message = message
        )
    }

    private fun isAppInstalled(packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun removeMdm(): Boolean {
        return try {
            // Re-enable the app icon first so user can uninstall manually if needed
            val mainComponent = ComponentName(context, Class.forName("com.suguna.mdm.MainActivity"))
            context.packageManager.setComponentEnabledSetting(
                mainComponent,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            // Clear all restrictions before removing
            appManager.clearAppAllowlist()
            uiRestrictionManager.setStatusBarDisabled(false)
            launcherManager.disableMdmLauncher() // Restore stock launcher
            // Remove device owner — after this the app can be uninstalled normally
            dpm.clearDeviceOwnerApp(context.packageName)
            Log.i(TAG, "Device Owner removed — MDM deactivated")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to remove MDM: ${e.message}")
            false
        }
    }

    private fun factoryReset(): Boolean {
        return try {
            // From Android 14 on, wipeData() refuses to erase the whole tablet
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                dpm.wipeDevice(0)
            } else {
                dpm.wipeData(0)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to factory reset: ${e.message}")
            false
        }
    }

    private fun setWallpaper(url: String): Boolean {
        if (url.isBlank()) return false
        Thread {
            val wm = android.app.WallpaperManager.getInstance(context)
            val cacheFile = java.io.File(context.cacheDir, WALLPAPER_CACHE_FILE)

            // Use OkHttp — handles HTTPS, redirects, and large images properly
            val bitmap = try {
                val client = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()
                val request = okhttp3.Request.Builder().url(url).build()
                val response = client.newCall(request).execute()
                val bytes = response.body?.bytes()
                if (bytes != null) android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                else null
            } catch (e: Exception) {
                Log.w(TAG, "Wallpaper download failed — trying cache: ${e.message}")
                null
            }

            if (bitmap != null) {
                // Cache for offline use
                try {
                    java.io.FileOutputStream(cacheFile).use { out ->
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                    }
                    Log.i(TAG, "Wallpaper cached — notifying launcher")
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to cache wallpaper: ${e.message}")
                }
            } else if (!cacheFile.exists()) {
                Log.i(TAG, "No wallpaper available — keeping default background")
                return@Thread
            }

            // Notify launcher to update its background
            val intent = android.content.Intent(com.suguna.mdm.LauncherActivity.ACTION_UPDATE_WALLPAPER)
                .setPackage(context.packageName)
            context.sendBroadcast(intent)
        }.start()
        return true
    }

    private fun rebootDevice(): Boolean {
        return try {
            dpm.reboot(adminComponent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reboot: ${e.message}")
            false
        }
    }

    private fun clearDownloads(): Int {
        var count = 0
        val cacheDir = context.cacheDir
        cacheDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".apk")) {
                if (file.delete()) {
                    count++
                    Log.i(TAG, "Deleted cached APK: ${file.name}")
                } else {
                    Log.w(TAG, "Failed to delete: ${file.name}")
                }
            }
        }
        return count
    }

    companion object {
        private const val TAG = "CommandHandler"
        private const val WALLPAPER_CACHE_FILE = "mdm_wallpaper_cache.jpg"
    }
}
