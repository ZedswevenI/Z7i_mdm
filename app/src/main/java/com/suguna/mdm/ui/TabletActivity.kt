package com.suguna.mdm.ui

import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.slider.Slider
import com.suguna.mdm.BuildConfig
import com.suguna.mdm.R
import com.suguna.mdm.core.ControlResult.Status
import com.suguna.mdm.core.Store
import com.suguna.mdm.databinding.ActivityTabletBinding
import com.suguna.mdm.sync.Mdm
import com.suguna.mdm.sync.UiState
import kotlinx.coroutines.launch

/** Facts about the tablet, brightness, and the way in for staff. */
class TabletActivity : AppCompatActivity() {
    private lateinit var views: ActivityTabletBinding
    private lateinit var mdm: Mdm

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mdm = Mdm.get(this)
        views = ActivityTabletBinding.inflate(layoutInflater)
        setContentView(views.root)
        findViewById<android.widget.TextView>(R.id.barTitle).setText(R.string.tablet_title)
        findViewById<android.view.View>(R.id.back).setOnClickListener { finish() }
        findViewById<android.view.View>(R.id.action).setOnClickListener { mdm.sync() }
        views.brightness.value = (Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) * 100f / 255).coerceIn(5f, 100f)
        views.brightness.addOnChangeListener { _, value, byUser ->
            // Shown at once in this window, stored when the finger is lifted
            if (byUser) window.attributes = window.attributes.apply { screenBrightness = value / 100 }
        }
        views.brightness.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) = mdm.enforcer.setBrightness(slider.value.toInt())
        })
        views.staff.setOnClickListener { askStaffCode("maintenance", R.string.staff_access) { finish() } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { mdm.state.collect(::show) } }
    }

    private fun show(state: UiState) {
        val updated = if (state.lastSyncAt == 0L) getString(R.string.tablet_never) else DateUtils.getRelativeTimeSpanString(state.lastSyncAt, mdm.now(), DateUtils.MINUTE_IN_MILLIS).toString()
        views.status.removeAllViews()
        views.status.addRow(
            if (state.online) R.drawable.ic_wifi else R.drawable.ic_offline, if (state.online) R.color.good else R.color.warn,
            getString(R.string.tablet_status), if (state.online) null else getString(R.string.offline_help), getString(if (state.syncing) R.string.syncing else if (state.online) R.string.online else R.string.offline)
        )
        views.status.addRow(R.drawable.ic_refresh, R.color.ink_soft, getString(R.string.tablet_updated), value = updated)
        views.status.addRow(R.drawable.ic_exam, R.color.ink_soft, getString(R.string.tablet_student), value = state.policy?.student?.name ?: getString(R.string.tablet_nobody))
        views.status.addRow(R.drawable.ic_tablet, R.color.ink_soft, getString(R.string.tablet_id), value = Store.get(this).deviceId?.take(8) ?: "—")
        views.status.addRow(R.drawable.ic_shield, R.color.ink_soft, getString(R.string.tablet_version), value = BuildConfig.VERSION_NAME)
        for ((name, problem) in state.installs) {
            val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(name, 0)).toString() }.getOrDefault(name)
            views.status.addRow(if (problem == null) R.drawable.ic_refresh else R.drawable.ic_alert, if (problem == null) R.color.accent else R.color.warn, getString(if (problem == null) R.string.installing else R.string.install_failed, label), problem)
        }

        views.controls.removeAllViews()
        val active = state.controls.count { it.status == Status.APPLIED }
        val failed = state.controls.filter { it.status == Status.FAILED }
        if (failed.isEmpty() && active > 0) views.controls.addRow(R.drawable.ic_check, R.color.good, getString(R.string.protection_ok, active))
        failed.distinctBy { controlLabel(it.key) }.forEach { views.controls.addRow(R.drawable.ic_alert, R.color.bad, controlLabel(it.key), it.reason, getString(R.string.protection_failed)) }
        state.controls.filter { it.status == Status.UNSUPPORTED }.distinctBy { controlLabel(it.key) }.forEach { views.controls.addRow(R.drawable.ic_alert, R.color.ink_soft, controlLabel(it.key), it.reason, getString(R.string.protection_unsupported)) }
    }
}
