package com.suguna.mdm.manager

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings

class DeviceInfoManager(private val context: Context) {

    fun getDeviceId(): String {
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
    }

    fun getDeviceInfo(): Map<String, String> {
        return mapOf(
            "deviceId" to getDeviceId(),
            "deviceName" to (Build.MODEL ?: "Unknown"),
            "manufacturer" to (Build.MANUFACTURER ?: "Unknown"),
            "model" to (Build.MODEL ?: "Unknown"),
            "androidVersion" to Build.VERSION.RELEASE,
            "sdkVersion" to Build.VERSION.SDK_INT.toString(),
            "serialNumber" to getSerial(),
            "batteryLevel" to getBatteryLevel().toString(),
            "mdmVersion" to getMdmVersion()
        )
    }

    fun getMdmVersion(): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
        } catch (_: Exception) { "?" }
    }

    private fun getBatteryLevel(): Int {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }

    private fun getSerial(): String {
        return try {
            Build.getSerial()
        } catch (e: SecurityException) {
            "N/A"
        }
    }
}
