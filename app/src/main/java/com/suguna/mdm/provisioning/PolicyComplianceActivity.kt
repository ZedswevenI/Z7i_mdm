package com.suguna.mdm.provisioning

import android.app.Activity
import android.os.Bundle
import com.suguna.mdm.manager.UiRestrictionManager

/** Last step of Android setup: protects the tablet before anyone can use it, even without a network. */
class PolicyComplianceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiRestrictionManager(this).applyBaseline()
        setResult(RESULT_OK)
        finish()
    }
}
