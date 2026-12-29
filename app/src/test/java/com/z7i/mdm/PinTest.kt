package com.z7i.mdm

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import com.z7i.mdm.admin.MdmDeviceAdminReceiver
import com.z7i.mdm.core.*
import com.z7i.mdm.sync.Mdm
import com.z7i.mdm.sync.PinLock
import com.z7i.mdm.sync.PinLock.Result.*
import com.z7i.mdm.sync.UiState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FullPolicyManager::class])
class PinTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val events = mutableListOf<String>()
    private var time = 1_000_000L
    private lateinit var store: Store
    private lateinit var lock: PinLock

    private fun policy(student: String? = "E-2580", on: Boolean = true, kiosk: Boolean = true) =
        Policy(1, student?.let { Student("Asha", it) }, false, "", Classroom(kiosk, emptySet(), false, false, false, false, null, null, null, null, on), emptyList(), emptyList())
    private fun state(p: Policy = policy(), mode: Mode = Mode.CLASSROOM) = UiState(true, true, p, Decision(mode, null), emptyList())
    private fun create(pin: String, p: Policy = policy()) = CompletableFuture<Unit>().also { f -> lock.create(pin, p) { f.complete(Unit) } }.get(10, TimeUnit.SECONDS)
    private fun check(pin: String, p: Policy = policy()) = CompletableFuture<PinLock.Result>().also { f -> lock.check(pin, p) { f.complete(it) } }.get(10, TimeUnit.SECONDS)
    private fun lock() = PinLock(app, store, { time }) { events += it }
    private fun boots(n: Int) = Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, n)

    @Before fun setUp() {
        FakeKeyStore.install()
        for (c in listOf(Mdm::class.java, Store::class.java)) c.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setDeviceOwner(ComponentName(app, MdmDeviceAdminReceiver::class.java))
        boots(1)
        store = Store.get(app)
        lock = lock()
    }

    @Test fun `only the right PIN opens, and a dark screen or a restart locks again`() {
        assertTrue("locked until a PIN is chosen", lock.isLocked(state()) && !lock.hasPin(policy()))
        create("4917")
        assertFalse(lock.isLocked(state()))
        lock.lock()
        assertTrue(lock.isLocked(state()))
        assertEquals(WRONG, check("4918")); assertTrue(lock.isLocked(state()))
        assertEquals(OK, check("4917")); assertFalse(lock.isLocked(state()))
        assertFalse("still open when only the app restarts", lock().isLocked(state()))
        boots(2)
        assertTrue("restart", lock().isLocked(state()))
        assertEquals(OK, lock().let { lock = it; check("4917") })
    }

    @Test fun `guessing is slowed down, also across a restart of the app`() {
        create("4917"); lock.lock()
        repeat(5) { assertEquals(WRONG, check("1111")) }
        assertEquals("even the right one has to wait", WAIT, check("4917"))
        lock = lock()
        assertEquals(WAIT, check("4917"))
        time += 30_001
        assertEquals(WRONG, check("2222"))
        time += 30_001
        assertEquals("the wait doubles", WAIT, check("4917"))
        time += 30_001
        assertEquals(OK, check("4917"))
        assertEquals(1, events.count { it == "STUDENT_PIN_BLOCKED" })
    }

    @Test fun `a new student or a reset by staff asks for a new PIN`() {
        create("4917")
        val other = policy("E-7777")
        assertTrue(lock.isLocked(state(other)) && !lock.hasPin(other))
        lock.reset()
        assertTrue(lock.isLocked(state()) && !lock.hasPin(policy()))
        assertEquals(listOf("STUDENT_PIN_SET", "STUDENT_PIN_RESET"), events)
    }

    @Test fun `not where it would do harm or could be walked around`() {
        assertFalse("exam", lock.isLocked(state(mode = Mode.EXAM)))
        assertFalse("maintenance", lock.isLocked(state(mode = Mode.MAINTENANCE)))
        assertFalse("no student", lock.isLocked(state(policy(null))))
        assertFalse("switched off by the school", lock.isLocked(state(policy(on = false))))
        assertFalse("no kiosk", lock.isLocked(state(policy(kiosk = false))))
        for (easy in listOf("0000", "1234", "9876", "2580")) assertTrue(easy, lock.isTooSimple(easy, policy()))
        assertFalse(lock.isTooSimple("4917", policy()))
    }

    @Test fun `the PIN is not stored in readable form`() {
        create("491738")
        val file = app.getSharedPreferences("mdm_state", 0).all.toString()
        assertFalse(file.contains("491738"))
        assertTrue(store.pin!!.split('|').size == 3 && !store.pin!!.contains("491738"))
    }

    @Test fun `the home screen hides behind the PIN until it is passed`() {
        val mdm = Mdm.get(app)
        @Suppress("UNCHECKED_CAST") val live = Mdm::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(mdm) as MutableStateFlow<UiState>
        listOf("worker", "network").forEach { f -> (Mdm::class.java.getDeclaredField(f).apply { isAccessible = true }.get(mdm) as java.util.concurrent.ExecutorService).shutdownNow(); Mdm::class.java.getDeclaredField(f).apply { isAccessible = true }.set(mdm, object : java.util.concurrent.ThreadPoolExecutor(0, 1, 1, TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()) { override fun execute(r: Runnable) = Unit }) }
        live.value = state()
        val home = Robolectric.buildActivity(LauncherActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        val cover = home.findViewById<View>(R.id.pin)
        assertTrue(cover.isShown && cover.isClickable)
        assertFalse("a keyboard cannot reach it", home.findViewById<View>(R.id.tablet).isShown)
        assertTrue("no screenshots", home.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        val screen = home
        fun press(digits: String) {
            digits.forEach { d -> listOf(R.id.row1, R.id.row2, R.id.row3, R.id.row4).flatMap { screen.findViewById<ViewGroup>(it).children.toList() }.first { (it as Button).text.toString() == d.toString() }.performClick() }
            screen.findViewById<View>(R.id.ok).performClick()
        }
        screen.onBackPressedDispatcher.onBackPressed()
        assertFalse("Back does not leave", screen.isFinishing || !cover.isShown)
        press("1234"); press("4917"); press("4916")
        assertFalse(mdm.pin.hasPin(live.value.policy))
        press("4917"); press("4917")
        val end = System.currentTimeMillis() + 10_000
        while (cover.isShown && System.currentTimeMillis() < end) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
        assertFalse(cover.isShown)
        assertTrue(home.findViewById<View>(R.id.tablet).isShown)
        assertTrue("screenshots by staff work again", home.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
        assertFalse(mdm.pin.isLocked(live.value))
        while (shadowOf(app).nextStartedActivity != null) Unit
        mdm.onScreenOff()
        assertTrue(mdm.pin.isLocked(live.value))
        assertEquals(Intent(app, LauncherActivity::class.java).component, shadowOf(app).nextStartedActivity.component)
    }
}
