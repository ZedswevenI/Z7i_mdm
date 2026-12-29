package com.z7i.mdm.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/** Whether a charger or computer is connected. Android's own isCharging says no while a weak one charges slowly. */
fun Context.isPluggedIn(): Boolean = (applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
