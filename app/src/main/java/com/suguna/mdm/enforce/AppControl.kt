package com.suguna.mdm.enforce

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import com.suguna.mdm.core.ControlResult
import com.suguna.mdm.core.ControlResult.Status.APPLIED
import com.suguna.mdm.core.ControlResult.Status.FAILED
import com.suguna.mdm.core.Policy
import com.suguna.mdm.core.Rules
import com.suguna.mdm.core.Store

/** Default-deny: every app a student could open is blocked, unless the rules allow it. */
class AppControl(private val context: Context, private val dpm: DevicePolicyManager, private val admin: ComponentName, private val store: Store) {
    private val pm = context.packageManager

    @Suppress("DEPRECATION")
    fun apply(rules: Rules): ControlResult {
        val wanted = if (rules.kiosk) (openable() + ASSISTANTS.filter(::isPresent)) - rules.allowed - protected() else if (rules.mode == com.suguna.mdm.core.Mode.MAINTENANCE) emptySet() else STORES.filter(::isPresent).toSet()
        val before = store.blockedApps

        // 1. Give back what is allowed now, before anything is taken away
        val release = (before + rules.allowed).filter { it !in wanted && isPresent(it) }
        suspend(release, false)
        release.forEach { hide(it, false) }

        // 2. The lock task list in one step: apps that stay allowed are never dropped, so they keep running
        if (rules.kiosk) dpm.setLockTaskPackages(admin, (rules.allowed + context.packageName).toTypedArray())

        // 3. Block the rest. Android refuses to suspend a few apps, such as the store; stores are hidden instead
        store.blockedApps = wanted + before.filter { it in wanted }
        val refused = suspend(wanted.toList(), true)
        val open = refused.filterNot { it in STORES && hide(it, true) }

        val stillAllowed = rules.allowed.filter { isPresent(it) && isBlocked(it) }
        if (!rules.kiosk) dpm.setLockTaskPackages(admin, emptyArray())
        return when {
            stillAllowed.isNotEmpty() -> ControlResult(KEY, FAILED, "Could not open: ${stillAllowed.joinToString()}")
            // These cannot start in lock task mode either, which is checked separately
            open.isNotEmpty() -> ControlResult(KEY, APPLIED, "Blocked by kiosk only: ${open.joinToString()}")
            else -> ControlResult(KEY, APPLIED)
        }
    }

    /** Blocks an app that was installed or enabled after the rules were applied. */
    fun isUnexpected(packageName: String): Boolean = packageName in openable() && packageName !in store.blockedApps && packageName !in protected()

    fun applyConfig(rules: Rules, policy: Policy?, examId: String?, examEndsAt: Long?) {
        val config = Bundle().apply {
            policy?.student?.let {
                putString("enrollmentNumber", it.enrollmentNumber)
                putString("student_id", it.enrollmentNumber)
                putString("student_name", it.name)
            }
            examId?.let { putString("exam_id", it) }
            examEndsAt?.let { putLong("exam_ends_at", it) }
        }
        (rules.allowed - Rules.BROWSER).filter(::isPresent).forEach { dpm.setApplicationRestrictions(admin, it, config) }
    }

    /** The managed browser opens the approved websites and nothing else. */
    fun applyBrowser(rules: Rules): ControlResult {
        if (rules.websites.isEmpty()) return ControlResult(BROWSER_KEY, APPLIED, "Browser blocked")
        if (!isPresent(Rules.BROWSER)) return ControlResult(BROWSER_KEY, FAILED, "Chrome is not installed")
        val config = Bundle().apply {
            putStringArray("URLBlocklist", arrayOf("*"))
            putStringArray("URLAllowlist", rules.websites.toTypedArray())
            putInt("IncognitoModeAvailability", 1)
            putInt("DeveloperToolsAvailability", 2)
            putInt("DownloadRestrictions", 3)
            putBoolean("PasswordManagerEnabled", false)
            putBoolean("EditBookmarksEnabled", false)
            putBoolean("SearchSuggestEnabled", false)
            putInt("BrowserSignin", 0)
            putInt("GenAiDefaultSettings", 2)
        }
        dpm.setApplicationRestrictions(admin, Rules.BROWSER, config)
        val active = dpm.getApplicationRestrictions(admin, Rules.BROWSER).getStringArray("URLAllowlist")
        return if (active?.toList() == rules.websites) ControlResult(BROWSER_KEY, APPLIED) else ControlResult(BROWSER_KEY, FAILED, "Chrome settings were not saved")
    }

    private fun suspend(packages: List<String>, on: Boolean): List<String> =
        if (packages.isEmpty()) emptyList() else dpm.setPackagesSuspended(admin, packages.toTypedArray(), on).toList()

    private fun hide(packageName: String, on: Boolean): Boolean =
        if (dpm.isApplicationHidden(admin, packageName) == on) true else dpm.setApplicationHidden(admin, packageName, on)

    private fun isBlocked(p: String) = dpm.isApplicationHidden(admin, p) || dpm.isPackageSuspended(admin, p)

    @Suppress("DEPRECATION")
    private fun isPresent(p: String): Boolean = try {
        pm.getApplicationInfo(p, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    @Suppress("DEPRECATION")
    private fun openable(): Set<String> =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL or PackageManager.MATCH_UNINSTALLED_PACKAGES)
            .map { it.activityInfo.packageName }.toSet()

    /** Without these the tablet cannot be used at all. */
    private fun protected(): Set<String> {
        val keyboards = context.getSystemService(InputMethodManager::class.java).inputMethodList.filter { it.serviceInfo.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 }.map { it.packageName }
        val current = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        return setOfNotNull(context.packageName, "android", "com.android.systemui", current) + keyboards
    }

    companion object {
        const val KEY = "apps.allowlist"
        const val BROWSER_KEY = "web.allowlist"
        private val STORES = setOf("com.android.vending", "com.sec.android.app.samsungapps", "com.xiaomi.mipicks", "com.lenovo.leos.appstore", "com.huawei.appmarket", "com.heytap.market")

        /** Can answer questions without having an icon of their own. */
        private val ASSISTANTS = setOf(
            "com.google.android.googlequicksearchbox", "com.google.android.apps.bard", "com.openai.chatgpt", "com.anthropic.claude", "com.microsoft.copilot",
            "com.samsung.android.bixby.agent", "com.samsung.android.bixby.wakeup", "com.samsung.android.visionintelligence", "com.samsung.android.app.spage",
            "com.samsung.android.app.cocktailbarservice", "com.samsung.android.smartmirroring", "com.miui.voiceassist"
        )
    }
}
