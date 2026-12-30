package com.z7i.mdm

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import com.z7i.mdm.adapter.AppAdapter
import com.z7i.mdm.adapter.LauncherApp
import com.z7i.mdm.core.isPluggedIn
import com.z7i.mdm.core.Exam
import com.z7i.mdm.core.Mode
import com.z7i.mdm.core.Rules
import com.z7i.mdm.core.Store
import com.z7i.mdm.databinding.ActivityLauncherBinding
import com.z7i.mdm.exam.Check
import com.z7i.mdm.exam.Readiness
import com.z7i.mdm.sync.ExamStart
import com.z7i.mdm.sync.Mdm
import com.z7i.mdm.sync.UiState
import com.z7i.mdm.ui.DisplayActivity
import com.z7i.mdm.ui.PinScreen
import com.z7i.mdm.ui.SwipeScreen
import com.z7i.mdm.ui.TabletActivity
import com.z7i.mdm.ui.WifiConnectActivity
import com.z7i.mdm.ui.addRow
import com.z7i.mdm.ui.askStaffCode
import com.z7i.mdm.ui.askStudent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.Locale

/** The home screen. It shows what the rules allow; the rules themselves are enforced by Android, not by this screen. */
class LauncherActivity : AppCompatActivity() {
    private lateinit var views: ActivityLauncherBinding
    private lateinit var mdm: Mdm
    private lateinit var pinScreen: PinScreen
    private lateinit var swipeScreen: SwipeScreen
    private val adapter = AppAdapter(::open)
    /** The exam whose readiness screen the student opened before it became compulsory. */
    private var preparing: String? = null
    private var starting = false
    /** The exam whose checks are on the screen now. */
    private var checkedExam: String? = null
    private val store by lazy { Store.get(this) }

    private val ticker = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = showTime()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mdm = Mdm.get(this)
        views = ActivityLauncherBinding.inflate(layoutInflater)
        setContentView(views.root)
        // The wallpaper reaches behind the system's buttons; the institute's name stays above them
        WindowCompat.setDecorFitsSystemWindows(window, false)
        for (mark in listOf(views.mark.root, views.pin.institute.root, views.swipe.swipeMark.root)) ViewCompat.setOnApplyWindowInsetsListener(mark) { v, insets ->
            v.translationY = -insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom.toFloat()
            insets
        }
        preparing = savedInstanceState?.getString("preparing")
        pinScreen = PinScreen(this, views.pin, mdm) { mdm.onHome(); show(mdm.state.value) }
        swipeScreen = SwipeScreen(views.swipe) {
            val app = mdm.uncover()
            show(mdm.state.value)
            // What was behind it comes forward
            val next = if (pinScreen.isShown) views.pin.root else views.content
            next.alpha = 0f
            next.animate().alpha(1f).setDuration(220)
            if (app != null && app in Rules.of(mdm.state.value.decision, mdm.state.value.policy).allowed) start(app)
        }
        // This is the home screen: there is nothing to go back to
        onBackPressedDispatcher.addCallback(this) { if (swipeScreen.isShown) Unit else if (pinScreen.isShown) pinScreen.back() else if (preparing != null) { preparing = null; show(mdm.state.value) } }

        views.apps.layoutManager = GridLayoutManager(this, 4)
        views.apps.adapter = adapter
        views.apps.addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ ->
            val columns = ((r - l - v.paddingLeft - v.paddingRight) / resources.getDimensionPixelSize(R.dimen.column)).coerceIn(3, 8)
            (views.apps.layoutManager as GridLayoutManager).let { if (it.spanCount != columns) v.post { it.spanCount = columns } }
        }
        views.wifi.setOnClickListener { startActivity(Intent(this, WifiConnectActivity::class.java)) }
        views.display.setOnClickListener { startActivity(Intent(this, DisplayActivity::class.java)) }
        views.tablet.setOnClickListener { startActivity(Intent(this, TabletActivity::class.java)) }
        views.examOpen.setOnClickListener { preparing = mdm.state.value.decision.exam?.id; show(mdm.state.value) }

        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.RESUMED) { mdm.state.collect(::show) } }
    }

    override fun onDestroy() {
        message?.dismiss()
        super.onDestroy()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("preparing", preparing)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        mdm.homeVisible = true
        mdm.openApp = null
        registerReceiver(ticker, IntentFilter(Intent.ACTION_TIME_TICK).apply { addAction(Intent.ACTION_BATTERY_CHANGED) })
        showTime()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
        showNetwork()
        // Every time: pressing Home during enrolment must lead back to it
        if (!mdm.state.value.enrolled) startActivity(Intent(this, MainActivity::class.java))
        mdm.onHome()
        // The kiosk first, so that the PIN screen opens inside it
        matchKiosk()
        askForPin(mdm.state.value)
        views.root.post(::matchKiosk)
        returnToExam()
    }

    /** Lifecycle calls itself resumed only after onResume, which is too late here. */
    private var resumed = false

    override fun onStop() {
        super.onStop()
        // Something came in front of the PIN. Bring it back
        if (!isFinishing && !isChangingConfigurations && pinScreen.isShown && getSystemService(android.os.PowerManager::class.java).isInteractive) mdm.showHome()
    }

    override fun onPause() {
        resumed = false
        pinScreen.pause()
        mdm.homeVisible = false
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        unregisterReceiver(ticker)
        super.onPause()
    }

    private fun matchKiosk() {
        if (isFinishing || !resumed) return
        val wanted = getSystemService(DevicePolicyManager::class.java).isLockTaskPermitted(packageName)
        val active = getSystemService(ActivityManager::class.java).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
        try {
            if (wanted && !active) startLockTask() else if (!wanted && active) stopLockTask()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Kiosk not changed yet: not in the foreground")
        }
    }

    // ── What is on the screen ───────────────────────────────────────────────

    /** First the swipe screen, then the PIN. Nothing else can be used until both are passed. */
    private fun askForPin(state: UiState): Boolean {
        val covered = mdm.isCovered(state)
        val locked = covered || mdm.pin.isLocked(state)
        // Covered is not enough: a USB keyboard or a screen reader would still reach what is underneath
        views.content.visibility = if (locked) android.view.View.INVISIBLE else android.view.View.VISIBLE
        if (locked && !covered) pinScreen.open() else pinScreen.close()
        if (covered) { showWallpaper(); showTime(); swipeScreen.show(state.policy?.student, mdm.now()) } else swipeScreen.close()
        return locked
    }

    private var message: androidx.appcompat.app.AlertDialog? = null

    /** Only after the PIN, and not over an exam. */
    private fun showMessage(state: UiState) {
        if (message?.isShowing == true) return
        val text = state.message ?: return
        if (state.decision.mode == Mode.EXAM) return
        message = com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setTitle(R.string.message_title).setMessage(text).setCancelable(false)
            .setPositiveButton(R.string.message_ok) { _, _ -> mdm.messageRead() }.show()
    }

    private fun show(state: UiState) {
        if (askForPin(state)) { message?.dismiss(); return }
        showMessage(state)
        val student = state.policy?.student
        views.student.text = student?.name
        views.number.text = student?.enrollmentNumber
        showTime()
        val exam = state.decision.exam
        if (preparing != null && preparing != exam?.id) preparing = null
        views.root.post(::matchKiosk)

        val mode = state.decision.mode
        val full = mode in setOf(Mode.LOCKED, Mode.MAINTENANCE, Mode.EXAM, Mode.EXAM_READY, Mode.UNASSIGNED) || preparing != null || (state.enrolled && state.policy != null && state.policy.student == null && state.policy.classroom.packages.isEmpty())
        if (!full || mode == Mode.LOCKED || mode == Mode.MAINTENANCE || mode == Mode.EXAM) checkedExam = null
        views.home.isVisible = !full
        views.stage.isVisible = full
        // Nothing may lead away from an exam, except joining a network
        views.tablet.isVisible = mode != Mode.EXAM
        when {
            mode == Mode.LOCKED -> stage(R.drawable.ic_lock, getString(R.string.locked_title), state.policy?.lockMessage?.ifBlank { null } ?: getString(R.string.locked_body), quiet = R.string.staff_access to { askStaffCode("maintenance", R.string.staff_access) })
            mode == Mode.MAINTENANCE -> stage(
                R.drawable.ic_tools, getString(R.string.maintenance_title), getString(R.string.maintenance_body, time(state.decision.nextChangeAt ?: 0)),
                main = R.string.maintenance_end to { mdm.endMaintenance() }, quiet = R.string.maintenance_settings to { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            )
            mode == Mode.EXAM && exam != null -> stage(
                R.drawable.ic_exam, getString(R.string.exam_running_title, exam.title), getString(R.string.exam_running_body, time(exam.endsAt)),
                main = R.string.exam_return to { openExam(exam) }, quiet = R.string.exam_end_staff to { askStaffCode("exam", R.string.exam_end_staff) }
            )
            full && exam != null && mode != Mode.UNASSIGNED -> showReadiness(exam, mode == Mode.EXAM_READY)
            full -> stage(R.drawable.ic_tablet, getString(R.string.unassigned_title), getString(R.string.unassigned_body), main = R.string.student_enter to { askStudent() }, quiet = R.string.staff_access to { askStaffCode("maintenance", R.string.staff_access) })
            else -> showHome(state)
        }
    }

    private fun showHome(state: UiState) {
        val exam = state.decision.exam
        views.examBanner.isVisible = exam != null
        if (exam != null) {
            views.examTitle.text = exam.title
            views.examTime.text = getString(R.string.exam_time, time(exam.startsAt), time(exam.endsAt))
        }
        showWallpaper()
        val allowed = Rules.of(state.decision, state.policy).allowed
        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) { (allowed - mdm.enforcer.apps.browsers()).mapNotNull(::load).sortedBy { it.label.lowercase(Locale.getDefault()) } }
            adapter.submitList(apps)
            views.empty.isVisible = apps.isEmpty()
            val loading = state.policy == null || state.installs.any { it.value == null } || state.syncing
            views.emptyTitle.setText(if (loading) R.string.empty_loading_title else R.string.empty_title)
            views.emptyBody.setText(if (!state.online) R.string.offline_help else if (loading) R.string.empty_loading_body else R.string.empty_body)
        }
    }

    private fun stage(icon: Int, title: String, body: String, main: Pair<Int, () -> Unit>? = null, quiet: Pair<Int, () -> Unit>? = null, checks: List<Check> = emptyList()) {
        views.stageIcon.setImageResource(icon)
        views.stageIcon.imageTintList = ColorStateList.valueOf(getColor(R.color.accent))
        views.stageTitle.text = title
        views.stageBody.text = body
        for ((button, action) in listOf(views.stageMain to main, views.stageQuiet to quiet)) {
            button.isVisible = action != null
            action?.let { (text, run) -> button.setText(text); button.setOnClickListener { run() } }
        }
        views.stageMain.isEnabled = !starting
        views.checks.isVisible = checks.isNotEmpty()
        views.checks.removeAllViews()
        for (c in checks) {
            val (image, tint) = if (c.ok) R.drawable.ic_check to R.color.good else R.drawable.ic_alert to if (c.required) R.color.bad else R.color.warn
            views.checks.addRow(image, tint, getString(c.label), if (c.ok) null else getString(c.help))
        }
    }

    // ── Exams ───────────────────────────────────────────────────────────────

    private fun showReadiness(exam: Exam, compulsory: Boolean) {
        if (starting) return
        if (checkedExam != exam.id) {
            // The checks can take a moment. Say so, instead of showing an empty screen
            stage(R.drawable.ic_exam, exam.title, getString(R.string.exam_checking), quiet = if (compulsory) R.string.exam_end_staff to { askStaffCode("exam", R.string.exam_end_staff) } else null)
        }
        mdm.loadExamChecks(exam) { checks -> if (!isDestroyed && !starting && mdm.state.value.decision.mode != Mode.EXAM) showChecks(exam, compulsory, checks) }
    }

    private fun showChecks(exam: Exam, compulsory: Boolean, checks: List<Check>) {
        checkedExam = exam.id
        val ready = Readiness.mayStart(checks)
        val open = mdm.now() >= exam.startsAt
        val body = if (!ready) getString(R.string.exam_problem) else if (open) getString(R.string.exam_ready_body, time(exam.startsAt), time(exam.endsAt)) else getString(R.string.exam_wait_body, time(exam.startsAt))
        stage(
            R.drawable.ic_exam, exam.title, body, checks = checks,
            main = if (ready) R.string.exam_start to { begin() } else R.string.exam_recheck to { mdm.sync(); mdm.reconcile { show(mdm.state.value) } },
            quiet = if (compulsory) R.string.exam_end_staff to { askStaffCode("exam", R.string.exam_end_staff) } else R.string.exam_later to { preparing = null; show(mdm.state.value) }
        )
    }

    private fun begin() {
        if (starting) return
        starting = true
        views.stageMain.isEnabled = false
        views.stageMain.setText(R.string.exam_starting)
        clearClipboard()
        mdm.startExam { result ->
            starting = false
            preparing = null
            when (result) {
                is ExamStart.Started -> { store.examLaunches = emptyList(); openExam(result.exam) }
                is ExamStart.Refused -> mdm.state.value.decision.exam?.let { preparing = it.id; showChecks(it, mdm.state.value.decision.mode == Mode.EXAM_READY, result.checks) } ?: show(mdm.state.value)
            }
        }
    }

    private fun openExam(exam: Exam) {
        store.examLaunches += mdm.now()
        start(exam.packageName)
    }

    /** If the exam app crashed or was left, go straight back. After three times in five minutes the student decides, so it cannot loop. */
    private fun returnToExam() {
        val decision = mdm.state.value.decision
        val exam = decision.exam ?: return
        if (decision.mode != Mode.EXAM || starting) return
        mdm.event("EXAM_INTERRUPTED", "reason" to "left_exam_app", "examId" to exam.id)
        if (store.examLaunches.count { mdm.now() - it in 0..300_000 } < 3) views.root.postDelayed({ if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) openExam(exam) }, 600)
    }

    /** Notes copied before the exam must not be pasted into it. Android only allows this to the app on the screen. */
    private fun clearClipboard() {
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        if (Build.VERSION.SDK_INT >= 28) runCatching { clipboard.clearPrimaryClip() }
    }

    // ── Apps ────────────────────────────────────────────────────────────────

    private fun load(name: String): LauncherApp? = try {
        val info = packageManager.getPackageInfo(name, 0)
        val app = info.applicationInfo
        if (app == null || packageManager.getLaunchIntentForPackage(name) == null) null
        else LauncherApp(name, app.loadLabel(packageManager).toString(), app.loadIcon(packageManager), info.lastUpdateTime)
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        null
    }

    private fun open(app: LauncherApp, icon: android.view.View) = start(app.packageName, icon)

    private fun start(name: String, from: android.view.View? = null) {
        val intent = packageManager.getLaunchIntentForPackage(name)
        val options = if (Build.VERSION.SDK_INT >= 28 && getSystemService(DevicePolicyManager::class.java).isLockTaskPermitted(name)) (from?.let { ActivityOptions.makeScaleUpAnimation(it, 0, 0, it.width, it.height) } ?: ActivityOptions.makeBasic()).setLockTaskEnabled(true).toBundle() else null
        try {
            startActivity(requireNotNull(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
            mdm.openApp = name
            // In an exam the screen never goes dark by itself
            runCatching { mdm.enforcer.setScreenTimeout(if (mdm.state.value.decision.mode == Mode.EXAM) Int.MAX_VALUE else com.z7i.mdm.ui.Display.APP_TIMEOUT_MS) }
        } catch (e: Exception) {
            Log.w(TAG, "$name did not open: ${e.javaClass.simpleName}")
            Toast.makeText(this, R.string.app_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    // ── Small things ────────────────────────────────────────────────────────

    private fun time(at: Long): String = DateFormat.getTimeFormat(this).format(Date(at))

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) { runOnUiThread(::showNetwork) }
        // Android may still name the lost network for a moment
        override fun onLost(n: Network) { views.root.post(::showNetwork); views.root.postDelayed(::showNetwork, 1000) }
    }

    /** The internet as Android sees it. Whether the school's server answers is another matter, shown under "This tablet". */
    private fun showNetwork() {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val c = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        val problem = if (c == null) R.string.offline else if (!c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) R.string.no_internet else null
        views.connection.text = problem?.let(::getString)
        // The symbol says it when all is well, and a phone has no room for more
        views.connection.isVisible = problem != null && resources.getBoolean(R.bool.wide)
        views.wifi.contentDescription = getString(R.string.wifi_spoken, getString(problem ?: R.string.online))
        val mobile = c?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true && !c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        views.wifi.setImageResource(if (c == null) R.drawable.ic_offline else if (mobile) R.drawable.ic_mobile else R.drawable.ic_wifi)
        val color = getColor(if (c == null) R.color.bad else if (problem != null) R.color.warn else R.color.good)
        views.wifi.imageTintList = ColorStateList.valueOf(color)
        views.connection.setTextColor(color)
    }

    private fun showTime() {
        val now = Date(mdm.now())
        views.clock.text = DateFormat.getTimeFormat(this).format(now)
        views.date.text = DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM"), now)
        if (swipeScreen.isShown) swipeScreen.show(mdm.state.value.policy?.student, mdm.now())
        val level = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        views.charge.isVisible = mdm.chargeReminder() != null
        val charging = isPluggedIn()
        views.battery.text = getString(R.string.battery, level)
        // Shape and colour, because not everybody sees red and green
        val color = getColor(if (charging) R.color.good else if (level <= 20) R.color.bad else if (views.wallpaper.isVisible) R.color.ink else R.color.ink_soft)
        views.battery.setTextColor(color)
        views.battery.setCompoundDrawablesRelativeWithIntrinsicBounds(if (charging) R.drawable.ic_charging else R.drawable.ic_battery, 0, 0, 0)
        views.battery.compoundDrawableTintList = ColorStateList.valueOf(color)
        views.battery.contentDescription = getString(if (charging) R.string.battery_charging else R.string.battery_spoken, level)
    }

    private var wallpaperAt = -1L

    private fun showWallpaper() {
        val file = mdm.wallpaperFile
        val changed = file.lastModified()
        if (changed == wallpaperAt) return
        wallpaperAt = changed
        lifecycleScope.launch {
            val image = withContext(Dispatchers.IO) {
                if (changed == 0L) return@withContext null
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, size)
                val screen = resources.displayMetrics
                val sample = minOf(size.outWidth / screen.widthPixels, size.outHeight / screen.heightPixels).coerceAtLeast(1)
                BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(sample) })
            }
            views.wallpaper.setImageBitmap(image)
            views.wallpaper.isVisible = image != null
            views.swipe.swipeWallpaper.setImageBitmap(image)
            views.swipe.swipeWallpaper.isVisible = image != null
            views.swipe.swipeShade.isVisible = image != null
            views.wallpaperScrim.isVisible = image != null
            // Soft grey is hard to read on a picture
            views.date.setTextColor(getColor(if (image != null) R.color.ink else R.color.ink_soft))
            showTime()
        }
    }

    private companion object { const val TAG = "Home" }
}
