package com.z7i.mdm.ui

import android.os.Bundle
import android.text.format.DateUtils
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.z7i.mdm.BuildConfig
import com.z7i.mdm.R
import com.z7i.mdm.core.ControlResult.Status
import com.z7i.mdm.core.Mode
import com.z7i.mdm.core.Store
import com.z7i.mdm.databinding.ActivityTabletBinding
import com.z7i.mdm.sync.Mdm
import com.z7i.mdm.sync.UiState
import kotlinx.coroutines.launch

/** Facts about the tablet and the way in for staff. */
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
        views.staff.setOnClickListener { askStaffCode("maintenance", R.string.staff_access) { finish() } }
        views.restart.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle(R.string.restart_ask).setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.restart) { _, _ -> mdm.restartTablet() }.show()
        }
        views.switchOff.setOnClickListener {
            MaterialAlertDialogBuilder(this).setTitle(R.string.switch_off_ask).setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.switch_off) { _, _ ->
                mdm.openPowerMenu { opened -> if (!opened && !isDestroyed) MaterialAlertDialogBuilder(this).setTitle(R.string.switch_off).setMessage(R.string.switch_off_hold).setPositiveButton(android.R.string.ok, null).show() }
            }.show()
        }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { mdm.state.collect(::show) } }
    }

    private fun show(state: UiState) {
        val updated = if (state.lastSyncAt == 0L) getString(R.string.tablet_never) else DateUtils.getRelativeTimeSpanString(state.lastSyncAt, mdm.now(), DateUtils.MINUTE_IN_MILLIS).toString()
        views.status.removeAllViews()
        views.status.addRow(
            R.drawable.ic_shield, if (state.online) R.color.good else R.color.warn,
            getString(R.string.tablet_status), if (state.online) null else getString(R.string.offline_help), getString(if (state.syncing) R.string.syncing else if (state.online) R.string.online else R.string.server_away)
        )
        views.status.addRow(R.drawable.ic_refresh, R.color.ink_soft, getString(R.string.tablet_updated), value = updated)
        views.status.addRow(R.drawable.ic_exam, R.color.ink_soft, getString(R.string.tablet_student), value = state.policy?.student?.name ?: getString(R.string.tablet_nobody))
        views.status.addRow(R.drawable.ic_tablet, R.color.ink_soft, getString(R.string.tablet_id), value = Store.get(this).deviceId?.take(8) ?: "—")
        views.status.addRow(R.drawable.ic_shield, R.color.ink_soft, getString(R.string.tablet_version), value = BuildConfig.VERSION_NAME)
        views.power.isVisible = state.decision.mode != Mode.EXAM
        val staff = state.decision.mode == Mode.MAINTENANCE
        // A student can do nothing about an app that was not installed. Staff see it here and in the dashboard
        for ((name, problem) in state.installs.filterValues { it == null || staff }) {
            val label = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(name, 0)).toString() }.getOrDefault(name)
            views.status.addRow(if (problem == null) R.drawable.ic_refresh else R.drawable.ic_alert, if (problem == null) R.color.accent else R.color.warn, getString(if (problem == null) R.string.installing else R.string.install_failed, label), problem)
        }

        views.controls.removeAllViews()
        // Students are not told which protections there are or which one is missing
        views.controlsTitle.isVisible = staff
        views.controls.isVisible = staff
        if (!staff) return
        val active = state.controls.count { it.status == Status.APPLIED }
        val failed = state.controls.filter { it.status == Status.FAILED }
        if (failed.isEmpty() && active > 0) views.controls.addRow(R.drawable.ic_check, R.color.good, getString(R.string.protection_ok, active))
        failed.distinctBy { controlLabel(it.key) }.forEach { views.controls.addRow(R.drawable.ic_alert, R.color.bad, controlLabel(it.key), it.reason, getString(R.string.protection_failed)) }
        state.controls.filter { it.status == Status.UNSUPPORTED }.distinctBy { controlLabel(it.key) }.forEach { views.controls.addRow(R.drawable.ic_alert, R.color.ink_soft, controlLabel(it.key), it.reason, getString(R.string.protection_unsupported)) }
    }
}
