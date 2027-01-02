package com.z7i.mdm.sync

import android.os.BatteryManager
import android.os.PowerManager
import android.widget.Toast
import com.z7i.mdm.R
import java.time.ZoneId
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.z7i.mdm.LauncherActivity
import com.z7i.mdm.core.isPluggedIn
import com.z7i.mdm.core.*
import com.z7i.mdm.core.AppExam.with
import com.z7i.mdm.core.ControlResult.Status
import com.z7i.mdm.enforce.AppControl
import com.z7i.mdm.enforce.Enforcer
import com.z7i.mdm.exam.Check
import com.z7i.mdm.exam.Readiness
import com.z7i.mdm.manager.AppInstallerManager
import com.z7i.mdm.receiver.WatchdogReceiver
import com.z7i.mdm.service.MdmAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** What the screens show. */
data class UiState(
    val enrolled: Boolean,
    val deviceOwner: Boolean,
    val policy: Policy?,
    val decision: Decision,
    val controls: List<ControlResult>,
    val online: Boolean = false,
    val syncing: Boolean = false,
    val lastSyncAt: Long = 0,
    /** Apps being installed (null) or that could not be installed (reason). */
    val installs: Map<String, String?> = emptyMap(),
    /** From staff, until the student has seen it. */
    val message: String? = null,
    /** When the picture on the home screen last changed. */
    val wallpaperAt: Long = 0
)

sealed interface ExamStart {
    data class Started(val exam: Exam) : ExamStart
    data class Refused(val checks: List<Check>) : ExamStart
}

/**
 * The one place that changes the tablet. All work runs on one thread, in order, so two triggers can never
 * apply different rules at the same time.
 */
class Mdm private constructor(private val context: Context) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "mdm-worker") }
    /** Separate, so a slow network never delays the start or end of an exam. */
    private val network = Executors.newSingleThreadExecutor { Thread(it, "mdm-network") }
    /** Separate too: on a bad connection an app takes many minutes, and a lock or the end of an exam must not wait for it. */
    private val downloads = Executors.newSingleThreadExecutor { Thread(it, "mdm-downloads") }
    /** For what a student is waiting for. It must not stand in line behind the download of an app. */
    private val questions = Executors.newSingleThreadExecutor { Thread(it, "mdm-questions") }
    private val main = Handler(Looper.getMainLooper())
    private val store = Store.get(context)
    private val clock = TrustedClock(context)
    val client = ServerClient(context)
    val enforcer = Enforcer(context)
    private val installer = AppInstallerManager(context, client.http.newBuilder().pingInterval(0, java.util.concurrent.TimeUnit.SECONDS).build())
    val pin = PinLock(context, store, clock::now) { event(it) }
    private val syncQueued = AtomicBoolean()
    private val installQueued = AtomicBoolean()

    private val _state = MutableStateFlow(UiState(store.isEnrolled, enforcer.isDeviceOwner, store.policy, decide(), store.controls, lastSyncAt = store.lastSyncAt, message = store.message))
    val state: StateFlow<UiState> = _state

    init {
        context.getSystemService(DisplayManager::class.java).registerDisplayListener(object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {
                if (state.value.decision.mode == Mode.EXAM) event("EXAM_INTERRUPTED", "reason" to "external_display")
            }
            override fun onDisplayRemoved(id: Int) = Unit
            override fun onDisplayChanged(id: Int) = Unit
        }, main)
    }

    fun now() = clock.now()
    private fun decide() = clock.now().let { ModeEngine.decide(store.policy?.with(store.appExam), store.exam, maintenanceUntil(it), it, clock.certain()) }

    private fun boot() = android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0)
    private fun maintenanceUntil(now: Long) = store.maintenance.let { (boot, end) -> if (boot == boot()) now + end - android.os.SystemClock.elapsedRealtime() else 0 }

    fun event(type: String, vararg data: Pair<String, Any?>) = store.addEvent(type, clock.now(), mapOf(*data))

    // ── Applying rules ──────────────────────────────────────────────────────

    /** Makes the tablet match the stored policy. Safe to call at any time and as often as needed. */
    fun reconcile(done: (() -> Unit)? = null) = worker.execute {
        guarded { clock.checkpoint(); applyNow(); remindToCharge(); refreshApps() }
        com.z7i.mdm.ui.Backdrop.refresh(context)
        done?.let { finished -> main.post { finished() } }
    }

    /** When all rules were last put into force and read back. */
    @Volatile private var appliedAt = -CHECK_AGAIN_MS
    private val settle = Runnable {
        if (homeVisible) worker.execute { guarded { clock.checkpoint(); if (isDue()) applyNow(); remindToCharge(); refreshApps() } }
    }
    private fun isDue() = android.os.SystemClock.elapsedRealtime() - appliedAt >= CHECK_AGAIN_MS || decide() != state.value.decision || store.controls.any { it.status == Status.FAILED }

    /**
     * The home screen is in front. Android keeps the rules in force by itself, and checking all of them takes so much work that the
     * closing app would stutter. So it waits until the animation is over, and does it only when something changed or now and then.
     */
    fun onHome() {
        if (decide().mode != state.value.decision.mode) return reconcile()
        main.removeCallbacks(settle)
        main.postDelayed(settle, 1500)
    }

    private fun applyNow(): Decision {
        appliedAt = android.os.SystemClock.elapsedRealtime()
        val before = state.value.decision
        val decision = decide()
        val lost = store.controls.filter { it.status == Status.APPLIED }.map { it.key }.toSet()
        // Never without a picture, also offline
        if (store.isEnrolled && !wallpaperFile.exists()) try { standardWallpaper() } catch (e: Exception) { Log.w(TAG, "Standard wallpaper: ${e.message}") }
        val controls = enforcer.apply(decision, store.policy)
        store.controls = controls
        controls.filter { it.status == Status.FAILED && it.key in lost }.forEach { Log.w(TAG, "Setting no longer active: ${it.key}") }
        _state.update { it.copy(enrolled = store.isEnrolled, deviceOwner = enforcer.isDeviceOwner, policy = store.policy, decision = decision, controls = controls) }
        schedule(decision)
        if (before.mode != decision.mode) onModeChanged(before, decision)
        return decision
    }

    /** True while our home screen is in front, so no other app is being used. */
    @Volatile var homeVisible = false

    /** Deletes the data of apps that staff want fresh or that were updated. Waits until the student is back on the home screen. */
    private fun refreshApps() {
        val p = store.policy ?: return
        val decision = state.value.decision
        val student = p.student?.enrollmentNumber
        val before = store.applied("apps_student")
        val handedOver = student != null && before != null && before != student
        if (!enforcer.isDeviceOwner || decision.mode == Mode.EXAM) return
        // A new student never waits: until then the apps are signed in as the previous one
        if (!handedOver && (!homeVisible || !AppRefresh.allowed(decision, p, clock.now()))) return
        var complete = true
        for (name in p.classroom.packages + p.classroom.schedule?.afterHoursPackages.orEmpty() - context.packageName) {
            val info = try { context.packageManager.getPackageInfo(name, 0) } catch (_: android.content.pm.PackageManager.NameNotFoundException) { continue }
            val clearOnUpdate = p.releases.any { it.packageName == name && it.clearOnUpdate }
            val done = store.applied("refresh_$name")?.split('|')
            val sha = if (clearOnUpdate) installer.installedSha(name) else null
            val facts = AppRefresh.Facts(info.firstInstallTime, info.lastUpdateTime, sha, done?.get(0)?.toLongOrNull() ?: 0, done?.get(1)?.ifEmpty { null }, handedOver)
            val reason = AppRefresh.due(p.refreshes[name], clearOnUpdate, facts)
            if (reason != null) {
                val finished = java.util.concurrent.CountDownLatch(1)
                var ok = false
                enforcer.clearData(name) { ok = it; finished.countDown() }
                if (!finished.await(20, java.util.concurrent.TimeUnit.SECONDS) || !ok) { complete = false; continue }
                event("APP_DATA_CLEARED", "packageName" to name, "reason" to reason.name)
                // Staff see it at once
                sync()
            }
            // Also without a refresh: the version now installed is the one later updates are compared with
            if (reason != null || sha != null && facts.doneSha != sha) store.setApplied("refresh_$name", "${maxOf(facts.doneAt, if (reason == null) 0 else p.refreshes[name] ?: 0)}|${sha ?: facts.doneSha.orEmpty()}")
        }
        if (student != null && complete) store.setApplied("apps_student", student)
    }

    /**
     * A message from staff. It waits on the home screen until the student has read it. In another app, and during an exam, it also
     * appears as a short text at once: nothing may cover the exam or pull the student out of it.
     */
    fun showMessage(text: String) {
        store.message = text
        _state.update { it.copy(message = text) }
        if (homeVisible && state.value.decision.mode != Mode.EXAM) return
        main.post { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
        main.postDelayed({ if (store.message == text) Toast.makeText(context, text, Toast.LENGTH_LONG).show() }, 4000)
    }

    fun messageRead() {
        store.message = null
        _state.update { it.copy(message = null) }
    }

    fun chargeReminder(): ChargeReminder? {
        val battery = context.getSystemService(BatteryManager::class.java)
        return ChargeReminder.of(state.value.policy?.exams.orEmpty(), store.exam.finishedIds, battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), context.isPluggedIn(), clock.now(), ZoneId.systemDefault())
    }

    /**
     * The home screen shows the reminder as long as it applies. A student in another app sees it once as a short message:
     * Android shows no notifications in kiosk mode.
     */
    private fun remindToCharge() {
        if (state.value.decision.mode !in setOf(Mode.CLASSROOM, Mode.AFTER_HOURS)) return
        val reminder = chargeReminder() ?: return
        // Not while the screen is off: nobody would see it
        if (store.applied("charge") == reminder.key || !context.getSystemService(PowerManager::class.java).isInteractive) return
        store.setApplied("charge", reminder.key)
        main.post { Toast.makeText(context, R.string.charge, Toast.LENGTH_LONG).show() }
    }

    private fun onModeChanged(before: Decision, after: Decision) {
        if (before.mode == Mode.EXAM && after.mode != Mode.EXAM) {
            val exam = before.exam
            if (exam != null && exam.id !in store.exam.finishedIds) {
                val timeUp = exam.endsAt <= clock.certain()
                if (timeUp || after.mode != Mode.LOCKED && after.mode != Mode.MAINTENANCE) finish(exam.id, if (timeUp) "time" else "server")
            }
        }
        if (before.mode == Mode.MAINTENANCE) event("MAINTENANCE_ENDED")
        // The screen has to match the new rules at once
        if (after.mode != Mode.EXAM) main.post { insistOnHome(6) }
        sync()
    }

    /** The screen went dark and nobody has swiped since. */
    @Volatile private var covered = false
    /** The app the student opened from the home screen and has not left. */
    @Volatile var openApp: String? = null
    /** The app to go back to after swiping. */
    @Volatile private var interrupted: String? = null

    fun isCovered(state: UiState) = covered && pin.mayCover(state)

    /** The student has swiped. Returns the app that was open; with a PIN the student starts at the home screen. */
    fun uncover(): String? {
        covered = false
        return interrupted.also { interrupted = null }
    }

    /** The screen went dark. The swipe screen is put in front now, so nothing else is visible when it lights up again. */
    fun onScreenOff() {
        pin.lock()
        if (!pin.mayCover(state.value)) return
        if (pin.isLocked(state.value)) interrupted = null else if (!covered) interrupted = openApp
        covered = true
        showHome()
    }

    /** While the kiosk ends or changes, Android refuses to open anything for a moment. Then the manufacturer's home screen would stay. */
    private fun insistOnHome(tries: Int) {
        showHome()
        if (tries > 0) main.postDelayed({ if (com.z7i.mdm.ui.Display.activity == null) insistOnHome(tries - 1) }, 400)
    }

    /** Our own screen has to let go first. If Android ended the kiosk for us, it would throw our home screen away. */
    private fun leaveKiosk() {
        val done = java.util.concurrent.CountDownLatch(1)
        main.post { runCatching { com.z7i.mdm.ui.Display.activity?.stopLockTask() }; done.countDown() }
        done.await(2, java.util.concurrent.TimeUnit.SECONDS)
    }

    fun showHome() = runCatching { context.startActivity(Intent(context, LauncherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    private fun schedule(decision: Decision) {
        val at = decision.nextChangeAt ?: return
        val delay = (at - clock.now()).coerceAtLeast(0) + 250
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(context, 2, Intent(context, WatchdogReceiver::class.java).setAction(WatchdogReceiver.ACTION_MODE), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val fireAt = android.os.SystemClock.elapsedRealtime() + delay
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, fireAt, intent)
        } catch (_: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, fireAt, intent)
        }
    }

    /** An app was installed or changed. During an exam nothing new may become available, even briefly. */
    fun onPackageChanged(packageName: String) = worker.execute {
        guarded { if (enforcer.isDeviceOwner && enforcer.apps.isUnexpected(packageName)) applyNow() }
    }

    // ── Exams ───────────────────────────────────────────────────────────────

    fun examChecks(exam: Exam): List<Check> {
        val fresh = clock.now() - store.lastSyncAt < FRESH_MS
        val release = store.policy?.releases?.firstOrNull { it.packageName == exam.packageName }
        return Readiness.check(exam, Readiness.facts(context, exam, store.controls, release, installer.installedSha(exam.packageName), clock.isConfirmed(), fresh))
    }

    fun loadExamChecks(exam: Exam, done: (List<Check>) -> Unit) = worker.execute { val c = examChecks(exam); main.post { done(c) } }

    /** Turns the exam rules on first and checks them. Only if all of them are active does the exam begin. */
    fun startExam(done: (ExamStart) -> Unit) = worker.execute {
        val exam = decide().exam
        if (exam == null) {
            // Cancelled or over since the button was drawn. The screen must hear about it, or it would wait forever
            guarded { applyNow() }
            main.post { done(ExamStart.Refused(emptyList())) }
            return@execute
        }
        val before = store.exam
        store.exam = before.copy(enteredId = exam.id)
        guarded { applyNow() }
        val checks = examChecks(exam)
        val result = if (state.value.decision.mode == Mode.EXAM && Readiness.mayStart(checks)) {
            event("EXAM_STARTED", "examId" to exam.id)
            ExamStart.Started(exam)
        } else {
            store.exam = before
            _state.update { it.copy(decision = decide()) }
            guarded { applyNow() }
            event("EXAM_REFUSED", "examId" to exam.id, "missing" to checks.count { !it.ok && it.required })
            ExamStart.Refused(checks)
        }
        sync()
        main.post { done(result) }
    }

    /**
     * The exam app says that the student begins a paper. The strict exam rules apply before this returns. They stay even if one
     * of them could not be switched on: keeping a whole class from its exam would be worse, and staff see what is missing.
     */
    fun startFromApp(callingPackages: Set<String>, title: String, minutes: Int): Boolean {
        val answer = worker.submit(java.util.concurrent.Callable {
            val p = store.policy ?: return@Callable false
            val app = p.examApps.firstOrNull { it in callingPackages && it in p.classroom.packages } ?: return@Callable false
            val decision = decide()
            // Opened again after a crash or restart: the same exam goes on
            if (decision.mode == Mode.EXAM) return@Callable decision.exam?.packageName == app
            if (decision.mode != Mode.CLASSROOM && decision.mode != Mode.AFTER_HOURS) return@Callable false
            val exam = AppExam.create("app-" + java.util.UUID.randomUUID(), title, app, minutes, clock.now())
            store.appExam = exam
            store.exam = store.exam.copy(enteredId = exam.id)
            store.examLaunches = emptyList()
            guarded { applyNow() }
            val missing = Readiness.missing(Readiness.facts(context, exam, store.controls, null, null, clock.isConfirmed(), true))
            event("EXAM_STARTED", "examId" to exam.id, "title" to exam.title, "by" to app, "missing" to missing.joinToString(",").take(300))
            state.value.decision.mode == Mode.EXAM
        })
        sync()
        return try { answer.get(15, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { false }
    }

    /** Staff end the exam that is running now. */
    fun endExam(): Boolean {
        val exam = state.value.decision.takeIf { it.mode == Mode.EXAM }?.exam ?: return false
        worker.execute { guarded { finish(exam.id, "staff"); applyNow() } }
        return true
    }

    private fun finish(examId: String, by: String) {
        if (store.appExam?.id == examId) store.appExam = null
        store.exam = store.exam.let { ExamMemory(null, it.finishedIds + examId) }
        event("EXAM_COMPLETED", "examId" to examId, "by" to by)
    }

    /** Called when the exam app says the student has handed in. Returns false if it may not end this exam. */
    fun finishFromApp(callingPackages: Set<String>): Boolean {
        val exam = state.value.decision.takeIf { it.mode == Mode.EXAM }?.exam ?: return false
        if (!exam.appMayFinish || exam.packageName !in callingPackages) return false
        worker.execute { guarded { finish(exam.id, "app"); applyNow() } }
        return true
    }

    // ── Staff codes ─────────────────────────────────────────────────────────

    enum class CodeResult { ACCEPTED, WRONG, WAIT }

    fun useCode(purpose: String, code: String, done: (CodeResult) -> Unit) = worker.execute {
        val now = clock.now()
        val secret = store.recoverySecret
        val number = secret?.let { RecoveryCode.find(it, purpose, code, now) }
        val result = when {
            now < store.codesBlockedUntil(purpose) -> CodeResult.WAIT
            number != null && number > store.lastCode(purpose) -> {
                store.setLastCode(purpose, number)
                store.setFailedCodes(purpose, 0)
                when (purpose) {
                    "exam" -> state.value.decision.exam?.let { finish(it.id, "staff_code") }
                    "pin" -> pin.reset()
                    else -> {
                        store.maintenance = boot() to android.os.SystemClock.elapsedRealtime() + MAINTENANCE_MS
                        event("MAINTENANCE_STARTED")
                        leaveKiosk()
                    }
                }
                guarded { applyNow() }
                CodeResult.ACCEPTED
            }
            else -> {
                val failures = store.failedCodes(purpose) + 1
                store.setFailedCodes(purpose, failures)
                // Eight digits: five tries in 15 minutes are safe, and staff never have to wait longer
                if (failures % 5 == 0) store.setCodesBlockedUntil(purpose, now + 15 * 60_000L)
                event("RECOVERY_CODE_REFUSED", "purpose" to purpose)
                CodeResult.WRONG
            }
        }
        main.post { done(result) }
    }

    fun restartTablet() = worker.execute { if (decide().mode != Mode.EXAM) guarded { enforcer.reboot() } }

    /**
     * Android lets no app switch a tablet off, only open the menu for it. The menu is free for some seconds.
     * [answer] gets false when it did not open by itself and the button has to be held.
     */
    fun openPowerMenu(answer: (Boolean) -> Unit) = worker.execute {
        if (decide().mode == Mode.EXAM) return@execute
        guarded { enforcer.allowPowerMenu(Rules.of(decide(), store.policy)) }
        // Our accessibility service can open it. Only the setup by cable allows switching that on
        val service = android.content.ComponentName(context, MdmAccessibilityService::class.java).flattenToString()
        fun service(on: Boolean) = runCatching {
            android.provider.Settings.Secure.putString(context.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, if (on) service else "")
            android.provider.Settings.Secure.putString(context.contentResolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, if (on) "1" else "0")
        }.isSuccess
        val switchedOn = MdmAccessibilityService.instance == null && service(true)
        fun open(left: Int) {
            val running = MdmAccessibilityService.instance
            if (running == null && switchedOn && left > 0) { main.postDelayed({ open(left - 1) }, 200); return }
            answer(running?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG) == true)
        }
        main.post { open(15) }
        main.postDelayed({ if (switchedOn) service(false); reconcile() }, POWER_MENU_MS)
    }

    fun endMaintenance() = worker.execute { store.maintenance = -1 to 0L; guarded { applyNow() } }

    // ── Server ──────────────────────────────────────────────────────────────

    fun enroll(code: String, done: (String?) -> Unit) = network.execute {
        val problem = try {
            client.enroll(code)
            null
        } catch (e: ServerRefused) {
            store.pendingToken = null
            e.message
        } catch (_: IOException) {
            "" // no connection: try again later
        } catch (e: Exception) {
            Log.e(TAG, "Enrolment failed: ${e.javaClass.simpleName}")
            "Enrolment failed"
        }
        if (problem == null) { enforcer.grantOwnPermissions(); reconcile(); sync() }
        main.post { done(problem) }
    }

    /** [done] gets the student's name and number, or a message; an empty one means that there is no connection. */
    fun student(number: String, confirm: Boolean, done: (Pair<String, String>?, String?) -> Unit) = questions.execute {
        var problem: String? = null
        val student = try {
            client.student(number, confirm)
        } catch (e: ServerRefused) {
            problem = e.message
            null
        } catch (e: Exception) {
            if (e !is IOException) Log.e(TAG, "Asking for a student failed: ${e.javaClass.simpleName}")
            problem = ""
            null
        }
        if (student != null && confirm) {
            // The home screen opens at once; the apps may still be downloading
            runCatching { if (store.acceptPolicy(client.policy())) reconcile() }
            sync()
        }
        main.post { done(student, problem) }
    }

    /** Fetches the policy, applies it, reports the result and handles waiting commands. Several requests become one. */
    fun sync() {
        if (!syncQueued.compareAndSet(false, true)) return
        network.execute {
            syncQueued.set(false)
            if (!store.isEnrolled) return@execute
            _state.update { it.copy(syncing = true) }
            try {
                if (!store.acceptPolicy(client.policy())) event("POLICY_REJECTED")
                store.lastSyncAt = clock.now()
                worker.submit { guarded { applyNow() } }.get()
                // A server that does not understand the report must not keep commands and apps away
                try { state.value.let { s -> s.policy?.let { client.report(it.version, s.decision, s.controls) } } } catch (e: ServerRefused) { if (e.status == 401) throw e; Log.w(TAG, "Report refused: ${e.status}") }
                client.commands().forEach { CommandRunner.get(context).run(it) }
                while (true) {
                    val events = store.nextEvents()
                    if (events.length() == 0) break
                    client.events(events)
                    store.dropEvents(events.length())
                }
                _state.update { it.copy(lastSyncAt = store.lastSyncAt) }
                // A picture that cannot be fetched must not keep the apps away
                try { wallpaper() } catch (e: Exception) { Log.w(TAG, "Wallpaper not fetched: ${e.message ?: e.javaClass.simpleName}") }
                worker.execute { guarded { refreshApps() } }
                installSoon()
            } catch (e: IOException) {
                Log.i(TAG, "Sync postponed: no connection")
            } catch (e: ServerRefused) {
                Log.w(TAG, "Sync refused: ${e.status} ${e.code}")
            } catch (e: Exception) {
                Log.e(TAG, "Sync failed: ${e.javaClass.simpleName}")
            } finally {
                _state.update { it.copy(syncing = false) }
            }
        }
    }

    private val syncAgain = Runnable { sync() }
    private var noDownloadAt = -CHECK_AGAIN_MS

    /** After every fetched policy. Several requests become one. */
    private fun installSoon() {
        if (!installQueued.compareAndSet(false, true)) return
        downloads.execute {
            installQueued.set(false)
            try { install() } catch (e: Exception) { Log.e(TAG, "Installing failed: ${e.javaClass.simpleName}") }
            worker.execute { guarded { refreshApps() } }
        }
    }

    private fun install() {
        // What is installed by now, or no longer wanted, is not a problem any more
        val open = store.policy?.releases.orEmpty().filter { installer.installedSha(it.packageName) != it.sha256 }.map { it.packageName }.toSet()
        _state.update { it.copy(installs = it.installs.filterKeys(open::contains)) }
        if (!enforcer.isDeviceOwner) return
        installer.keepOnly(store.policy?.releases.orEmpty())
        for (r in store.policy?.releases.orEmpty().sortedBy { it.packageName == context.packageName }) {
            // Nothing changes during an exam
            if (decide().mode == Mode.EXAM) return
            // A version for testing by cable would otherwise replace itself with the one for students
            if (com.z7i.mdm.BuildConfig.DEBUG && r.packageName == context.packageName) continue
            if (!installer.needsInstall(r)) continue
            _state.update { it.copy(installs = it.installs + (r.packageName to null)) }
            // The rules can change while it downloads
            val problem = installer.install(r) { decide().mode != Mode.EXAM && r in store.policy?.releases.orEmpty() }
            if (problem == AppInstallerManager.POSTPONED) { _state.update { it.copy(installs = it.installs - r.packageName) }; return }
            if (problem == AppInstallerManager.NO_DOWNLOAD) {
                // Not only at the next regular check in a quarter of an hour. Staff hear about it once in a while, not every minute
                main.removeCallbacks(syncAgain)
                main.postDelayed(syncAgain, AppInstallerManager.SOON_MS + 5_000)
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - noDownloadAt < CHECK_AGAIN_MS) { _state.update { it.copy(installs = it.installs + (r.packageName to problem)) }; continue }
                noDownloadAt = now
            }
            problem?.let { installFailed(r.packageName, it) }
        }
    }

    fun onInstallResult(packageName: String, sha: String, ok: Boolean, reason: String) = worker.execute {
        if (ok) {
            installer.succeeded(packageName)
            _state.update { it.copy(installs = it.installs - packageName) }
            guarded { applyNow() }
        } else {
            installer.failed(packageName, sha)
            installFailed(packageName, reason)
        }
    }

    private fun installFailed(packageName: String, reason: String) {
        event("INSTALL_FAILED", "packageName" to packageName, "reason" to reason)
        _state.update { it.copy(installs = it.installs + (packageName to reason)) }
    }

    val wallpaperFile = File(context.filesDir, "wallpaper")

    /** The picture that comes with the app. */
    private fun standardWallpaper() = context.resources.openRawResource(R.raw.wallpaper).use { saveWallpaper(it.readBytes()) }

    /** In one step, so that the home screen never reads half a picture. */
    private fun saveWallpaper(picture: ByteArray) {
        val half = File(context.filesDir, "wallpaper.new")
        half.writeBytes(picture)
        Files.move(half.toPath(), wallpaperFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        _state.update { it.copy(wallpaperAt = wallpaperFile.lastModified()) }
    }

    /** The school's choice replaces the picture that is there only once it has arrived. Until then every sync tries again. */
    private fun wallpaper() {
        val url = store.policy?.classroom?.wallpaper
        if (url == store.applied("wallpaper") && wallpaperFile.exists()) return
        if (url == null) standardWallpaper() else {
            val picture = client.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("answer ${r.code}")
                r.body!!.source().let { it.request(MAX_IMAGE + 1); it.buffer.readByteArray() }
            }
            if (picture.size > MAX_IMAGE) throw IOException("too large")
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(picture, 0, picture.size, size)
            if (size.outWidth <= 0) throw IOException("not a picture")
            saveWallpaper(picture)
        }
        store.setApplied("wallpaper", url)
    }

    fun setOnline(online: Boolean) = _state.update { it.copy(online = online) }

    private fun guarded(work: () -> Unit) = try { work() } catch (e: Exception) { Log.e(TAG, "Applying rules failed", e) }

    companion object {
        private const val POWER_MENU_MS = 15_000L
        private const val CHECK_AGAIN_MS = 15 * 60_000L
        private const val TAG = "Mdm"
        private const val FRESH_MS = 24 * 3_600_000L
        const val MAINTENANCE_MS = 15 * 60_000L
        private const val MAX_IMAGE = 5_000_000L

        @Volatile private var instance: Mdm? = null
        fun get(context: Context): Mdm = instance ?: synchronized(this) { instance ?: Mdm(context.applicationContext).also { instance = it } }
    }
}
