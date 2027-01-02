package com.z7i.mdm.manager

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiEnterpriseConfig
import android.net.wifi.WifiManager
import android.os.Build

enum class Security { OPEN, /** Without a password, but encrypted ("Enhanced Open"). */ OPEN_ENCRYPTED, PASSWORD, PASSWORD_WPA3, COMPANY, OLD }

data class WifiNetwork(val name: String, val level: Int, val security: Security, val connected: Boolean, val saved: Boolean)

/**
 * Wi-Fi through the methods Android gives a Device Owner app. Students may join any network.
 * Passwords go to Android only: they are never stored, logged or sent by this app.
 */
@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
class NetworkManager(context: Context) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    fun ensureOn() { if (!wifi.isWifiEnabled) wifi.isWifiEnabled = true }
    fun scan(): Boolean = wifi.startScan()

    fun networks(): List<WifiNetwork> {
        val current = currentName()
        val here = wifi.connectionInfo?.bssid
        val saved = saved()
        // An open network can have the same name as one with a password. Both are shown
        val groups = wifi.scanResults.filter { !it.SSID.isNullOrBlank() }.groupBy { it.SSID to securityOf(it).isFree }
        return groups.map { (key, found) ->
            val (name, free) = key
            val best = found.maxBy { it.level }
            val connected = name == current && ((name to !free) !in groups || found.any { it.BSSID == here })
            WifiNetwork(name, WifiManager.calculateSignalLevel(best.level, 4), securityOf(best), connected, key in saved)
        }.sortedWith(compareByDescending<WifiNetwork> { it.connected }.thenByDescending { it.saved }.thenByDescending { it.level })
    }

    fun currentName(): String? = wifi.connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotEmpty() && it != WifiManager.UNKNOWN_SSID && wifi.connectionInfo.networkId != -1 }
    private fun saved(): Set<Pair<String, Boolean>> = runCatching { wifi.configuredNetworks.orEmpty().map { it.SSID.trim('"') to isFree(it) }.toSet() }.getOrDefault(emptySet())
    private fun isFree(c: WifiConfiguration) = (c.allowedKeyManagement[WifiConfiguration.KeyMgmt.NONE] && c.wepKeys.orEmpty().all { it == null }) || c.allowedKeyManagement[WifiConfiguration.KeyMgmt.OWE]

    /** Null while the network is not there, otherwise what Android found out about its internet. */
    fun internet(): Internet? {
        val c = wifiNetwork()?.let(connectivity::getNetworkCapabilities) ?: return null
        return when {
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> Internet.WORKS
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> Internet.SIGN_IN
            else -> Internet.NONE
        }
    }

    fun wifiNetwork(): Network? = connectivity.allNetworks.firstOrNull { connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }

    /** Joins a saved network. */
    fun join(name: String, free: Boolean): Boolean {
        val id = wifi.configuredNetworks.orEmpty().firstOrNull { it.SSID == "\"$name\"" && isFree(it) == free }?.networkId ?: return false
        return wifi.enableNetwork(id, true)
    }

    /** Adds a network and joins it. Returns its number so that a failed attempt can be undone, or -1. */
    fun add(name: String, security: Security, password: String, user: String = "", hidden: Boolean = false): Int {
        val config = WifiConfiguration().apply {
            SSID = "\"$name\""
            hiddenSSID = hidden
            when (security) {
                Security.OPEN -> allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                Security.OPEN_ENCRYPTED -> { if (Build.VERSION.SDK_INT < 30) return -1; setSecurityParams(WifiConfiguration.SECURITY_TYPE_OWE) }
                Security.PASSWORD -> preSharedKey = quoted(password)
                Security.PASSWORD_WPA3 -> { if (Build.VERSION.SDK_INT >= 30) setSecurityParams(WifiConfiguration.SECURITY_TYPE_SAE); preSharedKey = quoted(password) }
                Security.COMPANY -> {
                    if (Build.VERSION.SDK_INT < 33) return -1
                    setSecurityParams(WifiConfiguration.SECURITY_TYPE_EAP)
                    enterpriseConfig = WifiEnterpriseConfig().apply {
                        eapMethod = WifiEnterpriseConfig.Eap.PEAP
                        phase2Method = WifiEnterpriseConfig.Phase2.MSCHAPV2
                        identity = user
                        this.password = password
                        // Remembers the server's certificate from the first connection and refuses any other later
                        enableTrustOnFirstUse(true)
                    }
                }
                Security.OLD -> return -1
            }
        }
        val id = if (Build.VERSION.SDK_INT >= 31) wifi.addNetworkPrivileged(config).networkId else wifi.addNetwork(config)
        return if (id != -1 && wifi.enableNetwork(id, true)) id else -1
    }

    fun remove(id: Int) { wifi.removeNetwork(id) }

    fun forget(name: String) = wifi.configuredNetworks.orEmpty().filter { it.SSID == "\"$name\"" }.forEach { wifi.removeNetwork(it.networkId) }

    /** 64 hexadecimal digits are a ready-made key; everything else is a password, with its spaces. */
    private fun quoted(p: String) = if (p.length == 64 && p.all { it in "0123456789abcdefABCDEF" }) p else "\"$p\""

    companion object {
        fun securityOf(r: ScanResult): Security = securityOf(r.capabilities.orEmpty())
        fun securityOf(text: String): Security = when {
            "EAP" in text && "PSK" !in text -> Security.COMPANY
            "PSK" in text -> Security.PASSWORD
            "SAE" in text -> Security.PASSWORD_WPA3
            "WEP" in text -> Security.OLD
            // In transition such a network also has an ordinary open half, which every tablet can join
            "OWE" in text && "OWE_TRANSITION" !in text -> Security.OPEN_ENCRYPTED
            else -> Security.OPEN
        }
    }
}

/** No password is asked. */
val Security.isFree get() = this == Security.OPEN || this == Security.OPEN_ENCRYPTED

enum class Internet { WORKS, SIGN_IN, NONE }
