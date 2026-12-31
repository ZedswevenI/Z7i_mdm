package com.z7i.mdm

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.z7i.mdm.admin.MdmDeviceAdminReceiver
import com.z7i.mdm.core.Mode
import com.z7i.mdm.core.Store
import com.z7i.mdm.service.MdmWebSocketService
import com.z7i.mdm.sync.ExamStart
import com.z7i.mdm.sync.Mdm
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** The app's own code against the real server. Started by "npm run test:android" in the backend; skipped otherwise. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FullPolicyManager::class])
class EndToEndTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(app, MdmDeviceAdminReceiver::class.java)

    /** Something staff would do in the dashboard. */
    private fun staff(step: String, vararg values: Pair<String, Any?>): JSONObject {
        val c = URL("${System.getProperty("mdm.e2e.control")}/$step").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.outputStream.write(JSONObject(mapOf(*values)).toString().toByteArray())
        assertEquals("$step: ${c.responseCode}", 200, c.responseCode)
        return JSONObject(c.inputStream.reader().readText())
    }

    private fun install(name: String): File {
        val file = File.createTempFile(name, ".apk").apply { writeText("app $name") }
        val main = ComponentName(name, "$name.Main")
        shadowOf(app.packageManager).run {
            installPackage(PackageInfo().apply { packageName = name; lastUpdateTime = 1; applicationInfo = ApplicationInfo().apply { packageName = name; sourceDir = file.path; flags = ApplicationInfo.FLAG_INSTALLED } })
            addActivityIfNotPresent(main)
            addIntentFilterForActivity(main, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
        return file
    }

    private fun <T> until(what: String, check: () -> T?): T {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            check()?.let { return it }
            Thread.sleep(40)
        }
        throw AssertionError("Timed out: $what; state ${Mdm.get(app).state.value.let { it.decision.mode to it.controls.filter { c -> c.status.name == "FAILED" || c.key == com.z7i.mdm.enforce.AppControl.KEY } }}; suspended, hidden: ${listOf("com.example.learn", "com.openai.chatgpt", "com.example.exam").map { Triple(it, dpm.isPackageSuspended(admin, it), dpm.isApplicationHidden(admin, it)) }}; blocked by us: ${Store.get(app).blockedApps}; policy: ${Store.get(app).policy?.version} ${Store.get(app).policy?.classroom?.packages}")
    }

    private fun mode(mdm: Mdm, m: Mode) = until("mode $m") { true.takeIf { mdm.state.value.decision.mode == m } }
    private fun open(name: String) = !dpm.isPackageSuspended(admin, name) && !dpm.isApplicationHidden(admin, name)

    @Before fun setUp() {
        assumeTrue(System.getProperty("mdm.e2e.control") != null)
        FakeKeyStore.install()
        shadowOf(dpm).setDeviceOwner(admin)
        shadowOf(app.getSystemService(android.os.BatteryManager::class.java)).setIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY, 80)
    }

    @Test fun `a tablet joins, learns, sits an exam and comes back to class`() {
        listOf("com.example.learn", "com.openai.chatgpt").forEach(::install)
        val examFile = install("com.example.exam")
        val mdm = Mdm.get(app)
        val store = Store.get(app)

        // Joining
        var problem: String? = "waiting"
        mdm.enroll("WRONGCODE123") { problem = it }
        until("refusal") { problem.takeIf { it != "waiting" } }
        assertFalse(store.isEnrolled)
        // As the setup by cable does it: the code comes first, control a moment later, and nobody touches the tablet
        shadowOf(dpm).setDeviceOwner(null)
        val screen = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra("setup_code", System.getProperty("mdm.e2e.code")!!)).setup()
        repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); Thread.sleep(10) }
        assertFalse("never without control", store.isEnrolled)
        assertNotNull(store.pendingToken)
        shadowOf(dpm).setDeviceOwner(admin)
        until("enrolment") { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)); true.takeIf { store.isEnrolled && screen.get().isFinishing } }
        assertNull("used up", store.pendingToken)
        val service = Robolectric.buildService(MdmWebSocketService::class.java).create().startCommand(0, 0)
        until("connection") { true.takeIf { mdm.state.value.online } }

        // The student types the enrolment number, sees the name and confirms
        val id = store.deviceId!!
        fun ask(number: String, confirm: Boolean): Pair<Pair<String, String>?, String?> {
            var answer: Pair<Pair<String, String>?, String?>? = null
            mdm.student(number, confirm) { s, p -> answer = s to p }
            return until("answer about $number") { answer }
        }
        ask("999999", false).let { assertTrue(it.first == null && it.second!!.contains("not found")) }
        assertEquals("Asha" to "260101", ask(" 260101 ", false).first)
        assertNull("looking is not taking", mdm.state.value.policy?.student)
        assertEquals("Asha" to "260101", ask("260101", true).first)
        until("class policy") { mdm.state.value.policy?.student?.name?.takeIf { it == "Asha" } }
        until("rules applied") { true.takeIf { open("com.example.learn") && !open("com.openai.chatgpt") && !open("com.example.exam") } }
        until("server knows") { true.takeIf { staff("state", "deviceId" to id).let { it.optString("mode") == "CLASSROOM" && it.optString("policy") == "APPLIED" } } }

        // The standard picture stays until the school's own one has really arrived
        until("standard wallpaper") { true.takeIf { mdm.wallpaperFile.length() > 10_000 } }
        staff("wallpaper", "present" to false)
        until("policy with a missing picture") { true.takeIf { mdm.state.value.policy?.classroom?.wallpaper?.endsWith("missing.png") == true && !mdm.state.value.syncing } }
        assertTrue("a missing picture changes nothing", mdm.wallpaperFile.length() > 10_000)
        staff("wallpaper", "present" to true)
        until("the school's own picture") { true.takeIf { mdm.wallpaperFile.length() in 1..500 } }

        // A signed command is carried out once
        staff("command", "deviceId" to id, "type" to "LOCK_SCREEN")
        until("command answered") { true.takeIf { staff("state", "deviceId" to id).optString("lastCommand") == "LOCK_SCREEN SUCCESS" } }

        // A message waits until it was read, also when the app restarts
        staff("message", "deviceId" to id)
        until("message") { true.takeIf { mdm.state.value.message == "Exam in 10 minutes" && store.message != null } }
        mdm.messageRead()
        assertTrue(mdm.state.value.message == null && store.message == null)

        // The student's PIN: asked for by the school's policy, deleted by staff
        assertTrue(mdm.pin.isLocked(mdm.state.value))
        mdm.pin.create("4917", store.policy!!) {}
        until("PIN set") { true.takeIf { !mdm.pin.isLocked(mdm.state.value) } }
        staff("command", "deviceId" to id, "type" to "RESET_STUDENT_PIN")
        until("PIN deleted") { true.takeIf { mdm.pin.isLocked(mdm.state.value) && !mdm.pin.hasPin(store.policy) } }

        // Lock and unlock
        staff("lock", "deviceId" to id); mode(mdm, Mode.LOCKED)
        assertFalse(open("com.example.learn"))
        staff("unlock", "deviceId" to id); mode(mdm, Mode.CLASSROOM)
        assertTrue(open("com.example.learn"))

        // An exam with a file that staff did not check is refused, and the class goes on
        staff("exam", "sha" to "x".repeat(43), "minutes" to -1)
        mode(mdm, Mode.EXAM_READY)
        assertFalse("nothing but the exam is available", open("com.example.learn"))
        var start: ExamStart? = null
        mdm.startExam { start = it }
        assertTrue("wrong file", until("start") { start } is ExamStart.Refused)
        assertEquals(Mode.EXAM_READY, mdm.state.value.decision.mode)
        staff("cancel"); mode(mdm, Mode.CLASSROOM)

        // The right file: the exam begins, survives losing the connection and the app being restarted
        val sha = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(examFile.readBytes()))
        staff("exam", "sha" to sha, "minutes" to -1)
        mode(mdm, Mode.EXAM_READY)
        start = null
        mdm.startExam { start = it }
        until("start") { start }.let { if (it is ExamStart.Refused) fail("refused: " + it.checks.filter { c -> !c.ok }.map { c -> app.getString(c.label) } + mdm.state.value.controls.filter { c -> c.status.name != "APPLIED" }) }
        assertTrue(open("com.example.exam") && !open("com.example.learn") && !open("com.openai.chatgpt"))
        assertTrue(dpm.getScreenCaptureDisabled(admin))
        until("server knows") { true.takeIf { staff("state", "deviceId" to id).optString("mode") == "EXAM" } }
        service.destroy()
        until("offline") { true.takeIf { !mdm.state.value.online } }
        Mdm::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        val restarted = Mdm.get(app)
        restarted.reconcile()
        mode(restarted, Mode.EXAM)
        assertTrue(open("com.example.exam") && !open("com.example.learn"))

        // Only the exam app may finish it; then the class rules return
        assertFalse(restarted.finishFromApp(setOf("com.openai.chatgpt")))
        assertTrue(restarted.finishFromApp(setOf("com.example.exam")))
        mode(restarted, Mode.CLASSROOM)
        assertTrue(open("com.example.learn") && !open("com.example.exam"))
        assertTrue("never for students", dpm.getScreenCaptureDisabled(admin))
        until("events") { true.takeIf { staff("state", "deviceId" to id).optString("events").let { e -> "EXAM_REFUSED" in e && "EXAM_STARTED" in e && "EXAM_COMPLETED" in e } } }

        // Staff codes work offline, guesses are stopped
        val results = mutableListOf<Mdm.CodeResult>()
        repeat(5) { restarted.useCode("maintenance", "0000000$it") { r -> results += r } }
        val code = staff("code", "deviceId" to id).getString("code")
        restarted.useCode("maintenance", code) { results += it }
        until("codes") { true.takeIf { results.size == 6 } }
        assertEquals(List(5) { Mdm.CodeResult.WRONG } + Mdm.CodeResult.WAIT, results)
        store.setCodesBlockedUntil("maintenance", 0)
        restarted.useCode("maintenance", code) { results += it }
        mode(restarted, Mode.MAINTENANCE)
        restarted.endMaintenance(); mode(restarted, Mode.CLASSROOM)
        var again: Mdm.CodeResult? = null
        restarted.useCode("maintenance", code) { again = it }
        assertEquals("a code works only once", Mdm.CodeResult.WRONG, until("second use") { again })
        assertEquals(Mode.CLASSROOM, restarted.state.value.decision.mode)

        // A policy meant for another tablet, or an old one, is not accepted
        assertFalse(store.acceptPolicy(staff("foreignPolicy").getString("envelope")))
        assertEquals("Asha", restarted.state.value.policy!!.student!!.name)
    }
}
