package com.suguna.mdm

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDevicePolicyManager

/** Adds the two settings Robolectric 4.13 leaves out. They only remember what was asked; real behaviour is tested on a tablet. */
@Implements(DevicePolicyManager::class)
class FullPolicyManager : ShadowDevicePolicyManager() {
    private var captureBlocked = false
    var statusBarBlocked = false
        private set

    @Implementation fun setScreenCaptureDisabled(admin: ComponentName, disabled: Boolean) { captureBlocked = disabled }
    @Implementation fun getScreenCaptureDisabled(admin: ComponentName?): Boolean = captureBlocked
    @Implementation fun setStatusBarDisabled(admin: ComponentName, disabled: Boolean): Boolean { statusBarBlocked = disabled; return true }
}
