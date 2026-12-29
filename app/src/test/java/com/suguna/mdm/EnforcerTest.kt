package com.suguna.mdm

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
import com.suguna.mdm.admin.MdmDeviceAdminReceiver
import com.suguna.mdm.core.*
import com.suguna.mdm.core.ControlResult.Status
import com.suguna.mdm.enforce.Enforcer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 34])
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

    private fun classroom(sites: List<String> = emptyList(), kiosk: Boolean = true) = Classroom(kiosk, setOf("app.learn"), sites, false, false, false, true, 40, null, null, null)
    private val exam = Exam("e", "Maths", "app.exam", setOf("app.calc"), emptyList(), 0, 0, 10, true, true, 20, true, true)
    private fun policy(room: Classroom = classroom()) = Policy(1, Student("Asha", "E1"), false, "", room, listOf(exam), emptyList())
    private fun apply(mode: Mode, p: Policy = policy()) = Enforcer(app).apply(Decision(mode, exam.takeIf { mode == Mode.EXAM || mode == Mode.EXAM_READY }), p)
    private fun blocked() = everything.filter { dpm.isPackageSuspended(admin, it) || dpm.isApplicationHidden(admin, it) }.toSet()
    private fun active(name: String) = app.getSystemService(UserManager::class.java).hasUserRestriction(name)
    /** Robolectric 4.13 cannot switch the status bar or read back screen capture. Both are on the tablet test list. */
    private val notSimulated = setOf("statusbar", "capture")
    private fun failures(r: List<ControlResult>) = r.filter { it.status == Status.FAILED && it.key !in notSimulated }.map { "${it.key}: ${it.reason}" }

    @Test fun `in class only approved apps can be opened`() {
        assertEquals(emptyList<String>(), failures(apply(Mode.CLASSROOM)))
        assertEquals(everything.toSet() - "app.learn", blocked())
        assertEquals(setOf("app.learn", app.packageName), dpm.getLockTaskPackages(admin).toSet())
        assertTrue(active(UserManager.DISALLOW_USB_FILE_TRANSFER) && active(UserManager.DISALLOW_FACTORY_RESET) && active(UserManager.DISALLOW_ADJUST_VOLUME))
        assertFalse("development builds stay reachable", active(UserManager.DISALLOW_DEBUGGING_FEATURES))
        assertFalse("students may use any Wi-Fi", active(UserManager.DISALLOW_CONFIG_WIFI))
    }

    @Test fun `an exam replaces the class apps and class rules return afterwards`() {
        apply(Mode.CLASSROOM)
        assertEquals(emptyList<String>(), failures(apply(Mode.EXAM)))
        assertEquals(everything.toSet() - setOf("app.exam", "app.calc"), blocked())
        assertEquals(setOf("app.exam", "app.calc", app.packageName), dpm.getLockTaskPackages(admin).toSet())
        assertTrue(dpm.getCameraDisabled(admin))
        assertTrue(active("no_bluetooth"))
        assertEquals("E1", dpm.getApplicationRestrictions(admin, "app.exam").getString("enrollmentNumber"))
        assertEquals("e", dpm.getApplicationRestrictions(admin, "app.exam").getString("exam_id"))

        assertEquals(emptyList<String>(), failures(apply(Mode.CLASSROOM)))
        assertEquals(everything.toSet() - "app.learn", blocked())
        assertFalse(dpm.getCameraDisabled(admin) || active("no_bluetooth"))
    }

    @Test fun `the browser opens approved websites only`() {
        apply(Mode.CLASSROOM, policy(classroom(listOf("ncert.nic.in"))))
        assertFalse(Rules.BROWSER in blocked())
        dpm.getApplicationRestrictions(admin, Rules.BROWSER).let {
            assertArrayEquals(arrayOf("*"), it.getStringArray("URLBlocklist"))
            assertArrayEquals(arrayOf("ncert.nic.in"), it.getStringArray("URLAllowlist"))
        }
        apply(Mode.EXAM, policy(classroom(listOf("ncert.nic.in"))))
        assertTrue("not in an exam without websites", Rules.BROWSER in blocked())
    }

    @Test fun `applying the same rules again changes nothing`() {
        apply(Mode.CLASSROOM)
        val before = blocked() to dpm.getLockTaskPackages(admin).toSet()
        apply(Mode.CLASSROOM)
        assertEquals(before, blocked() to dpm.getLockTaskPackages(admin).toSet())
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
}
