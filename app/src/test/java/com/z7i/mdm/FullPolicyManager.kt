package com.z7i.mdm

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDevicePolicyManager

/** Adds the settings Robolectric 4.13 leaves out. They only remember what was asked; real behaviour is tested on a tablet. */
@Implements(DevicePolicyManager::class)
class FullPolicyManager : ShadowDevicePolicyManager() {
    private var captureBlocked = false
    var statusBarBlocked = false
        private set

    @Implementation fun setScreenCaptureDisabled(admin: ComponentName, disabled: Boolean) { captureBlocked = disabled }
    @Implementation fun getScreenCaptureDisabled(admin: ComponentName?): Boolean = captureBlocked
    private var usbData = true
    @Implementation fun setSystemSetting(admin: ComponentName, setting: String, value: String) { android.provider.Settings.System.putInt(org.robolectric.RuntimeEnvironment.getApplication().contentResolver, setting, value.toInt()) }
    @Implementation(minSdk = 31) fun canUsbDataSignalingBeDisabled(): Boolean = true
    @Implementation(minSdk = 31) fun setUsbDataSignalingEnabled(enabled: Boolean) { usbData = enabled }
    @Implementation(minSdk = 31) public override fun isUsbDataSignalingEnabled(): Boolean = usbData

    /** Apps that are left out without a word, and how often. */
    val overlooked = mutableMapOf<String, Int>()

    @Implementation public override fun setPackagesSuspended(admin: ComponentName?, names: Array<String>, on: Boolean): Array<String> {
        val left = names.filter { on && (overlooked[it] ?: 0) > 0 }.onEach { overlooked.merge(it, -1, Int::plus) }
        return super.setPackagesSuspended(admin, (names.toList() - left.toSet()).toTypedArray(), on)
    }

    /** How often each app was told about its settings. */
    val told = mutableMapOf<String, Int>()

    @Implementation public override fun setApplicationRestrictions(admin: ComponentName, packageName: String, settings: android.os.Bundle) {
        told.merge(packageName, 1, Int::plus)
        super.setApplicationRestrictions(admin, packageName, settings)
    }

    @Implementation fun setSecureSetting(admin: ComponentName, name: String, value: String?) {
        android.provider.Settings.Secure.putString(org.robolectric.RuntimeEnvironment.getApplication().contentResolver, name, value)
    }
    @Implementation fun setStatusBarDisabled(admin: ComponentName, disabled: Boolean): Boolean { statusBarBlocked = disabled; return true }
}
