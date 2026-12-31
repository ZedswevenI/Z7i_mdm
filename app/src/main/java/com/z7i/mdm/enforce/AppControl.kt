package com.z7i.mdm.enforce

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import com.z7i.mdm.core.ControlResult
import com.z7i.mdm.core.ControlResult.Status.APPLIED
import com.z7i.mdm.core.ControlResult.Status.FAILED
import com.z7i.mdm.core.Policy
import com.z7i.mdm.core.Rules
import com.z7i.mdm.core.Store

/** Default-deny: every app a student could open is blocked, unless the rules allow it. */
class AppControl(private val context: Context, private val dpm: DevicePolicyManager, private val admin: ComponentName, private val store: Store) {
    private val pm = context.packageManager

    @Suppress("DEPRECATION")
    fun apply(rules: Rules): ControlResult {
        val browsers = if (rules.mode == com.z7i.mdm.core.Mode.MAINTENANCE) emptySet() else browsers()
        fun toBlock() = if (rules.kiosk) (openable() + otherHomes() + (ASSISTANTS + EXTRAS + STORES + SHORTCUTS).filter(::isPresent)) - rules.allowed - helpers(rules) - protected() + browsers else if (rules.mode == com.z7i.mdm.core.Mode.MAINTENANCE) otherHomes() else STORES.filter(::isPresent).toSet() + browsers
        var wanted = toBlock()
        val before = store.blockedApps

        // 1. Give back what is allowed now, before anything is taken away
        val release = (before + rules.allowed).filter { it !in wanted && isPresent(it) }
        // Visible first: Android does not find a hidden app, and would leave it suspended
        release.forEach { hide(it, false) }
        suspend(release, false)

        // 2. The lock task list in one step: apps that stay allowed are never dropped, so they keep running
        if (rules.kiosk) dpm.setLockTaskPackages(admin, kioskList(rules).toTypedArray())

        // 3. Block the rest. Android refuses to suspend a few apps, such as the store; stores are hidden instead
        store.blockedApps = wanted + before.filter { it in wanted }
        var refused = suspend(wanted.toList(), true)
        var open = refused.filterNot { it in STORES && hide(it, true) }
        // 4. Look at every app again. One that Android left out, or that was installed just now, gets a second try
        val missed = toBlock().filterNot { cannotOpen(it) || it in open }
        if (missed.isNotEmpty()) {
            wanted = wanted + missed
            store.blockedApps = wanted
            refused = suspend(missed, true)
            open = open + refused.filterNot { it in STORES && hide(it, true) }
        }
        val stillOpen = missed.filterNot { cannotOpen(it) || it in open }
        // Suspending would leave their button on the screen
        EXTRAS.filter { it in wanted }.forEach { hide(it, true) }
        // Android never suspends the manufacturer's home screen. With swipes instead of buttons, the way home is a part of it
        if (hasButtons()) otherHomes().filter { it in wanted }.forEach { hide(it, true) }

        val stillAllowed = (rules.allowed - browsers).filter { isPresent(it) && isBlocked(it) }
        if (!rules.kiosk) dpm.setLockTaskPackages(admin, emptyArray())
        return when {
            stillAllowed.isNotEmpty() -> ControlResult(KEY, FAILED, "Could not open: ${stillAllowed.joinToString()}")
            stillOpen.isNotEmpty() -> ControlResult(KEY, FAILED, "Still open: ${stillOpen.joinToString()}")
            // These cannot start in lock task mode either: the list and its features are checked separately
            open.isNotEmpty() -> ControlResult(KEY, APPLIED, "Blocked by kiosk only: ${open.joinToString()}")
            else -> ControlResult(KEY, APPLIED)
        }
    }

    /** 0 for three buttons, 2 for swiping. The setting itself cannot be read by an app, but what follows from it can. */
    @android.annotation.SuppressLint("DiscouragedApi")
    private fun hasButtons() = android.content.res.Resources.getSystem().run { getIdentifier("config_navBarInteractionMode", "integer", "android").let { it != 0 && getInteger(it) == 0 } }

    /** The MDM gives the tablet back: nothing stays blocked, also not the manufacturer's home screen. */
    fun giveBackAll() {
        val all = (store.blockedApps + otherHomes()).filter(::isPresent)
        all.forEach { hide(it, false) }
        suspend(all, false)
        store.blockedApps = emptySet()
    }

    /** Staff get our page with the way to the settings. Behind the manufacturer's home screen the tablet would look open and forgotten. */
    @Suppress("DEPRECATION")
    private fun otherHomes(): Set<String> = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_ALL or PackageManager.MATCH_UNINSTALLED_PACKAGES)
        .map { it.activityInfo.packageName }.toSet() - context.packageName - "com.android.settings" - "android"

    fun kioskList(rules: Rules): Set<String> = rules.allowed - browsers() + helpers(rules) + context.packageName

    /**
     * The one part of Android that approved apps need inside the kiosk: the question for a permission. Choosing files or photos
     * is not needed at this school and stays blocked, like everything else an app tries to open.
     */
    private fun helpers(rules: Rules): Set<String> {
        if (rules.allowed.isEmpty()) return emptySet()
        return listOf(Intent("android.content.pm.action.REQUEST_PERMISSIONS")).mapNotNull { pm.resolveActivity(it, PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo }
            .filter { it.packageName != "android" && it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 }.map { it.packageName }.toSet()
    }

    /** Blocks an app that was installed or enabled after the rules were applied. */
    fun isUnexpected(packageName: String): Boolean = packageName in openable() && packageName !in store.blockedApps && packageName !in protected()

    @Suppress("DEPRECATION")
    private fun same(a: Bundle, b: Bundle) = a.keySet() == b.keySet() && a.keySet().all { a.get(it) == b.get(it) }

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
        // Only when something changed: Android tells the app every time, and some apps restart or crash on it
        rules.allowed.filter(::isPresent).filterNot { same(dpm.getApplicationRestrictions(admin, it), config) }.forEach { dpm.setApplicationRestrictions(admin, it, config) }
    }

    /** Every app that opens web addresses in general. An app that only opens its own website is not a browser. */
    @Suppress("DEPRECATION")
    fun browsers(): Set<String> = Rules.BROWSERS.filter(::isPresent).toSet() + pm.queryIntentActivities(
        Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://any-address.example/")).addCategory(Intent.CATEGORY_BROWSABLE),
        PackageManager.MATCH_ALL or PackageManager.MATCH_UNINSTALLED_PACKAGES
    ).map { it.activityInfo.packageName }.filter { it != "android" && it != context.packageName }

    fun checkBrowsers(rules: Rules): ControlResult {
        val open = if (rules.mode == com.z7i.mdm.core.Mode.MAINTENANCE) emptyList() else browsers().filterNot(::isBlocked)
        return if (open.isEmpty()) ControlResult(BROWSER_KEY, APPLIED) else ControlResult(BROWSER_KEY, FAILED, "Still open: ${open.joinToString()}")
    }

    /**
     * The keyboards that came with the tablet have a clipboard, a translator, search and settings. Voice typing counts as one
     * too, and as long as there are two, Android shows a button to choose between them.
     */
    fun hideKeyboards(on: Boolean): Boolean {
        val known = store.applied("other_keyboards")?.split(',').orEmpty().toSet() + KEYBOARDS.filter(::isPresent)
        val others = known + context.getSystemService(InputMethodManager::class.java).inputMethodList.map { it.packageName } - context.packageName - "" - "android"
        store.setApplied("other_keyboards", others.joinToString(","))
        return others.filter(::isPresent).all { hide(it, on) }
    }

    private fun suspend(packages: List<String>, on: Boolean): List<String> =
        if (packages.isEmpty()) emptyList() else dpm.setPackagesSuspended(admin, packages.toTypedArray(), on).toList()

    private fun hide(packageName: String, on: Boolean): Boolean =
        if (dpm.isApplicationHidden(admin, packageName) == on) true else dpm.setApplicationHidden(admin, packageName, on)

    /** Also true for an app that was removed but whose data Android kept. */
    private fun cannotOpen(p: String) = try { isBlocked(p) } catch (_: PackageManager.NameNotFoundException) { true }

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

        /**
         * Parts of Android and Samsung without an icon that students used to leave the previous MDM, from its logs of 685 tablets.
         * The kiosk stops them already; this is the second lock. Left out: what calls, emergency calls, updates and Android itself need.
         */
        private val SHORTCUTS = setOf(
            "com.samsung.android.net.wifi.wifiguider", "com.osp.app.signin", "com.samsung.android.scloud", "com.samsung.android.lool",
            "com.samsung.android.app.routines", "com.samsung.android.app.clockpack", "com.microsoft.appmanager", "com.samsung.android.app.dressroom",
            "com.samsung.android.forest", "com.mygalaxy", "com.mygalaxy.service", "com.samsung.android.game.gametools", "com.samsung.android.game.gamehome",
            "com.android.settings.intelligence", "com.google.android.apps.photos", "com.samsung.android.dynamiclock", "com.sec.android.daemonapp",
            "com.samsung.android.rubin.app", "com.android.stk", "com.samsung.android.service.airviewdictionary", "com.samsung.knox.securefolder",
            "com.samsung.android.mobileservice", "com.sec.android.mimage.photoretouching", "com.android.egg", "com.google.android.apps.accessibility.voiceaccess",
            "com.samsung.android.secsoundpicker", "com.samsung.android.video", "com.samsung.android.smartsuggestions", "com.samsung.android.setting.multisound",
            "com.samsung.android.mdecservice", "com.samsung.android.mdx", "com.samsung.android.mdx.quickboard", "com.samsung.android.hwresourceshare",
            "com.sec.mhs.smarttethering", "com.google.android.projection.gearhead", "com.samsung.android.service.peoplestripe", "com.android.printspooler",
            "com.android.bips", "com.samsung.android.secondscreen", "com.samsung.android.aremoji", "com.android.dreams.basic", "com.android.dreams.phototable",
            "com.sec.android.easyMover", "com.sec.android.easyMover.Agent", "com.android.htmlviewer", "com.google.android.apps.restore",
            "com.samsung.android.inputshare", "com.samsung.android.widget.pictureframe", "com.sec.android.app.vepreload", "com.samsung.android.gru",
            "com.samsung.android.app.parentalcare", "com.samsung.android.app.soundpicker", "com.android.wallpapercropper", "com.android.wallpaper.livepicker",
            "com.android.traceur", "com.android.storagemanager", "com.sec.facatfunction", "com.sec.android.app.quicktool", "com.samsung.android.service.tagservice",
            "com.samsung.android.da.daagent", "com.samsung.android.kidsinstaller", "com.sec.android.app.kidshome", "com.samsung.android.stickercenter",
            "com.samsung.app.newtrim", "com.samsung.android.bluelightfilter", "com.samsung.android.app.updatecenter", "com.samsung.android.app.omcagent",
            "com.aura.oobe.samsung", "com.sec.android.app.desktoplauncher", "com.sec.android.dexsystemui", "com.samsung.desktopsystemui",
            "com.sec.android.desktopmode.uiservice", "com.rsupport.rs.activity.rsupport.aas2", "com.samsung.android.sidegesturepad", "com.samsung.android.goodlock",
            "com.samsung.android.app.galaxyfinder", "com.samsung.android.app.appsedge", "com.samsung.android.galaxycontinuity", "com.samsung.android.oneconnect",
            "com.samsung.android.service.livedrawing", "com.samsung.android.themedesigner", "com.samsung.android.keyscafe", "com.samsung.android.app.interpreter",
            "com.samsung.android.app.tips", "com.samsung.android.voc", "com.sec.android.app.soundalive"
        )

        private val KEYBOARDS = setOf("com.samsung.android.honeyboard", "com.google.android.tts", "com.google.android.inputmethod.latin", "com.touchtype.swiftkey", "com.baidu.input_mi", "com.iflytek.inputmethod.miui")

        /** Samsung's own buttons next to Home and Back: Daily Board and the pen menu. */
        private val EXTRAS = setOf("com.samsung.android.homemode", "com.samsung.android.service.aircommand")

        /** Can answer questions without having an icon of their own. */
        private val ASSISTANTS = setOf(
            "com.google.android.googlequicksearchbox", "com.google.android.apps.bard", "com.openai.chatgpt", "com.anthropic.claude", "com.microsoft.copilot",
            "com.samsung.android.bixby.agent", "com.samsung.android.bixby.wakeup", "com.samsung.android.visionintelligence", "com.samsung.android.app.spage",
            "com.samsung.android.app.cocktailbarservice", "com.samsung.android.smartmirroring", "com.miui.voiceassist",
            // The pen menu, clipboard, screen capture and sharing tools of Samsung tablets
            "com.samsung.android.aircommandmanager", "com.samsung.android.app.clipboardedge", "com.samsung.android.app.taskedge",
            "com.samsung.android.app.smartcapture", "com.samsung.android.bixbyvision.framework", "com.samsung.android.app.sharelive", "com.samsung.android.app.interpreter"
        )
    }
}
