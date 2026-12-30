package com.z7i.mdm.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.text.format.DateFormat
import android.view.MotionEvent
import android.widget.TextView
import androidx.core.view.children
import android.view.animation.PathInterpolator
import androidx.core.view.isVisible
import com.z7i.mdm.R
import com.z7i.mdm.core.Student
import com.z7i.mdm.databinding.SwipeBinding
import java.util.Date
import java.util.Locale
import kotlin.math.hypot

/**
 * The first thing on the screen when it is switched on: the time and whose tablet it is. It replaces the manufacturer's swipe
 * screen, whose widgets and shortcuts cannot all be removed. It protects nothing; that is what the PIN behind it is for.
 */
@SuppressLint("ClickableViewAccessibility")
class SwipeScreen(private val views: SwipeBinding, private val swiped: () -> Unit) {
    private val distance = views.root.resources.displayMetrics.density * 96
    private var fromX = 0f
    private var fromY = 0f
    private var leaving = false

    val isShown get() = views.root.isVisible

    init {
        // The background is dark in both appearances
        views.swipeMark.root.children.forEach { (it as TextView).setTextColor(Color.WHITE) }
        views.swipeMark.root.alpha = 0.18f
        // Touching is handled below. This is for screen readers and keyboards, which cannot swipe
        views.root.setOnClickListener { leave() }
        views.root.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { fromX = e.rawX; fromY = e.rawY }
                // It follows the finger
                MotionEvent.ACTION_MOVE -> if (!leaving) views.root.translationY = (e.rawY - fromY).coerceAtMost(0f)
                // In any direction, as on other tablets
                MotionEvent.ACTION_UP -> if (hypot(e.rawX - fromX, e.rawY - fromY) >= distance) leave() else settle()
                MotionEvent.ACTION_CANCEL -> settle()
            }
            true
        }
    }

    private fun settle() { if (!leaving) views.root.animate().translationY(0f).setInterpolator(SMOOTH).setDuration(320) }

    private fun leave() {
        if (leaving || !isShown) return
        leaving = true
        views.root.animate().translationY(-views.root.height.toFloat()).setInterpolator(SMOOTH).setDuration(320).withEndAction(swiped)
    }

    fun show(student: Student?, now: Long) {
        val c = views.root.context
        views.swipeName.text = student?.name
        views.swipeNumber.text = student?.let { c.getString(R.string.enrollment_number, it.enrollmentNumber) }
        views.swipeBatch.text = student?.batch
        views.swipeBatch.isVisible = !student?.batch.isNullOrBlank()
        // Only the digits, so that they can be large
        views.swipeClock.text = DateFormat.format(if (DateFormat.is24HourFormat(c)) "HH:mm" else "h:mm", Date(now))
        views.swipeDate.text = DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM"), Date(now))
        if (isShown) return
        reset()
        views.root.isVisible = true
    }

    fun close() {
        if (!isShown) return
        views.root.isVisible = false
        reset()
    }

    private fun reset() {
        views.root.animate().cancel()
        leaving = false
        views.root.translationY = 0f
    }

    private companion object { val SMOOTH = PathInterpolator(0.22f, 1f, 0.36f, 1f) }
}
