package com.z7i.mdm.core

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/** Time from the server, so changing the tablet's clock neither starts nor ends an exam. */
class TrustedClock(context: Context) {
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences("mdm_clock", Context.MODE_PRIVATE)

    private fun boot() = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1)

    fun set(serverTime: Long) {
        prefs.edit().putLong(SERVER, serverTime).putLong(ELAPSED, SystemClock.elapsedRealtime()).putInt(BOOT, boot()).apply()
    }

    /** True once the server has given the time since the last restart. */
    fun isConfirmed(): Boolean = prefs.contains(SERVER) && prefs.getInt(BOOT, -2) == boot()

    /** A time that has certainly passed. Without the server since the last restart, a hotspot could have given the tablet a false time. */
    fun certain(): Long = if (isConfirmed()) now() else prefs.getLong(SERVER, 0)

    /** Remembers how late it is, for the time after a restart without the server. */
    fun checkpoint() { if (isConfirmed()) set(now()) }

    fun now(): Long {
        val server = prefs.getLong(SERVER, 0)
        if (isConfirmed()) return server + SystemClock.elapsedRealtime() - prefs.getLong(ELAPSED, 0)
        // After a restart without network: the tablet's own clock, but never before the last known server time
        return maxOf(System.currentTimeMillis(), server)
    }

    private companion object {
        const val SERVER = "server"
        const val ELAPSED = "elapsed"
        const val BOOT = "boot"
    }
}
