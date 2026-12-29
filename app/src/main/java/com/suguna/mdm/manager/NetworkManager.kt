package com.suguna.mdm.manager

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.suguna.mdm.admin.MdmDeviceAdminReceiver

class NetworkManager(private val context: Context) {

    private val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val adminComponent = ComponentName(context, MdmDeviceAdminReceiver::class.java)
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    fun setWifiEnabled(enabled: Boolean): Boolean {
        return try {
            @Suppress("DEPRECATION")
            wifiManager.isWifiEnabled = enabled
            Log.i(TAG, "Wi-Fi ${if (enabled) "enabled" else "disabled"}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to toggle Wi-Fi: ${e.message}")
            false
        }
    }

    fun setMobileDataEnabled(enabled: Boolean): Boolean {
        return try {
            if (!dpm.isDeviceOwnerApp(context.packageName)) {
                Log.w(TAG, "Not device owner — cannot toggle mobile data")
                return false
            }
            dpm.setGlobalSetting(adminComponent, "mobile_data", if (enabled) "1" else "0")
            Log.i(TAG, "Mobile data ${if (enabled) "enabled" else "disabled"}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to toggle mobile data: ${e.message}")
            false
        }
    }

    fun isWifiEnabled(): Boolean = wifiManager.isWifiEnabled

    /**
     * Connects to a Wi-Fi network. Uses the deprecated but reliable addNetwork() API which
     * Device Owner apps can call on all Android versions including Android 10+.
     * Returns true if the connection attempt was initiated successfully.
     * Actual connectivity status must be verified by polling getCurrentSsid().
     */
    @Suppress("DEPRECATION")
    fun connectWifi(ssid: String, password: String?, wpa3Only: Boolean = false): Boolean {
        return try {
            if (!wifiManager.isWifiEnabled) {
                wifiManager.isWifiEnabled = true
                Thread.sleep(800)
            }

            // Remove any existing saved configs for this SSID to avoid conflicts
            wifiManager.configuredNetworks
                ?.filter { it.SSID == "\"$ssid\"" }
                ?.forEach { wifiManager.removeNetwork(it.networkId) }

            val config = android.net.wifi.WifiConfiguration().apply {
                this.SSID = "\"$ssid\""
                if (!password.isNullOrEmpty()) {
                    if (wpa3Only && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setSecurityParams(android.net.wifi.WifiConfiguration.SECURITY_TYPE_SAE)
                    }
                    preSharedKey = "\"$password\""
                } else {
                    allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.NONE)
                }
            }

            val netId = wifiManager.addNetwork(config)
            if (netId == -1) {
                Log.w(TAG, "addNetwork returned -1 for $ssid — ensure app is Device Owner")
                return false
            }

            wifiManager.disconnect()
            val enabled = wifiManager.enableNetwork(netId, true)
            wifiManager.reconnect()
            Log.i(TAG, "connectWifi $ssid: netId=$netId enabled=$enabled")
            enabled
        } catch (e: Exception) {
            Log.e(TAG, "connectWifi failed: ${e.message}")
            false
        }
    }

    /**
     * Forgets a saved Wi-Fi network by SSID — removes its configuration so the
     * device will no longer auto-connect to it. Returns true if a matching saved
     * config was found and removed.
     */
    @Suppress("DEPRECATION")
    fun forgetNetwork(ssid: String): Boolean {
        return try {
            val matches = wifiManager.configuredNetworks
                ?.filter { it.SSID == "\"$ssid\"" }
                ?: emptyList()
            if (matches.isEmpty()) {
                Log.w(TAG, "forgetNetwork: no saved config found for $ssid")
                return false
            }
            matches.forEach { wifiManager.removeNetwork(it.networkId) }
            wifiManager.saveConfiguration()
            Log.i(TAG, "Forgot Wi-Fi network: $ssid")
            true
        } catch (e: Exception) {
            Log.e(TAG, "forgetNetwork failed: ${e.message}")
            false
        }
    }

    /**
     * Returns true if [ssid] has a saved configuration on this device.
     */
    fun isSavedNetwork(ssid: String): Boolean {
        @Suppress("DEPRECATION")
        return wifiManager.configuredNetworks?.any { it.SSID == "\"$ssid\"" } ?: false
    }

    /**
     * Returns the SSID of the currently connected Wi-Fi network, or null if not connected.
     */
    @Suppress("DEPRECATION")
    fun getCurrentSsid(): String? {
        val ssid = wifiManager.connectionInfo?.ssid?.trim('"') ?: return null
        return ssid.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
    }

    companion object {
        private const val TAG = "NetworkManager"
    }
}
