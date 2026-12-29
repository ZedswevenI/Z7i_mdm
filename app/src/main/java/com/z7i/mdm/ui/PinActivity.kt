package com.z7i.mdm.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.format.DateFormat
import android.view.View
import android.view.WindowManager
import android.widget.Button
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.z7i.mdm.R
import com.z7i.mdm.core.Policy
import com.z7i.mdm.databinding.ActivityPinBinding
import com.z7i.mdm.sync.Mdm
import com.z7i.mdm.sync.PinLock
import kotlinx.coroutines.launch
import java.util.Date

/** Asks for the student's PIN, or lets a new student choose one. There is no way past it except the PIN or staff. */
class PinActivity : AppCompatActivity() {
    private lateinit var views: ActivityPinBinding
    private lateinit var mdm: Mdm
    private val handler = Handler(Looper.getMainLooper())
    private var typed = ""
    /** The first of the two entries while choosing. */
    private var chosen: String? = null
    private var busy = false
    private val keys get() = listOf(views.row1, views.row2, views.row3, views.row4).flatMap { it.children.toList() }.filterIsInstance<Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Neither a screenshot nor a shared screen shows which keys are pressed
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        mdm = Mdm.get(this)
        views = ActivityPinBinding.inflate(layoutInflater)
        setContentView(views.root)
        // On a low screen the keys need the room
        views.institute.root.isVisible = resources.configuration.screenHeightDp >= 700
        onBackPressedDispatcher.addCallback(this) { if (typed.isNotEmpty()) erase() else if (chosen != null) startAgain(null) }
        for (key in keys) if (key.id != R.id.ok && key.id != R.id.erase) key.setOnClickListener { type((it as Button).text.toString()) }
        views.erase.setOnClickListener { erase() }
        views.ok.setOnClickListener { submit() }
        views.forgot.setOnClickListener { askStaffCode("pin", R.string.pin_reset_title) { startAgain(null) } }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { mdm.state.collect { if (mdm.pin.isLocked(it)) show() else finish() } } }
    }

    override fun onResume() {
        super.onResume()
        // After a restart this can be the first screen. Without the kiosk, the list of recent apps would lead past it
        val kiosk = getSystemService(android.app.admin.DevicePolicyManager::class.java).isLockTaskPermitted(packageName)
        if (kiosk && getSystemService(android.app.ActivityManager::class.java).lockTaskModeState == android.app.ActivityManager.LOCK_TASK_MODE_NONE) runCatching { startLockTask() }
        startAgain(null)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        // Something came in front of the PIN screen. Bring it back
        if (!isFinishing && !isChangingConfigurations && mdm.pin.isLocked(mdm.state.value) && getSystemService(PowerManager::class.java).isInteractive) mdm.showPin()
    }

    private val policy: Policy? get() = mdm.state.value.policy
    private val choosing get() = !mdm.pin.hasPin(policy)

    private fun show() {
        val p = policy ?: return
        views.clock.text = DateFormat.getTimeFormat(this).format(Date(mdm.now()))
        views.name.text = p.student?.name
        val wait = mdm.pin.waitUntil() - mdm.now()
        val blocked = wait > 0 && !choosing
        views.help.text = when {
            blocked -> resources.getString(R.string.pin_wait, wait / 60_000, wait / 1000 % 60)
            !choosing -> getString(R.string.pin_enter)
            chosen == null -> getString(R.string.pin_choose)
            else -> getString(R.string.pin_repeat)
        }
        views.dots.text = "●".repeat(typed.length) + "○".repeat((PinLock.MIN - typed.length).coerceAtLeast(0))
        views.dots.contentDescription = getString(R.string.pin_typed, typed.length)
        views.forgot.isInvisible = choosing
        keys.forEach { it.isEnabled = !blocked && !busy }
        views.ok.isEnabled = !blocked && !busy && typed.length >= PinLock.MIN
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed(::show, if (blocked) 1000 else 20_000)
    }

    private fun type(digit: String) {
        if (typed.length < PinLock.MAX) typed += digit
        views.problem.isInvisible = true
        show()
    }

    private fun erase() { typed = typed.dropLast(1); show() }

    private fun startAgain(problem: Int?) {
        typed = ""
        chosen = null
        busy = false
        problem?.let(views.problem::setText)
        views.problem.isInvisible = problem == null
        show()
    }

    private fun submit() {
        val p = policy ?: return
        val pin = typed
        if (busy || pin.length < PinLock.MIN) return
        if (choosing) {
            if (chosen == null) {
                if (mdm.pin.isTooSimple(pin, p)) return startAgain(R.string.pin_simple)
                chosen = pin
                typed = ""
                return show()
            }
            if (chosen != pin) return startAgain(R.string.pin_different)
            busy = true
            show()
            mdm.pin.create(pin, p) { runOnUiThread(::finish) }
        } else {
            busy = true
            show()
            mdm.pin.check(pin, p) { result -> runOnUiThread { if (result == PinLock.Result.OK) finish() else startAgain(if (result == PinLock.Result.WRONG) R.string.pin_wrong else null) } }
        }
    }
}
