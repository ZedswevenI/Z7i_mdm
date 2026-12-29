package com.z7i.mdm.exam

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import com.z7i.mdm.R
import com.z7i.mdm.core.isPluggedIn
import com.z7i.mdm.core.ControlResult
import com.z7i.mdm.core.ControlResult.Status
import com.z7i.mdm.core.Exam
import com.z7i.mdm.core.Release

data class Check(val label: Int, val ok: Boolean, val help: Int, /** An exam cannot start without it. */ val required: Boolean = true)

/** What the tablet looks like right now, separated from Android so the decision can be tested. */
data class Facts(
    val deviceOwner: Boolean,
    val controls: List<ControlResult>,
    val examAppReady: Boolean,
    val displays: Int,
    val battery: Int,
    val charging: Boolean,
    val clockConfirmed: Boolean,
    val policyFresh: Boolean,
    val developmentBuild: Boolean
)

object Readiness {
    /** Without each of these an exam would not be secure. The rest is reported, but does not stop it. */
    private val MANDATORY = setOf(
        "device.owner", "apps.allowlist", "web.allowlist", "kiosk", "capture", "statusbar", "keyboards", "clock",
        "restrict.no_debugging_features", "restrict.no_usb_file_transfer", "restrict.no_physical_media", "restrict.no_factory_reset",
        "restrict.no_safe_boot", "restrict.no_create_windows", "restrict.no_add_user", "restrict.no_install_unknown_sources", "restrict.no_config_vpn"
    )

    fun missing(f: Facts): List<String> = MANDATORY.filter { key ->
        val status = f.controls.firstOrNull { it.key == key }?.status
        val exempt = f.developmentBuild && key == "restrict.no_debugging_features"
        status != Status.APPLIED && !exempt
    }

    fun check(exam: Exam, f: Facts): List<Check> = listOf(
        Check(R.string.check_managed, f.deviceOwner, R.string.check_managed_help),
        Check(R.string.check_controls, missing(f).isEmpty(), R.string.check_controls_help),
        Check(R.string.check_app, f.examAppReady, R.string.check_app_help),
        Check(R.string.check_display, f.displays <= 1, R.string.check_display_help),
        Check(R.string.check_battery, f.charging || f.battery >= exam.minBattery, R.string.check_battery_help),
        Check(R.string.check_clock, f.clockConfirmed, R.string.check_clock_help),
        Check(R.string.check_sync, f.policyFresh, R.string.check_sync_help, required = false)
    )

    fun mayStart(checks: List<Check>) = checks.all { it.ok || !it.required }

    fun facts(context: Context, exam: Exam, controls: List<ControlResult>, release: Release?, installedSha: String?, clockConfirmed: Boolean, policyFresh: Boolean): Facts {
        val battery = context.getSystemService(BatteryManager::class.java)
        val installed = runCatching { context.packageManager.getPackageInfo(exam.packageName, 0) }.isSuccess
        return Facts(
            deviceOwner = controls.any { it.key == "device.owner" && it.status == Status.APPLIED },
            controls = controls,
            // Exactly the file staff checked, not just any app with that name
            examAppReady = installed && release != null && release.sha256 == installedSha,
            displays = context.getSystemService(DisplayManager::class.java).displays.size,
            battery = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            charging = context.isPluggedIn(),
            clockConfirmed = clockConfirmed,
            policyFresh = policyFresh,
            developmentBuild = com.z7i.mdm.BuildConfig.DEBUG
        )
    }

    fun isLockTaskActive(context: Context) = context.getSystemService(ActivityManager::class.java).lockTaskModeState == ActivityManager.LOCK_TASK_MODE_LOCKED
}
