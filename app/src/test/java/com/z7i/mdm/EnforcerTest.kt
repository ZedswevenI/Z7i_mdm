package com.z7i.mdm

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.UserManager
import androidx.test.core.app.ApplicationProvider
import com.z7i.mdm.admin.MdmDeviceAdminReceiver
import com.z7i.mdm.core.*
import com.z7i.mdm.core.ControlResult.Status
import com.z7i.mdm.enforce.Enforcer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 31, 32, 33, 34], shadows = [FullPolicyManager::class])
class EnforcerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(app, MdmDeviceAdminReceiver::class.java)
    private val everything = listOf("app.learn", "app.exam", "app.calc", "com.openai.chatgpt", "com.instagram.android", "com.android.chrome", "com.android.vending", "com.android.settings")

    private fun install(name: String) {
        val info = PackageInfo().apply { packageName = name; applicationInfo = ApplicationInfo().apply { packageName = name; flags = ApplicationInfo.FLAG_INSTALLED } }
        val main = ComponentName(name, "$name.Main")
        shadowOf(app.packageManager).run {
            installPackage(info)
            addActivityIfNotPresent(main)
            addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
    }

    @Before fun setUp() {
        shadowOf(dpm).setDeviceOwner(admin)
        everything.forEach(::install)
    }

    private fun classroom(kiosk: Boolean = true, apps: Set<String> = setOf("app.learn")) = Classroom(kiosk, apps, false, false, false, true, 40, null, null, null)
    private val exam = Exam("e", "Maths", "app.exam", setOf("app.calc"), 0, 0, 10, true, true, 20, true, true)
    private fun policy(room: Classroom = classroom()) = Policy(1, Student("Asha", "E1"), false, "", room, listOf(exam), emptyList())
    private fun apply(mode: Mode, p: Policy = policy()) = Enforcer(app).apply(Decision(mode, exam.takeIf { mode == Mode.EXAM || mode == Mode.EXAM_READY }), p)
    private fun blocked() = everything.filter { dpm.isPackageSuspended(admin, it) || dpm.isApplicationHidden(admin, it) }.toSet()
    private fun active(name: String) = app.getSystemService(UserManager::class.java).hasUserRestriction(name)
    private fun failures(r: List<ControlResult>) = r.filter { it.status == Status.FAILED }.map { "${it.key}: ${it.reason}" }

    @Test fun `our start screen belongs to the kiosk`() {
        fun on() = app.packageManager.getComponentEnabledSetting(ComponentName(app, com.z7i.mdm.ui.BootScreen::class.java)) == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        apply(Mode.CLASSROOM); assertTrue(on())
        apply(Mode.EXAM); assertTrue(on())
        apply(Mode.CLASSROOM, policy(classroom(kiosk = false))); assertFalse(on())
        apply(Mode.CLASSROOM); assertTrue(on())
        Enforcer(app).release(); assertFalse("the manufacturer's home screen is back", on())
    }

    @Test fun `in class only approved apps can be opened`() {
        assertEquals(emptyList<String>(), failures(apply(Mode.CLASSROOM)))
        assertEquals(everything.toSet() - "app.learn", blocked())
        assertEquals(setOf("app.learn", app.packageName), dpm.getLockTaskPackages(admin).toSet())
        assertTrue(active(UserManager.DISALLOW_USB_FILE_TRANSFER) && active(UserManager.DISALLOW_FACTORY_RESET) && active(UserManager.DISALLOW_ADJUST_VOLUME))
        assertFalse("development builds stay reachable", active(UserManager.DISALLOW_DEBUGGING_FEATURES))
        assertFalse("students may use any Wi-Fi", active(UserManager.DISALLOW_CONFIG_WIFI))
        assertTrue(active(UserManager.DISALLOW_OUTGOING_CALLS) && active(UserManager.DISALLOW_SMS))
        // Older builds had set it. It would switch the mobile radio on again
        dpm.addUserRestriction(admin, UserManager.DISALLOW_AIRPLANE_MODE); apply(Mode.CLASSROOM)
        assertFalse(active(UserManager.DISALLOW_AIRPLANE_MODE))
        assertFalse(active(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS) || active(UserManager.DISALLOW_DATA_ROAMING))
    }

    @Test fun `an exam replaces the class apps and class rules return afterwards`() {
        apply(Mode.CLASSROOM)
        assertEquals(emptyList<String>(), failures(apply(Mode.EXAM)))
        assertEquals(everything.toSet() - setOf("app.exam", "app.calc"), blocked())
        assertEquals(setOf("app.exam", "app.calc", app.packageName), dpm.getLockTaskPackages(admin).toSet())
        assertTrue(dpm.getScreenCaptureDisabled(admin) && dpm.getCameraDisabled(admin))
        assertTrue(active("no_bluetooth"))
        assertEquals("E1", dpm.getApplicationRestrictions(admin, "app.exam").getString("enrollmentNumber"))
        assertEquals("e", dpm.getApplicationRestrictions(admin, "app.exam").getString("exam_id"))

        assertEquals(emptyList<String>(), failures(apply(Mode.CLASSROOM)))
        assertEquals(everything.toSet() - "app.learn", blocked())
        assertTrue("never a picture of the screen", dpm.getScreenCaptureDisabled(admin))
        assertFalse(dpm.getCameraDisabled(admin) || active("no_bluetooth"))
    }

    @Test fun `browsers stay blocked even when a policy names them`() {
        val web = android.content.ComponentName("com.unknown.web", "com.unknown.web.Main")
        install("com.unknown.web")
        shadowOf(app.packageManager).addIntentFilterForActivity(web, IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_BROWSABLE); addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("https") })
        for (kiosk in listOf(true, false)) {
            val r = apply(Mode.CLASSROOM, policy(classroom(kiosk, setOf("app.learn", "com.android.chrome", "com.unknown.web"))))
            assertEquals(emptyList<String>(), failures(r))
            for (b in listOf("com.android.chrome", "com.unknown.web")) assertTrue("$b, kiosk $kiosk", dpm.isPackageSuspended(admin, b))
            assertFalse("com.android.chrome" in dpm.getLockTaskPackages(admin) || "com.unknown.web" in dpm.getLockTaskPackages(admin))
        }
    }

    @Test fun `in the version for students a cable only charges`() {
        fun run(mode: Mode) = Enforcer(app, development = false).apply(Decision(mode, exam.takeIf { mode == Mode.EXAM }), policy())
        fun closed() = active(UserManager.DISALLOW_DEBUGGING_FEATURES) && active(UserManager.DISALLOW_USB_FILE_TRANSFER) && active(UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA)
        fun data() = android.os.Build.VERSION.SDK_INT >= 31 && dpm.isUsbDataSignalingEnabled
        for (mode in listOf(Mode.CLASSROOM, Mode.EXAM, Mode.LOCKED, Mode.UNASSIGNED)) {
            assertEquals("$mode", emptyList<String>(), failures(run(mode)))
            assertTrue("$mode", closed() && !data())
        }
        run(Mode.MAINTENANCE)
        assertFalse("staff", closed())
        if (android.os.Build.VERSION.SDK_INT >= 31) assertTrue(data())
    }

    @Test fun `approved apps cannot be uninstalled, except by staff`() {
        fun kept() = dpm.isUninstallBlocked(admin, "app.learn")
        apply(Mode.CLASSROOM); assertTrue(kept())
        apply(Mode.EXAM); assertTrue("not during an exam either", kept())
        apply(Mode.MAINTENANCE); assertFalse(kept())
        assertTrue("never this app", dpm.isUninstallBlocked(admin, app.packageName))
        apply(Mode.CLASSROOM); assertTrue(kept())
    }

    @Test fun `an app is not told again about settings it already has`() {
        apply(Mode.CLASSROOM)
        val told = org.robolectric.shadow.api.Shadow.extract<FullPolicyManager>(dpm).told
        assertEquals("E1", dpm.getApplicationRestrictions(admin, "app.learn").getString("enrollmentNumber"))
        apply(Mode.CLASSROOM)
        assertEquals(1, told["app.learn"])
        apply(Mode.CLASSROOM, policy().copy(student = Student("Ravi", "E2")))
        assertEquals("E2", dpm.getApplicationRestrictions(admin, "app.learn").getString("enrollmentNumber"))
        assertEquals(2, told["app.learn"])
    }

    @Test fun `applying the same rules again changes nothing`() {
        apply(Mode.CLASSROOM)
        val before = blocked() to dpm.getLockTaskPackages(admin).toSet()
        apply(Mode.CLASSROOM)
        assertEquals(before, blocked() to dpm.getLockTaskPackages(admin).toSet())
    }

    @Test fun `an app that Android leaves out is blocked at the second try, or reported`() {
        val android = org.robolectric.shadow.api.Shadow.extract<FullPolicyManager>(dpm)
        android.overlooked["com.instagram.android"] = 1
        assertEquals(emptyList<String>(), failures(apply(Mode.CLASSROOM)))
        assertEquals(everything.toSet() - "app.learn", blocked())
        apply(Mode.MAINTENANCE)
        android.overlooked["com.instagram.android"] = 9
        assertEquals(listOf("apps.allowlist: Still open: com.instagram.android"), failures(apply(Mode.CLASSROOM)))
        android.overlooked.clear()
        assertEquals("the next check repairs it", emptyList<String>(), failures(apply(Mode.CLASSROOM)))
    }

    @Test fun `an app installed later is noticed and blocked`() {
        apply(Mode.CLASSROOM)
        install("com.new.game")
        val enforcer = Enforcer(app)
        assertTrue(enforcer.apps.isUnexpected("com.new.game"))
        apply(Mode.CLASSROOM)
        assertTrue(dpm.isPackageSuspended(admin, "com.new.game"))
        assertFalse(enforcer.apps.isUnexpected("com.new.game"))
    }

    @Test fun `staff do not end up on the manufacturer's home screen`() {
        val home = "com.sec.android.app.launcher"
        install(home)
        shadowOf(app.packageManager).addIntentFilterForActivity(ComponentName(home, "$home.Main"), IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT) })
        apply(Mode.CLASSROOM); assertTrue(dpm.isApplicationHidden(admin, home))
        apply(Mode.MAINTENANCE); assertTrue("stays closed", dpm.isApplicationHidden(admin, home))
        assertFalse("the settings are open", dpm.isPackageSuspended(admin, "com.android.settings"))
        Enforcer(app).release(); assertFalse("given back with the tablet", dpm.isPackageSuspended(admin, home) || dpm.isApplicationHidden(admin, home))
    }

    @Test fun `lock blocks everything and maintenance gives staff access but keeps the tablet managed`() {
        apply(Mode.LOCKED)
        assertEquals(everything.toSet(), blocked())
        apply(Mode.MAINTENANCE)
        assertEquals(emptySet<String>(), blocked())
        assertEquals(0, dpm.getLockTaskPackages(admin).size)
        assertTrue(active(UserManager.DISALLOW_FACTORY_RESET) && active(UserManager.DISALLOW_SAFE_BOOT))
        assertFalse(active(UserManager.DISALLOW_USB_FILE_TRANSFER))
        assertTrue(dpm.isDeviceOwnerApp(app.packageName))
    }

    @Test fun `apps without an icon that students used before are blocked too`() {
        for (name in listOf("com.samsung.android.app.routines", "com.samsung.knox.securefolder", "com.osp.app.signin"))
            shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = name; applicationInfo = ApplicationInfo().apply { packageName = name; flags = ApplicationInfo.FLAG_INSTALLED } })
        apply(Mode.CLASSROOM)
        for (name in listOf("com.samsung.android.app.routines", "com.samsung.knox.securefolder", "com.osp.app.signin")) assertTrue(name, dpm.isPackageSuspended(admin, name))
        apply(Mode.MAINTENANCE)
        assertFalse(dpm.isPackageSuspended(admin, "com.osp.app.signin"))
    }

    @Test fun `Samsung's extra buttons disappear and come back for staff`() {
        install("com.samsung.android.homemode")
        apply(Mode.CLASSROOM)
        assertTrue(dpm.isApplicationHidden(admin, "com.samsung.android.homemode"))
        apply(Mode.MAINTENANCE)
        assertFalse(dpm.isApplicationHidden(admin, "com.samsung.android.homemode"))
    }

    @Test fun `our keyboard replaces the tablet's own, except for staff`() {
        install("com.samsung.android.honeyboard")
        fun current() = android.provider.Settings.Secure.getString(app.contentResolver, "default_input_method")
        apply(Mode.CLASSROOM)
        assertEquals("com.z7i.mdm/.ui.Keyboard", current())
        assertTrue(dpm.isApplicationHidden(admin, "com.samsung.android.honeyboard"))
        apply(Mode.MAINTENANCE)
        assertFalse(dpm.isApplicationHidden(admin, "com.samsung.android.honeyboard"))
    }

    @Test fun `the power button opens no menu until Switch off was pressed`() {
        val menu = DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS
        fun free() = dpm.getLockTaskFeatures(admin) and menu != 0
        apply(Mode.CLASSROOM); assertFalse(free())
        Enforcer(app).allowPowerMenu(com.z7i.mdm.core.Rules.of(com.z7i.mdm.core.Decision(Mode.UNASSIGNED), null)); assertTrue(free())
        apply(Mode.CLASSROOM); assertFalse("closed again", free())
    }

    @Test fun `the regular check reports back when it is done`() {
        FakeKeyStore.install()
        for (c in listOf(com.z7i.mdm.sync.Mdm::class.java, Store::class.java)) c.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        var finished = false
        com.z7i.mdm.sync.Mdm.get(app).reconcile { finished = true }
        val end = System.currentTimeMillis() + 10_000
        while (!finished && System.currentTimeMillis() < end) { Thread.sleep(20); shadowOf(android.os.Looper.getMainLooper()).idle() }
        assertTrue(finished)
    }

    @Test fun `without device owner nothing is claimed`() {
        shadowOf(dpm).setDeviceOwner(null)
        assertEquals(listOf(Status.FAILED), apply(Mode.CLASSROOM).map { it.status })
    }

    @Test fun `setup applies restrictions but does not touch apps or the home screen`() {
        Enforcer(app).applyBaseline()
        assertTrue(active(UserManager.DISALLOW_FACTORY_RESET) && active(UserManager.DISALLOW_USB_FILE_TRANSFER))
        assertEquals(emptySet<String>(), blocked())
        assertEquals(0, dpm.getLockTaskPackages(admin).size)
    }

    @Test fun `holding Home starts no search, if the setup by cable allowed it`() {
        val secure = app.contentResolver
        fun result() = Enforcer(app).apply(Decision(Mode.CLASSROOM), policy()).first { it.key == "holdhome" }
        android.provider.Settings.Secure.putString(secure, "search_all_entrypoints_enabled", "1")
        android.provider.Settings.Secure.putString(secure, "assistant", "com.google.android.googlequicksearchbox/x")
        shadowOf(app).denyPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        assertEquals(ControlResult.Status.UNSUPPORTED, result().status)
        shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        assertEquals(ControlResult.Status.APPLIED, result().status)
        assertEquals("0", android.provider.Settings.Secure.getString(secure, "search_all_entrypoints_enabled"))
        assertEquals("", android.provider.Settings.Secure.getString(secure, "assistant").orEmpty())
        assertEquals("0", android.provider.Settings.Global.getString(secure, "function_key_config_doublepress"))
    }

    @Test fun `Samsung's window bar is switched off, if the setup by cable allowed it`() {
        fun value() = android.provider.Settings.Global.getString(app.contentResolver, Enforcer.WINDOW_BAR)
        fun result() = Enforcer(app).apply(Decision(Mode.CLASSROOM), policy()).first { it.key == "windowbar" }
        assertEquals("other makers have none", ControlResult.Status.UNSUPPORTED, result().status)
        org.robolectric.shadows.ShadowBuild.setManufacturer("samsung")
        android.provider.Settings.Global.putString(app.contentResolver, Enforcer.WINDOW_BAR, "1")
        shadowOf(app).denyPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        assertEquals("staff can see which tablet was not set up by cable", ControlResult.Status.UNSUPPORTED, result().status)
        shadowOf(app).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        assertEquals(ControlResult.Status.APPLIED, result().status)
        assertEquals("0", value())
        shadowOf(app).denyPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        assertEquals("switched off by the setup program itself", ControlResult.Status.APPLIED, result().status)
    }
}
