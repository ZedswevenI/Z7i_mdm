package com.suguna.mdm.provisioning

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import com.suguna.mdm.core.Store
import com.suguna.mdm.enforce.Enforcer

/** Last step of Android setup: protects the tablet before anyone can use it, even without a network. */
class PolicyComplianceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val extras: PersistableBundle? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, PersistableBundle::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE)
        }
        // From the QR code. Used up when the tablet joins, right after setup
        extras?.getString("enrollment_token")?.let { Store.get(this).pendingToken = it.filter(Char::isLetterOrDigit) }
        Enforcer(this).applyBaseline()
        setResult(RESULT_OK)
        finish()
    }
}
