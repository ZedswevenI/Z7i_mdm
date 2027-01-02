package com.z7i.mdm.enforce

import android.app.admin.DevicePolicyManager
import android.app.admin.FactoryResetProtectionPolicy
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.z7i.mdm.BuildConfig
import com.z7i.mdm.LauncherActivity
import com.z7i.mdm.admin.MdmDeviceAdminReceiver
import com.z7i.mdm.core.ControlResult
import com.z7i.mdm.core.ControlResult.Status.*
import com.z7i.mdm.core.Decision
import com.z7i.mdm.core.Mode
import com.z7i.mdm.core.Policy
import com.z7i.mdm.core.Rules
import com.z7i.mdm.core.Store

/** Makes the tablet match the rules, then reads every setting back. Only a confirmed setting counts as applied. */
class Enforcer(private val context: Context, /** Leaves USB open for the computer the tablet is tested from. Never in a version for students. */ private val development: Boolean = BuildConfig.DEBUG) {
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val users = context.getSystemService(android.os.UserManager::class.java)
    private val admin = ComponentName(context, MdmDeviceAdminReceiver::class.java)
    private val store = Store.get(context)
    val apps = AppControl(context, dpm, admin, store)

    val isDeviceOwner: Boolean get() = dpm.isDeviceOwnerApp(context.packageName)

    private var permissionsGranted = false

    fun apply(decision: Decision, policy: Policy?): List<ControlResult> {
        if (!isDeviceOwner) return listOf(ControlResult("device.owner", FAILED, "The app is not Device Owner"))
        // Also after an update that needs a permission the version before did not have
        if (!permissionsGranted) { grantOwnPermissions(); permissionsGranted = true }
        val rules = Rules.of(decision, policy)
        val results = mutableListOf(ControlResult("device.owner", APPLIED))
        fun control(key: String, action: () -> ControlResult) {
            // One setting that fails must not stop the others
            results += try {
                action()
            } catch (e: Exception) {
                Log.e(TAG, "$key failed: ${e.javaClass.simpleName}")
                ControlResult(key, FAILED, e.message?.take(150) ?: e.javaClass.simpleName)
            }
        }
        fun check(key: String, ok: Boolean, reason: String = "Not active after applying") = ControlResult(key, if (ok) APPLIED else FAILED, if (ok) "" else reason)

        restrictions(rules, ::control)
        control("capture") {
            dpm.setScreenCaptureDisabled(admin, rules.blockCapture)
            check("capture", dpm.getScreenCaptureDisabled(admin) == rules.blockCapture)
        }
        control("camera") {
            dpm.setCameraDisabled(admin, rules.blockCamera)
            check("camera", dpm.getCameraDisabled(admin) == rules.blockCamera)
        }
        control(AppControl.KEY) { apps.apply(rules) }
        control(AppControl.BROWSER_KEY) { apps.checkBrowsers(rules) }
        control("kiosk") { kiosk(rules) }
        control("statusbar") {
            check("statusbar", dpm.setStatusBarDisabled(admin, rules.kiosk), "Refused by the tablet")
        }
        control("windowbar") { windowBar(rules) }
        control("holdhome") { ownFunctions(rules) }
        quickAnimations()
        control("keyguard") {
            val wanted = if (rules.kiosk) DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_ALL else DevicePolicyManager.KEYGUARD_DISABLE_FEATURES_NONE
            dpm.setKeyguardDisabledFeatures(admin, wanted)
            // The home screen has its own swipe screen and PIN. Android refuses if it has a password itself
            runCatching { dpm.setKeyguardDisabled(admin, rules.kiosk) }
            check("keyguard", dpm.getKeyguardDisabledFeatures(admin) == wanted)
        }
        control("keyboards") {
            val limited = rules.mode != Mode.MAINTENANCE
            val only = if (limited) listOf(context.packageName) else null
            val own = keyboard(limited)
            // Android may refuse to store the same rule again. What counts is that it is stored and that nothing else is switched on
            val keyboards = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            val a = dpm.setPermittedInputMethods(admin, only) || dpm.getPermittedInputMethods(admin) == only && keyboards.enabledInputMethodList.all { it.packageName == context.packageName }
            val helpers = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            val b = dpm.setPermittedAccessibilityServices(admin, only) || dpm.getPermittedAccessibilityServices(admin) == only &&
                helpers.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK).all { it.resolveInfo.serviceInfo.packageName == context.packageName }
            val problem = listOfNotNull("our keyboard is not in use".takeIf { !own }, "another keyboard".takeIf { !a }, "another accessibility app".takeIf { !b })
            check("keyboards", problem.isEmpty(), problem.joinToString())
        }
        control("selfprotection") {
            dpm.setUninstallBlocked(admin, context.packageName, true)
            if (Build.VERSION.SDK_INT >= 30) dpm.setUserControlDisabledPackages(admin, listOf(context.packageName))
            rules.allowed.forEach { runCatching { dpm.setUninstallBlocked(admin, it, true) } }
            // Apps that are no longer approved, and all of them while staff work on the tablet
            val kept = store.applied("kept_apps")?.split(',').orEmpty().filter { it.isNotEmpty() }
            val still = if (rules.mode == Mode.CLASSROOM || rules.mode == Mode.AFTER_HOURS || rules.mode == Mode.MAINTENANCE) rules.allowed else rules.allowed + kept
            (kept - still).forEach { runCatching { dpm.setUninstallBlocked(admin, it, false) } }
            store.setApplied("kept_apps", still.joinToString(","))
            check("selfprotection", dpm.isUninstallBlocked(admin, context.packageName))
        }
        control("messages") {
            // Shown by Android itself when a student opens something that is blocked
            dpm.setShortSupportMessage(admin, context.getString(com.z7i.mdm.R.string.support_short))
            dpm.setLongSupportMessage(admin, context.getString(com.z7i.mdm.R.string.support_long))
            ControlResult("messages", APPLIED)
        }
        control("clock") {
            dpm.setAutoTimeRequired(admin, true)
            check("clock", dpm.autoTimeRequired)
        }
        control("resetprotection") { resetProtection(policy) }
        control("usb") { usb(rules) }
        control("appconfig") {
            apps.applyConfig(rules, policy, decision.exam?.id, decision.exam?.endsAt)
            ControlResult("appconfig", APPLIED)
        }
        if (decision.mode == Mode.CLASSROOM || decision.mode == Mode.AFTER_HOURS) policy?.let(::comfort)
        return results
    }

    private fun restrictions(rules: Rules, control: (String, () -> ControlResult) -> Unit) {
        val managed = Rules.STUDENT + rules.restrictions + OPTIONAL
        for (name in managed) control("restrict.$name") {
            val wanted = name in rules.restrictions
            when {
                Build.VERSION.SDK_INT < (Rules.SINCE[name] ?: 0) -> ControlResult("restrict.$name", UNSUPPORTED, "Needs Android API ${Rules.SINCE[name]}")
                // Otherwise a development build would cut off the computer it is tested from
                name == DEBUGGING && development -> ControlResult("restrict.$name", UNSUPPORTED, "Left open in development builds")
                else -> {
                    if (wanted) dpm.addUserRestriction(admin, name) else dpm.clearUserRestriction(admin, name)
                    // What is really in force on the tablet. Another part of Android may keep a restriction we gave up
                    val active = users.hasUserRestriction(name) && (wanted || dpm.getUserRestrictions(admin).getBoolean(name))
                    ControlResult("restrict.$name", if (active == wanted) APPLIED else FAILED, if (active == wanted) "" else "Not active after applying")
                }
            }
        }
    }

    /** Our own keyboard first, and only when Android has accepted it are the others hidden. So there is always one to type with. */
    private fun keyboard(limited: Boolean): Boolean {
        val own = ComponentName(context, com.z7i.mdm.ui.Keyboard::class.java).flattenToShortString()
        fun current() = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        if (!limited) return apps.hideKeyboards(false)
        // Normally Android switches it on by itself, but not always at once. Needs the permission from the setup by cable
        runCatching {
            val on = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_INPUT_METHODS).orEmpty()
            if (on.split(':').none { it.substringBefore(';') == own }) Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_INPUT_METHODS, if (on.isEmpty()) own else "$on:$own")
        }
        if (current() != own) dpm.setSecureSetting(admin, Settings.Secure.DEFAULT_INPUT_METHOD, own)
        return current() == own && apps.hideKeyboards(true) && current() == own
    }

    /** Without the extra flag, an approved app could open any other app inside its own window. */
    private fun features(rules: Rules) = rules.lockTaskFeatures or if (Build.VERSION.SDK_INT >= 30) DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK else 0

    private fun kiosk(rules: Rules): ControlResult {
        val home = ComponentName(context, LauncherActivity::class.java)
        val filter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        if (rules.kiosk) {
            dpm.addPersistentPreferredActivity(admin, filter, home)
            if (Build.VERSION.SDK_INT >= 28) dpm.setLockTaskFeatures(admin, features(rules))
        } else if (rules.mode != Mode.MAINTENANCE) {
            dpm.clearPackagePersistentPreferredActivities(admin, context.packageName)
        }
        bootScreen(rules.kiosk)
        val listed = dpm.getLockTaskPackages(admin).toSet()
        val features = Build.VERSION.SDK_INT < 28 || !rules.kiosk || dpm.getLockTaskFeatures(admin) == features(rules)
        val ok = features && listed == if (rules.kiosk) apps.kioskList(rules) else emptySet<String>()
        return ControlResult("kiosk", if (ok) APPLIED else FAILED, if (ok) "" else "Kiosk list differs")
    }

    /** Students can never take a picture of the screen. Staff can from the dashboard, for which it is opened for a moment. */
    fun allowCapture(on: Boolean) { if (isDeviceOwner) runCatching { dpm.setScreenCaptureDisabled(admin, !on) } }

    /** Only for a tablet in the kiosk: otherwise the manufacturer's home screen should start as usual. */
    private fun bootScreen(on: Boolean) {
        val screen = ComponentName(context, com.z7i.mdm.ui.BootScreen::class.java)
        val wanted = if (on) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        context.packageManager.run { if (getComponentEnabledSetting(screen) != wanted) setComponentEnabledSetting(screen, wanted, android.content.pm.PackageManager.DONT_KILL_APP) }
    }

    private fun resetProtection(policy: Policy?): ControlResult {
        val key = "resetprotection"
        if (Build.VERSION.SDK_INT < 30) return ControlResult(key, UNSUPPORTED, "Needs Android 11")
        // Without a policy the last setting stays: losing the student must not remove the protection
        val accounts = policy?.resetAccounts ?: return ControlResult(key, UNSUPPORTED, "No policy yet")
        val wanted = if (accounts.isEmpty()) null else FactoryResetProtectionPolicy.Builder().setFactoryResetProtectionAccounts(accounts).setFactoryResetProtectionEnabled(true).build()
        return try {
            val current = dpm.getFactoryResetProtectionPolicy(admin)
            if (current?.factoryResetProtectionAccounts.orEmpty() != accounts) dpm.setFactoryResetProtectionPolicy(admin, wanted)
            when {
                accounts.isEmpty() -> ControlResult(key, UNSUPPORTED, "No school Google account is set")
                dpm.getFactoryResetProtectionPolicy(admin)?.factoryResetProtectionAccounts == accounts -> ControlResult(key, APPLIED)
                else -> ControlResult(key, FAILED, "Not active after applying")
            }
        } catch (_: UnsupportedOperationException) {
            ControlResult(key, UNSUPPORTED, "This tablet has no factory reset protection")
        }
    }

    private fun usb(rules: Rules): ControlResult {
        if (Build.VERSION.SDK_INT < 31 || !dpm.canUsbDataSignalingBeDisabled()) return ControlResult("usb", UNSUPPORTED, "This tablet cannot switch off USB completely; files, storage and debugging are still blocked")
        if (development) return ControlResult("usb", UNSUPPORTED, "Left open in development builds")
        // A cable only charges. Staff can use USB while they work on the tablet
        val allowed = rules.mode == Mode.MAINTENANCE
        dpm.isUsbDataSignalingEnabled = allowed
        return ControlResult("usb", if (dpm.isUsbDataSignalingEnabled == allowed) APPLIED else FAILED)
    }

    /** Apps open and close in half the time. Only possible with the permission from the setup by cable; nothing depends on it. */
    private fun quickAnimations() {
        if (context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        for (name in listOf(Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE))
            if (Settings.Global.getFloat(context.contentResolver, name, 1f) != 0.5f) runCatching { Settings.Global.putFloat(context.contentResolver, name, 0.5f) }
    }

    /**
     * Samsung shows a small bar above every app, for split screen and floating windows. The kiosk refuses those, but pulling the
     * bar down leaves an invisible window behind that swallows every touch until the tablet restarts.
     */
    private fun windowBar(rules: Rules): ControlResult {
        val key = "windowbar"
        if (!Build.MANUFACTURER.equals("samsung", ignoreCase = true)) return ControlResult(key, UNSUPPORTED, "Only on Samsung tablets")
        fun hidden() = Settings.Global.getString(context.contentResolver, WINDOW_BAR) == "0"
        if (rules.kiosk && !hidden()) {
            if (context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                return ControlResult(key, UNSUPPORTED, "Only tablets set up by cable can switch it off")
            Settings.Global.putString(context.contentResolver, WINDOW_BAR, "0")
        }
        return ControlResult(key, if (!rules.kiosk || hidden()) APPLIED else FAILED, if (!rules.kiosk || hidden()) "" else "Not active after applying")
    }

    /**
     * What Samsung and Google start by themselves when a button is held or a finger is moved: "Circle to Search", an assistant, the
     * edge panel, the camera. The apps behind them are blocked, but their hints would still come up, also over an exam.
     */
    private fun ownFunctions(rules: Rules): ControlResult {
        val key = "holdhome"
        if (!rules.kiosk) return ControlResult(key, APPLIED)
        if (context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            return ControlResult(key, UNSUPPORTED, "Only tablets set up by cable can switch it off")
        // Android lets an app write most of these, but not read them. Writing the same value again changes nothing
        val refused = OWN_FUNCTIONS.filterNot { (setting, off) -> runCatching { setting.write(context.contentResolver, off) }.getOrDefault(false) }.keys
        return ControlResult(key, if (refused.isEmpty()) APPLIED else FAILED, refused.joinToString { it.name })
    }

    /** One of the tablet's hidden settings. */
    class Hidden(val name: String, private val global: Boolean = false) {
        fun write(c: android.content.ContentResolver, value: String?) = if (global) Settings.Global.putString(c, name, value) else Settings.Secure.putString(c, name, value)
    }

    /** Set once per change, so a student may adjust them afterwards unless volume is locked. */
    private fun comfort(policy: Policy) {
        fun once(name: String, value: String?, action: () -> Unit) {
            if (value == null || store.applied(name) == value) return
            runCatching(action).onSuccess { store.setApplied(name, value) }
        }
        val room = policy.classroom
        once("volume", room.volume?.toString()) {
            val audio = context.getSystemService(AudioManager::class.java)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * room.volume!!.coerceIn(0, 100) / 100, 0)
        }
        once("brightness", room.brightness?.toString()) { if (Build.VERSION.SDK_INT >= 28) setBrightness(room.brightness!!) }
    }

    fun setBrightness(percent: Int) {
        if (!isDeviceOwner || Build.VERSION.SDK_INT < 28) return
        dpm.setSystemSetting(admin, Settings.System.SCREEN_BRIGHTNESS_MODE, "0")
        dpm.setSystemSetting(admin, Settings.System.SCREEN_BRIGHTNESS, (percent.coerceIn(5, 100) * 255 / 100).toString())
    }

    /** How long the screen stays on without a touch. Going dark means typing the PIN again. */
    fun setScreenTimeout(ms: Int) {
        if (!isDeviceOwner || Build.VERSION.SDK_INT < 28) return
        if (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 0) != ms) dpm.setSystemSetting(admin, Settings.System.SCREEN_OFF_TIMEOUT, ms.toString())
    }

    /**
     * Applied during Android setup, before there is a policy or a network. Restrictions only:
     * blocking apps or taking over the home screen here would stop the setup from finishing.
     */
    fun applyBaseline() {
        if (!isDeviceOwner) return
        Rules.STUDENT.filter { Build.VERSION.SDK_INT >= (Rules.SINCE[it] ?: 0) && !(it == DEBUGGING && development) }
            .forEach { runCatching { dpm.addUserRestriction(admin, it) } }
    }

    /** Gives the tablet back completely. Only for an authorised release. */
    fun release() {
        apply(Decision(Mode.MAINTENANCE), null)
        apps.giveBackAll()
        // Android chooses one of its own keyboards again
        runCatching { dpm.setSecureSetting(admin, Settings.Secure.DEFAULT_INPUT_METHOD, "") }
        (Rules.STUDENT + OPTIONAL).forEach { runCatching { dpm.clearUserRestriction(admin, it) } }
        dpm.clearPackagePersistentPreferredActivities(admin, context.packageName)
        bootScreen(false)
        OWN_FUNCTIONS.keys.forEach { runCatching { it.write(context.contentResolver, null) } }
        dpm.setUninstallBlocked(admin, context.packageName, false)
        if (Build.VERSION.SDK_INT >= 30) {
            dpm.setUserControlDisabledPackages(admin, emptyList())
            runCatching { dpm.setFactoryResetProtectionPolicy(admin, null) }
        }
        @Suppress("DEPRECATION")
        dpm.clearDeviceOwnerApp(context.packageName)
    }

    fun wipe() {
        val flags = DevicePolicyManager.WIPE_RESET_PROTECTION_DATA
        // From Android 14 on, wipeData() refuses to erase the whole tablet
        if (Build.VERSION.SDK_INT >= 34) dpm.wipeDevice(flags) else dpm.wipeData(flags)
    }

    fun lockScreen() = dpm.lockNow()
    fun reboot() = dpm.reboot(admin)

    /** Holding the power button opens no menu. Only after "Switch off" on the tablet's page, until the rules are applied again. */
    fun allowPowerMenu(rules: Rules) {
        if (isDeviceOwner && rules.kiosk && Build.VERSION.SDK_INT >= 28) dpm.setLockTaskFeatures(admin, features(rules) or DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS)
    }
    fun clearData(packageName: String, done: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= 28) dpm.clearApplicationUserData(admin, packageName, { it.run() }) { _, ok -> done(ok) } else done(false)
    }

    fun grantOwnPermissions() {
        if (!isDeviceOwner) return
        val wanted = listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION, /* for the serial number */ android.Manifest.permission.READ_PHONE_STATE, /* to end calls */ android.Manifest.permission.ANSWER_PHONE_CALLS) +
            if (Build.VERSION.SDK_INT >= 33) listOf(android.Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        wanted.forEach { runCatching { dpm.setPermissionGrantState(admin, context.packageName, it, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) } }
    }

    companion object {
        private const val TAG = "Enforcer"
        const val WINDOW_BAR = "multi_window_menu_in_full_screen"
        /** The names come from a Samsung tablet with Android 16. Other tablets do not know all of them, which does no harm. */
        val OWN_FUNCTIONS: Map<Hidden, String> = mapOf(
            // Holding Home or the navigation bar
            Hidden("touch_and_hold_to_search") to "0", Hidden("search_all_entrypoints_enabled") to "0", Hidden("search_long_press_home_enabled") to "0",
            Hidden("search_press_hold_nav_handle_enabled") to "0", Hidden("assist_long_press_home_enabled") to "0", Hidden("assist_touch_gesture_enabled") to "0",
            Hidden("assist_gesture_enabled") to "0", Hidden("assistant") to "", Hidden("voice_interaction_service") to "",
            // The panel at the edge, the power button pressed twice or five times, three and four fingers
            Hidden("edge_enable") to "0", Hidden("emergency_gesture_enabled") to "0", Hidden("function_key_config_doublepress", true) to "0",
            Hidden("three_finger_gesture", true) to "0", Hidden("four_finger_gesture", true) to "0"
        )
        private const val DEBUGGING = android.os.UserManager.DISALLOW_DEBUGGING_FEATURES
        private val OPTIONAL = setOf(android.os.UserManager.DISALLOW_ADJUST_VOLUME, "no_bluetooth", "no_content_capture", "no_content_suggestions", "no_printing", "no_system_error_dialogs", android.os.UserManager.DISALLOW_AUTOFILL, /* set by build 30 to 32: it would switch the mobile radio on again */ android.os.UserManager.DISALLOW_AIRPLANE_MODE)
    }
}
