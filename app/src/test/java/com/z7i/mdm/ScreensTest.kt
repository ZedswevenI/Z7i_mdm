package com.z7i.mdm

import android.app.Activity
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import com.z7i.mdm.admin.MdmDeviceAdminReceiver
import com.z7i.mdm.core.*
import com.z7i.mdm.sync.Mdm
import com.z7i.mdm.sync.UiState
import com.z7i.mdm.ui.TabletActivity
import com.z7i.mdm.ui.WifiConnectActivity
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws every student screen in several sizes, checks the layout, and saves pictures when mdm.screens is set. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class Screens(private val sizes: Map<String, String>) {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val now = System.currentTimeMillis()
    private val exam = Exam("e", "Mathematics – Term 2", "app.exam", emptySet(), now - 60_000, now + 600_000, now + 7_200_000, true, true, 20, true, true)
    private val names = listOf("Student", "Assignments", "NCERT Books", "Calculator", "Dictionary", "Science Lab", "Drawing", "Library")
    private val problems = mutableListOf<String>()

    @Before fun setUp() {
        // Otherwise the objects of the previous test, with its battery and settings, would be used
        for (c in listOf(Mdm::class.java, Store::class.java)) c.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        FakeKeyStore.install()
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setDeviceOwner(ComponentName(app, MdmDeviceAdminReceiver::class.java))
        shadowOf(app.getSystemService(android.os.BatteryManager::class.java)).setIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY, 84)
        val colors = listOf(0xFF3D6FB4, 0xFF4C8C6B, 0xFFB8743C, 0xFF6A5C9E, 0xFF9C4A55, 0xFF3B8C99, 0xFF7A7F3C, 0xFF5B6472)
        names.forEachIndexed { i, label ->
            val name = "app.n$i"; val main = ComponentName(name, "$name.Main")
            shadowOf(app.packageManager).run {
                installPackage(PackageInfo().apply { packageName = name; applicationInfo = ApplicationInfo().apply { packageName = name; nonLocalizedLabel = label; flags = ApplicationInfo.FLAG_INSTALLED } })
                addActivityIfNotPresent(main)
                addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
                setApplicationIcon(name, GradientDrawable().apply { setColor(colors[i].toInt()); cornerRadius = 30f; setSize(72, 72) })
            }
        }
        app.getSharedPreferences("mdm_state", 0).edit().putString("device_id", "7c1b1f0e-3f7a").commit()
        Store.get(app).controls = listOf("device.owner", "kiosk", "capture", "apps.allowlist").map { ControlResult(it, ControlResult.Status.APPLIED) } + ControlResult("usb", ControlResult.Status.UNSUPPORTED, "The tablet cannot switch off USB data; file transfer is still blocked")
    }

    private fun policy(apps: Int = names.size, exams: List<Exam> = emptyList(), locked: Boolean = false, student: Student? = Student("Asha Raman", "E-1042", "JEE Main 2027 - Batch A")) =
        Policy(4, student, locked, "", Classroom(true, (0 until apps).map { "app.n$it" }.toSet(), false, false, false, false, null, null, null, null), exams, emptyList())

    private fun state(mode: Mode, p: Policy? = policy(), e: Exam? = null, online: Boolean = true, until: Long? = null) {
        val mdm = Mdm.get(app)
        // The background worker would replace the state with the real one
        listOf("worker", "network").forEach { f -> (Mdm::class.java.getDeclaredField(f).apply { isAccessible = true }.get(mdm) as java.util.concurrent.ExecutorService).shutdownNow() }
        listOf("worker", "network").forEach { f -> Mdm::class.java.getDeclaredField(f).apply { isAccessible = true }.set(mdm, IdleExecutor()) }
        @Suppress("UNCHECKED_CAST")
        (Mdm::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(mdm) as MutableStateFlow<UiState>).value =
            UiState(true, true, p, Decision(mode, e, until), Store.get(app).controls, online, false, now - 180_000)
    }

    /** The worker is occupied, so the checks have not answered yet. */
    private fun busy() = Mdm::class.java.getDeclaredField("worker").apply { isAccessible = true }.set(Mdm.get(app), object : java.util.concurrent.ThreadPoolExecutor(0, 1, 1, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()) { override fun execute(r: Runnable) = Unit })

    /** Runs only what reads, such as the exam checks; nothing that applies rules. */
    private class IdleExecutor : java.util.concurrent.AbstractExecutorService() {
        override fun execute(r: Runnable) { if (readsOnly()) r.run() }
        private fun readsOnly() = Thread.currentThread().stackTrace.any { it.methodName == "loadExamChecks" }
        override fun shutdown() = Unit
        override fun shutdownNow() = mutableListOf<Runnable>()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(t: Long, u: java.util.concurrent.TimeUnit) = true
    }

    private fun <A : Activity> draw(name: String, type: Class<A>, prepare: (A) -> Unit = {}) {
        for ((size, qualifiers) in sizes) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            RuntimeEnvironment.setFontScale(if (size == "large") 1.3f else 1f)
            Robolectric.buildActivity(type).use { c ->
                val activity = c.setup().get()
                repeat(6) { Thread.sleep(30); shadowOf(Looper.getMainLooper()).idle() }
                prepare(activity)
                repeat(6) { Thread.sleep(30); shadowOf(Looper.getMainLooper()).idle() }
                val root = activity.window.decorView
                val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(image))
                check("$name-$size", root)
                System.getProperty("mdm.screens")?.let { dir -> File(dir).mkdirs(); File(dir, "$name-$size.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            }
        }
        RuntimeEnvironment.setFontScale(1f)
    }

    /** Text that is cut off, things outside the screen, and targets that are too small for a finger. */
    private fun check(where: String, root: View) {
        val density = root.resources.displayMetrics.density
        fun visit(v: View, scrolls: Boolean) {
            if (!v.isVisible) return
            val at = IntArray(2).also(v::getLocationInWindow)
            val id = runCatching { v.resources.getResourceEntryName(v.id) }.getOrDefault(v.javaClass.simpleName)
            if (at[0] < 0 || at[0] + v.width > root.width) problems += "$where: $id reaches outside the screen"
            if (!scrolls && at[1] + v.height > root.height) problems += "$where: $id below the screen"
            if (v is android.widget.Button && v.text.isEmpty()) problems += "$where: button $id has no text"
            if (v.id == R.id.stageTitle && (v as TextView).text.isEmpty()) problems += "$where: no title"
            if (v is TextView && v.text.isNotEmpty() && v.layout != null) {
                val l = v.layout
                if (l.height > v.height - v.compoundPaddingTop - v.compoundPaddingBottom + 1) problems += "$where: text cut off in $id: ${v.text}"
                if ((0 until l.lineCount).any { l.getEllipsisCount(it) > 0 }) problems += "$where: text shortened in $id: ${v.text}"
            }
            if (v.isClickable && v.height > 0 && (v.height < 47 * density || v.width < 47 * density)) problems += "$where: $id is small to touch (${v.width / density}x${v.height / density})"
            if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i), scrolls || v is android.widget.ScrollView || v is androidx.recyclerview.widget.RecyclerView)
        }
        visit(root, false)
    }

    private fun done() = assertEquals(emptyList<String>(), problems)

    @Test fun home() { state(Mode.CLASSROOM, policy(student = Student("Venkata Raghunathan", "TT-2026-10425"))); draw("home-long", LauncherActivity::class.java); state(Mode.CLASSROOM); draw("home", LauncherActivity::class.java) { assertTrue(it.findViewById<TextView>(R.id.number).text.toString() == "E-1042") }; done() }
    @Test fun homeCharging() {
        // A computer charges so slowly that Android itself says it is not charging
        shadowOf(app.getSystemService(android.os.BatteryManager::class.java)).setIsCharging(false)
        app.sendStickyBroadcast(android.content.Intent(android.content.Intent.ACTION_BATTERY_CHANGED).putExtra(android.os.BatteryManager.EXTRA_PLUGGED, android.os.BatteryManager.BATTERY_PLUGGED_USB))
        state(Mode.CLASSROOM); draw("home-charging", LauncherActivity::class.java) { assertTrue(it.findViewById<View>(R.id.battery).contentDescription.startsWith("Charging")) }; done()
    }
    @Test @Config(shadows = [FullPolicyManager::class]) fun screenStaysOn() {
        fun timeout() = android.provider.Settings.System.getInt(app.contentResolver, android.provider.Settings.System.SCREEN_OFF_TIMEOUT, 0)
        com.z7i.mdm.ui.Display.start(app)
        state(Mode.CLASSROOM)
        Robolectric.buildActivity(LauncherActivity::class.java).use { c ->
            val home = c.setup().get()
            assertEquals(180_000, timeout())
            fun open(name: String) = LauncherActivity::class.java.getDeclaredMethod("start", String::class.java, View::class.java).apply { isAccessible = true }.invoke(home, name, null)
            open("app.n0"); assertEquals(1_800_000, timeout())
            c.pause().resume(); assertEquals(180_000, timeout())
            state(Mode.EXAM, e = exam); open("app.n0"); assertEquals("never dark in an exam", Int.MAX_VALUE, timeout())
        }
    }
    @Test fun internetOverTheSimCard() {
        val connectivity = app.getSystemService(android.net.ConnectivityManager::class.java)
        fun symbol(transport: Int): Int {
            val c = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
            shadowOf(c).addTransportType(transport); shadowOf(c).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, c)
            state(Mode.CLASSROOM)
            return Robolectric.buildActivity(LauncherActivity::class.java).use { it.setup(); shadowOf(it.get().findViewById<android.widget.ImageView>(R.id.wifi).drawable).createdFromResId }
        }
        assertEquals(R.drawable.ic_wifi, symbol(android.net.NetworkCapabilities.TRANSPORT_WIFI))
        assertEquals(R.drawable.ic_mobile, symbol(android.net.NetworkCapabilities.TRANSPORT_CELLULAR))
    }
    @Test fun failedInstall() {
        val shown = "could not be installed"
        fun problems(mode: Mode): Boolean {
            state(mode); val flow = Mdm.get(app).state as MutableStateFlow<UiState>
            flow.value = flow.value.copy(installs = mapOf("com.x.app" to "The file is not the one staff checked"))
            return Robolectric.buildActivity(TabletActivity::class.java).use { c ->
                c.setup(); shadowOf(Looper.getMainLooper()).idle()
                val found = arrayListOf<android.view.View>()
                fun walk(v: android.view.View) { found += v; if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
                walk(c.get().window.decorView)
                found.any { it is android.widget.TextView && it.text.contains(shown) }
            }
        }
        assertFalse("not for students", problems(Mode.CLASSROOM))
        assertTrue("for staff", problems(Mode.MAINTENANCE))
        // No longer wanted, or installed by now: gone without a restart
        val mdm = Mdm.get(app)
        Mdm::class.java.getDeclaredMethod("install").apply { isAccessible = true }.invoke(mdm)
        assertTrue(mdm.state.value.installs.isEmpty())
    }
    /** Right after the setup there may be no keyboard yet. */
    @Test fun numberPad() {
        state(Mode.UNASSIGNED, null)
        Robolectric.buildActivity(LauncherActivity::class.java).use { c ->
            c.setup(); c.get().findViewById<View>(R.id.stageMain).performClick(); shadowOf(Looper.getMainLooper()).idle()
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            val code = dialog.findViewById<android.widget.EditText>(R.id.code)!!
            val found = arrayListOf<android.widget.Button>()
            fun walk(v: View) { if (v is android.widget.Button) found += v; if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
            walk(dialog.findViewById(R.id.pad)!!)
            fun press(t: String) = found.single { it.text.toString() == t }.performClick()
            "2601019".forEach { press(it.toString()) }; press("⌫")
            assertEquals("260101", code.text.toString())
            assertFalse("no keyboard is needed", code.showSoftInputOnFocus)
        }
    }
    @Test fun messageFromStaff() {
        state(Mode.CLASSROOM); val mdm = Mdm.get(app)
        Robolectric.buildActivity(LauncherActivity::class.java).use { c ->
            c.setup(); mdm.homeVisible = true; mdm.showMessage("Exam in 10 minutes"); shadowOf(Looper.getMainLooper()).idle()
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
            assertTrue(dialog.isShowing)
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); shadowOf(Looper.getMainLooper()).idle()
            assertFalse(dialog.isShowing); assertNull(mdm.state.value.message)
        }
    }
    @Test fun homeWithExam() { state(Mode.CLASSROOM, e = exam); draw("home-exam", LauncherActivity::class.java); done() }
    @Test fun homeEmptyOffline() { state(Mode.CLASSROOM, policy(0), online = false); draw("home-empty", LauncherActivity::class.java); done() }
    @Test fun examReady() { state(Mode.EXAM_READY, e = exam.copy(startsAt = now - 1000)); draw("exam-ready", LauncherActivity::class.java); done() }
    @Test fun homeCharge() {
        shadowOf(app.getSystemService(android.os.BatteryManager::class.java)).setIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY, 22)
        state(Mode.CLASSROOM, policy(exams = listOf(exam.copy(startsAt = now + 3_000_000))))
        draw("home-charge", LauncherActivity::class.java) { assertTrue(it.findViewById<View>(R.id.charge).isVisible) }; done()
    }
    @Test fun examChecking() { state(Mode.EXAM_READY, e = exam); busy(); draw("exam-checking", LauncherActivity::class.java); done() }
    @Test fun examPrepare() { state(Mode.CLASSROOM, e = exam); draw("exam-prepare", LauncherActivity::class.java) { it.findViewById<View>(R.id.examOpen).performClick() }; done() }
    @Test fun examRunning() { state(Mode.EXAM, e = exam); draw("exam-running", LauncherActivity::class.java); done() }
    @Test fun icon() {
        val image = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        app.getDrawable(R.mipmap.ic_launcher)!!.apply { setBounds(0, 0, 192, 192) }.draw(Canvas(image))
        assertNotEquals(image.getPixel(96, 60), image.getPixel(96, 20))
        System.getProperty("mdm.screens")?.let { File(it, "icon.png").outputStream().use { o -> image.compress(Bitmap.CompressFormat.PNG, 100, o) } }
    }
    @Test fun locked() { state(Mode.LOCKED, policy(locked = true)); draw("locked", LauncherActivity::class.java); done() }
    @Test fun maintenance() { state(Mode.MAINTENANCE, until = now + 900_000); draw("maintenance", LauncherActivity::class.java); done() }
    @Test fun unassigned() { state(Mode.CLASSROOM, policy(0, student = null)); draw("unassigned", LauncherActivity::class.java) { assertEquals(app.getString(R.string.student_enter), it.findViewById<TextView>(R.id.stageMain).text.toString()) }; done() }
    private fun pinPolicy() = policy().let { it.copy(classroom = it.classroom.copy(studentPin = true)) }
    @Test fun pinChoose() { state(Mode.CLASSROOM, pinPolicy()); draw("pin-choose", LauncherActivity::class.java); done() }
    @Test fun pinEnter() {
        state(Mode.CLASSROOM, pinPolicy())
        val pin = Mdm.get(app).pin; val wait = java.util.concurrent.CountDownLatch(1)
        pin.create("2580", pinPolicy()) { wait.countDown() }; wait.await(); pin.lock()
        draw("pin-enter", LauncherActivity::class.java) { a -> repeat(2) { (a.findViewById<ViewGroup>(R.id.row1).getChildAt(it)).performClick() } }; done()
    }
    @Test fun boot() {
        shadowOf(app.getSystemService(android.os.UserManager::class.java)).setUserUnlocked(false)
        draw("boot", com.z7i.mdm.ui.BootScreen::class.java); done()
    }
    @Test fun swipe() {
        state(Mode.CLASSROOM, pinPolicy()); Mdm.get(app).onScreenOff()
        draw("swipe", LauncherActivity::class.java) {
            assertTrue(it.findViewById<View>(R.id.swipe).isVisible)
            assertEquals("Asha Raman", it.findViewById<TextView>(R.id.swipeName).text.toString())
            assertTrue(it.findViewById<TextView>(R.id.swipeNumber).text.endsWith("E-1042"))
            assertTrue(it.findViewById<TextView>(R.id.swipeBattery).text.contains("%"))
            assertEquals("JEE Main 2027 - Batch A", it.findViewById<TextView>(R.id.swipeBatch).text.toString())
            assertTrue(it.findViewById<View>(R.id.swipeBatch).isVisible)
        }; done()
    }
    @Test fun display() { state(Mode.CLASSROOM); com.z7i.mdm.ui.Display.setReading(app, true, 60); draw("display", com.z7i.mdm.ui.DisplayActivity::class.java); done() }
    @Test fun tablet() { state(Mode.CLASSROOM); draw("tablet", TabletActivity::class.java); done() }
    @Test fun enroll() {
        state(Mode.UNASSIGNED, null)
        val mdm = Mdm.get(app)
        @Suppress("UNCHECKED_CAST")
        (Mdm::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(mdm) as MutableStateFlow<UiState>).value = mdm.state.value.copy(enrolled = false)
        draw("enroll", MainActivity::class.java); done()
    }
    @Test fun codeFromTheSetupScript() {
        state(Mode.UNASSIGNED, null)
        val mdm = Mdm.get(app)
        @Suppress("UNCHECKED_CAST")
        (Mdm::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(mdm) as MutableStateFlow<UiState>).value = mdm.state.value.copy(enrolled = false)
        fun open(code: String) = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra("setup_code", code)).use { it.create() }
        open("too-short"); assertNull(Store.get(app).pendingToken)
        open("ABCD-EFGH-2345"); assertEquals("ABCDEFGH2345", Store.get(app).pendingToken)
        Store.get(app).pendingToken = null
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setDeviceOwner(null)
        open("ABCD-EFGH-2345"); assertEquals("kept until the tablet is managed", "ABCDEFGH2345", Store.get(app).pendingToken)
        // Android tells us that we have control now: our screen opens by itself, but only with a code and before joining
        app.getSharedPreferences("mdm_state", 0).edit().remove("device_id").commit(); assertFalse(Store.get(app).isEnrolled)
        val changed = Intent(DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED)
        val shadow = shadowOf(app); while (shadow.nextStartedActivity != null) Unit
        com.z7i.mdm.admin.MdmDeviceAdminReceiver().onReceive(app, changed); assertNull("not ours yet", shadow.nextStartedActivity)
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setDeviceOwner(android.content.ComponentName(app, com.z7i.mdm.admin.MdmDeviceAdminReceiver::class.java))
        com.z7i.mdm.admin.MdmDeviceAdminReceiver().onReceive(app, changed); assertEquals(MainActivity::class.java.name, shadow.nextStartedActivity?.component?.className)
        Store.get(app).pendingToken = null
        com.z7i.mdm.admin.MdmDeviceAdminReceiver().onReceive(app, changed); assertNull(shadow.nextStartedActivity)
    }
    @Test fun wifi() {
        state(Mode.CLASSROOM)
        val wifi = shadowOf(app.getSystemService(android.net.wifi.WifiManager::class.java))
        fun result(name: String, caps: String, level: Int) = org.robolectric.shadows.ShadowScanResult.newInstance(name, "02:00:00:00:00:0${name.length % 10}", caps, level, 2400)
        wifi.setScanResults(listOf(result("Home", "[WPA2-PSK-CCMP][ESS]", -45), result("Library Free Wi-Fi", "[ESS]", -60), result("Greenfield School", "[RSN-SAE-CCMP][ESS]", -55), result("Office", "[WPA2-EAP-CCMP][ESS]", -75), result("Home", "[ESS]", -80)))
        val shown = com.z7i.mdm.manager.NetworkManager(app).networks()
        assertEquals("the open one with the same name too", 5, shown.size)
        assertEquals(setOf("Home", "Library Free Wi-Fi"), shown.filter { it.security == com.z7i.mdm.manager.Security.OPEN }.map { it.name }.toSet())
        draw("wifi", WifiConnectActivity::class.java); done()
    }
}

// Two classes, so that they can run at the same time
class TabletScreensTest : Screens(mapOf("landscape" to "w1280dp-h800dp-land-mdpi", "portrait" to "w800dp-h1280dp-port-mdpi"))
class OtherScreensTest : Screens(mapOf("small" to "w360dp-h720dp-port-xhdpi", "dark" to "w1280dp-h800dp-land-night-mdpi", "large" to "w960dp-h600dp-land-mdpi"))
