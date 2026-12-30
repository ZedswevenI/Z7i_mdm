package com.z7i.mdm.ui

import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.WindowManager
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import com.z7i.mdm.R
import com.z7i.mdm.core.Policy
import com.z7i.mdm.databinding.ActivityPinBinding
import com.z7i.mdm.sync.Mdm
import com.z7i.mdm.sync.PinLock
import java.util.Date

/**
 * Asks for the student's PIN, or lets a new student choose one. It lies over the home screen instead of being a window of its
 * own: pressing Home quickly would close and open such a window until Android shows neither of them.
 */
class PinScreen(private val activity: AppCompatActivity, private val views: ActivityPinBinding, private val mdm: Mdm, private val passed: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var typed = ""
    /** The first of the two entries while choosing. */
    private var chosen: String? = null
    private var busy = false
    private val keys get() = listOf(views.row1, views.row2, views.row3, views.row4).flatMap { it.children.toList() }.filterIsInstance<Button>()

    val isShown get() = views.root.isVisible

    init {
        // On a low screen the keys need the room
        views.institute.root.isVisible = activity.resources.configuration.screenHeightDp >= 700
        // Nothing underneath can be touched
        views.root.isClickable = true
        for (key in keys) if (key.id != R.id.ok && key.id != R.id.erase) key.setOnClickListener { type((it as Button).text.toString()) }
        views.erase.setOnClickListener { erase() }
        views.ok.setOnClickListener { submit() }
        views.forgot.setOnClickListener { activity.askStaffCode("pin", R.string.pin_reset_title) { startAgain(null) } }
    }

    /** Neither a screenshot nor a shared screen shows which keys are pressed. */
    fun open() {
        if (isShown) return show()
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        views.root.isVisible = true
        startAgain(null)
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        if (!isShown) return
        views.root.isVisible = false
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    fun pause() = handler.removeCallbacksAndMessages(null)

    fun back() { if (typed.isNotEmpty()) erase() else if (chosen != null) startAgain(null) }

    private val policy: Policy? get() = mdm.state.value.policy
    private val choosing get() = !mdm.pin.hasPin(policy)

    private fun show() {
        val p = policy ?: return
        views.pinClock.text = DateFormat.getTimeFormat(activity).format(Date(mdm.now()))
        views.name.text = p.student?.name
        views.number.text = p.student?.let { activity.getString(R.string.enrollment_number, it.enrollmentNumber) }
        val wait = mdm.pin.waitUntil() - mdm.now()
        val blocked = wait > 0 && !choosing
        views.help.text = when {
            blocked -> activity.getString(R.string.pin_wait, wait / 60_000, wait / 1000 % 60)
            !choosing -> activity.getString(R.string.pin_enter)
            chosen == null -> activity.getString(R.string.pin_choose)
            else -> activity.getString(R.string.pin_repeat)
        }
        views.dots.text = "●".repeat(typed.length) + "○".repeat((PinLock.MIN - typed.length).coerceAtLeast(0))
        views.dots.contentDescription = activity.getString(R.string.pin_typed, typed.length)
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
            mdm.pin.create(pin, p) { activity.runOnUiThread(passed) }
        } else {
            busy = true
            show()
            mdm.pin.check(pin, p) { result -> activity.runOnUiThread { if (result == PinLock.Result.OK) passed() else startAgain(if (result == PinLock.Result.WRONG) R.string.pin_wrong else null) } }
        }
    }
}
