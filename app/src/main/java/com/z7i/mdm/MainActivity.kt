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

    /**
     * From the script that sets tablets up by cable. It comes before the app gets control, because Android closes the cable
     * connection at that moment. It is kept and only used once this app manages the tablet.
     */
    private fun takeCode(intent: Intent) {
        val code = intent.getStringExtra("setup_code")?.filter(Char::isLetterOrDigit) ?: return
        if (code.length == 12) Store.get(this).pendingToken = code
    }

    private val joinLater = Runnable { join() }

    /** Uses a waiting code as soon as this app has control and the internet is there. Nobody has to touch the tablet. */
    private fun join() {
        views.root.removeCallbacks(joinLater)
        val code = Store.get(this).pendingToken ?: return
        if (mdm.enforcer.isDeviceOwner) {
            mdm.enforcer.grantOwnPermissions()
            enroll(code)
        } else {
            busy(true)
            views.root.postDelayed(joinLater, 500)
        }
    }

    override fun onPause() {
        super.onPause()
        if (::views.isInitialized) views.root.removeCallbacks(joinLater)
    }

    override fun onResume() {
        super.onResume()
        if (!::views.isInitialized) return
        join()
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
                problem.isEmpty() -> {
                    busy(false)
                    views.body.setText(R.string.enroll_offline)
                    if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) views.root.postDelayed(joinLater, 10_000)
                }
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
