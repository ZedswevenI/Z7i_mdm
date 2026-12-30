package com.z7i.mdm

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import com.z7i.mdm.core.Store
import com.z7i.mdm.databinding.ActivityMainBinding
import com.z7i.mdm.service.MdmWebSocketService
import com.z7i.mdm.sync.Mdm
import com.z7i.mdm.ui.WifiConnectActivity

/** Joins the tablet to the school: by itself after a QR code, otherwise with a typed code. Shows nothing afterwards. */
class MainActivity : AppCompatActivity() {
    private lateinit var views: ActivityMainBinding
    private lateinit var mdm: Mdm
    private var working = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mdm = Mdm.get(this)
        if (mdm.state.value.enrolled) return goHome()
        views = ActivityMainBinding.inflate(layoutInflater)
        setContentView(views.root)
        mdm.enforcer.grantOwnPermissions()
        views.enroll.setOnClickListener { submit() }
        views.code.setOnEditorActionListener { _, _, _ -> submit(); true }
        views.wifi.setOnClickListener { startActivity(Intent(this, WifiConnectActivity::class.java)) }
        if (!mdm.enforcer.isDeviceOwner) views.body.setText(R.string.enroll_not_owner)
        takeCode(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (::views.isInitialized) takeCode(intent)
    }

    /** From the script that sets tablets up by cable. The code is only worth something on a tablet that is already managed by this app. */
    private fun takeCode(intent: Intent) {
        val code = intent.getStringExtra("setup_code")?.filter(Char::isLetterOrDigit) ?: return
        if (code.length == 12 && mdm.enforcer.isDeviceOwner) Store.get(this).pendingToken = code
    }

    override fun onResume() {
        super.onResume()
        if (!::views.isInitialized) return
        Store.get(this).pendingToken?.let { enroll(it) }
    }

    private fun submit() {
        val code = views.code.text.toString().filter(Char::isLetterOrDigit)
        if (code.length != 12) { views.codeField.error = getString(R.string.enroll_short); return }
        enroll(code)
    }

    private fun enroll(code: String) {
        if (working) return
        working = true
        busy(true)
        // Kept until it was used, so a lost connection does not need a new code
        Store.get(this).pendingToken = code
        mdm.enroll(code) { problem ->
            working = false
            if (isDestroyed) return@enroll
            when {
                problem == null -> { MdmWebSocketService.start(this); goHome() }
                problem.isEmpty() -> { busy(false); views.body.setText(R.string.enroll_offline) }
                else -> { busy(false); views.codeField.error = problem }
            }
        }
    }

    private fun busy(on: Boolean) {
        views.enroll.isEnabled = !on
        views.codeField.isVisible = !on
        views.codeField.error = null
        views.body.setText(if (on) R.string.enroll_auto else R.string.enroll_body)
    }

    private fun goHome() {
        startActivity(Intent(this, LauncherActivity::class.java))
        finish()
    }
}
