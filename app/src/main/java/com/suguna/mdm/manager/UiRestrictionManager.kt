package com.suguna.mdm.manager

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import com.suguna.mdm.admin.MdmDeviceAdminReceiver

class UiRestrictionManager(private val context: Context) {

    private val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private val adminComponent = ComponentName(context, MdmDeviceAdminReceiver::class.java)

    fun setStatusBarDisabled(disabled: Boolean): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "Not device owner — cannot control status bar")
            return false
        }
        return try {
            dpm.setStatusBarDisabled(adminComponent, disabled)
            Log.i(TAG, "Status bar ${if (disabled) "disabled" else "enabled"}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set status bar: ${e.message}")
            false
        }
    }

    /** Restrictions every managed tablet has from the moment it is set up. Each one is tried on its own. */
    fun applyBaseline() {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return
        listOf(
            UserManager.DISALLOW_DEBUGGING_FEATURES,
            UserManager.DISALLOW_FACTORY_RESET,
            UserManager.DISALLOW_SAFE_BOOT,
            UserManager.DISALLOW_ADD_USER,
            UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES
        ).forEach { restriction ->
            try {
                dpm.addUserRestriction(adminComponent, restriction)
            } catch (e: Exception) {
                Log.e(TAG, "Baseline restriction $restriction failed: ${e.message}")
            }
        }
    }

    fun setUsbDebuggingBlocked(blocked: Boolean): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return try {
            // Blocks USB debugging (ADB) — students cannot connect via USB to tamper
            if (blocked) {
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES)
            } else {
                dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES)
            }
            Log.i(TAG, "USB debugging ${if (blocked) "blocked" else "allowed"}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set USB debugging: ${e.message}")
            false
        }
    }

    fun setFactoryResetBlocked(blocked: Boolean): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return try {
            if (blocked) {
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_FACTORY_RESET)
            } else {
                dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_FACTORY_RESET)
            }
            Log.i(TAG, "Factory reset ${if (blocked) "blocked" else "allowed"}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set factory reset restriction: ${e.message}")
            false
        }
    }

    fun setSafeBootBlocked(blocked: Boolean): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return try {
            // DISALLOW_SAFE_BOOT removes the "Safe mode" option from the power-off
            // long-press menu entirely — without it, booting into safe mode disables
            // this app (and all restrictions) since it's a third-party app.
            if (blocked) {
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_SAFE_BOOT)
            } else {
                dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_SAFE_BOOT)
            }
            Log.i(TAG, "Safe boot ${if (blocked) "blocked" else "allowed"}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set safe boot restriction: ${e.message}")
            false
        }
    }

    fun setSettingsBlocked(blocked: Boolean): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return try {
            if (blocked) {
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_CONFIG_WIFI)
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS)
            } else {
                dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_CONFIG_WIFI)
                dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set settings restriction: ${e.message}")
            false
        }
    }

    fun lockScreen(): Boolean {
        return try {
            dpm.lockNow()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to lock screen: ${e.message}")
            false
        }
    }

    fun setKeyguardDisabled(disabled: Boolean): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return try {
            dpm.setKeyguardDisabled(adminComponent, disabled)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set keyguard: ${e.message}")
            false
        }
    }

    fun setVolumeButtonDisabled(disabled: Boolean): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return try {
            if (disabled) {
                dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_ADJUST_VOLUME)
            } else {
                dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_ADJUST_VOLUME)
            }
            Log.i(TAG, "Volume button ${if (disabled) "disabled" else "enabled"}")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set volume restriction: ${e.message}")
            false
        }
    }

    fun setVolume(level: Int): Boolean {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val volume = (level / 100f * maxVolume).toInt().coerceIn(0, maxVolume)
            
            // Set for both music and ring
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
            audioManager.setStreamVolume(AudioManager.STREAM_RING, volume, 0)
            Log.i(TAG, "Volume set to $level% ($volume/$maxVolume)")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set volume: ${e.message}")
            false
        }
    }

    fun setBrightness(level: Int): Boolean {
        if (!dpm.isDeviceOwnerApp(context.packageName)) return false
        return try {
            val brightness = (level / 100f * 255).toInt().coerceIn(0, 255)
            
            // For API 28+ Device Owners can directly set system settings
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                dpm.setSystemSetting(adminComponent, Settings.System.SCREEN_BRIGHTNESS_MODE, "0")
                dpm.setSystemSetting(adminComponent, Settings.System.SCREEN_BRIGHTNESS, brightness.toString())
                Log.i(TAG, "Brightness set to $level% ($brightness/255) via DPM")
                true
            } else {
                // For older Android versions, we need WRITE_SETTINGS permission
                try {
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
                    Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, brightness)
                    Log.i(TAG, "Brightness set to $level% ($brightness/255) via Settings provider")
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to set brightness (might need WRITE_SETTINGS permission): ${e.message}")
                    false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set brightness: ${e.message}")
            false
        }
    }

    companion object {
        private const val TAG = "UiRestrictionManager"
    }
}
