package com.suguna.mdm.manager

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat

class DeviceLocationManager(private val context: Context) {

    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private val TIMEOUT_MS = 15_000L

    fun getCurrentLocation(callback: (Location?) -> Unit) {
        if (!hasLocationPermission()) {
            Log.w(TAG, "Location permission not granted")
            callback(null)
            return
        }

        val gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        val networkEnabled = locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)

        if (!gpsEnabled && !networkEnabled) {
            Log.w(TAG, "No location provider enabled")
            callback(null)
            return
        }

        // Return last known location immediately if fresh enough (< 2 min old)
        val lastKnown = getBestLastKnown()
        if (lastKnown != null && System.currentTimeMillis() - lastKnown.time < 120_000) {
            Log.i(TAG, "Returning fresh last-known location")
            callback(lastKnown)
            return
        }

        var responded = false
        val listeners = mutableListOf<Pair<String, LocationListener>>()

        val timeoutRunnable = Runnable {
            if (!responded) {
                responded = true
                listeners.forEach { (provider, listener) ->
                    try { locationManager.removeUpdates(listener) } catch (_: Exception) {}
                }
                Log.w(TAG, "Location request timed out — returning last known")
                callback(getBestLastKnown())
            }
        }

        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!responded) {
                    responded = true
                    handler.removeCallbacks(timeoutRunnable)
                    listeners.forEach { (provider, l) ->
                        try { locationManager.removeUpdates(l) } catch (_: Exception) {}
                    }
                    Log.i(TAG, "Got location from ${location.provider}: ${location.latitude}, ${location.longitude}")
                    callback(location)
                }
            }
            @Deprecated("Deprecated in API 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }

        try {
            if (gpsEnabled) {
                locationManager.requestSingleUpdate(LocationManager.GPS_PROVIDER, listener, Looper.getMainLooper())
                listeners.add(LocationManager.GPS_PROVIDER to listener)
            }
            if (networkEnabled) {
                locationManager.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, listener, Looper.getMainLooper())
                listeners.add(LocationManager.NETWORK_PROVIDER to listener)
            }
            handler.postDelayed(timeoutRunnable, TIMEOUT_MS)
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException requesting location: ${e.message}")
            callback(null)
        }
    }

    private fun getBestLastKnown(): Location? {
        var best: Location? = null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        for (provider in providers) {
            try {
                val loc = locationManager.getLastKnownLocation(provider) ?: continue
                if (best == null || loc.accuracy < best.accuracy) best = loc
            } catch (_: SecurityException) {}
        }
        return best
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
               ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val TAG = "DeviceLocationManager"
    }
}
