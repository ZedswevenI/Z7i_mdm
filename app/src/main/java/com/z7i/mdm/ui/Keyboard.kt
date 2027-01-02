package com.z7i.mdm.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.z7i.mdm.R
import com.z7i.mdm.core.Mode
import com.z7i.mdm.sync.Mdm
import java.util.concurrent.Executors

/**
 * The only keyboard on a student's tablet: letters, numbers and signs. No clipboard, suggestions, search, voice or
 * settings. Nothing that is typed is stored or sent. Being the keyboard, it may also empty the clipboard at any time.
 */
class Keyboard : InputMethodService() {
    enum class Page(val rows: List<String>) {
        LETTERS(listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm")),
        SIGNS(listOf("1234567890", "@#₹%&*-+=/", "()[]{}<>_", "'\":;!?|")),
        /** Only for our own fields: in another app a number may need a sign or a decimal point. */
        DIGITS(listOf("123", "456", "789", "0")),
        SCIENCE(listOf("⁰¹²³⁴⁵⁶⁷⁸⁹", "₀₁₂₃₄₅₆₇₈₉", "√×÷±≈≠≤≥∞", "πθαβγλμωΔΩ°"))
    }
    private enum class Shift { OFF, ONCE, LOCKED }

    private var page = Page.LETTERS
    private var shift = Shift.OFF
    private lateinit var board: LinearLayout
    private lateinit var look: Context
    /** What is on the board now. Building about 45 keys takes time, so it happens only when one of these differs. */
    private var drawn: Page? = null
    private var drawnDark = false
    private var fieldType = 0
    private val letters = mutableListOf<Pair<TextView, Char>>()
    private var shiftKey: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    /** Asking Android about the clipboard can take a moment. The keyboard does not wait for it. */
    private val background = Executors.newSingleThreadExecutor { Thread(it, "mdm-clipboard") }
    private val clipboard by lazy { getSystemService(ClipboardManager::class.java) }
    private val emptyClipboard = ClipboardManager.OnPrimaryClipChangedListener { clearClipboard() }

    override fun onCreate() {
        super.onCreate()
        clipboard.addPrimaryClipChangedListener(emptyClipboard)
    }

    override fun onDestroy() {
        clipboard.removePrimaryClipChangedListener(emptyClipboard)
        handler.removeCallbacksAndMessages(null)
        background.shutdown()
        super.onDestroy()
    }

    /** Nothing can be carried from one app to another. Not while staff work on the tablet. */
    private fun clearClipboard() {
        if (Build.VERSION.SDK_INT < 28 || Mdm.get(this).state.value.decision.mode == Mode.MAINTENANCE) return
        runCatching { if (clipboard.hasPrimaryClip()) clipboard.clearPrimaryClip() }
    }

    override fun onEvaluateFullscreenMode() = false

    /** Android hides it while a cover, a pen or another accessory counts as a keyboard. Students have no other one to type with. */
    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onCreateInputView(): View {
        drawnDark = Display.isDark(this)
        val night = if (drawnDark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        look = createConfigurationContext(Configuration(resources.configuration).apply { uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or night })
        board = LinearLayout(look).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(look.getColor(R.color.bg))
            setPadding(dp(6), dp(8), dp(6), dp(8))
        }
        drawn = null
        show()
        return board
    }

    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        super.onStartInput(info, restarting)
        if (!background.isShutdown) background.execute(::clearClipboard)
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (::board.isInitialized && drawnDark != Display.isDark(this)) setInputView(onCreateInputView())
        // Many apps report the same field again while the student types. The page must not jump then
        if (restarting && info.inputType == fieldType) { capitalise(); show(); return }
        fieldType = info.inputType
        val type = info.inputType and InputType.TYPE_MASK_CLASS
        page = if (type == InputType.TYPE_CLASS_NUMBER && info.packageName == packageName) Page.DIGITS else when (type) {
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> Page.SIGNS
            else -> Page.LETTERS
        }
        shift = Shift.OFF
        capitalise()
        show()
    }

    override fun onUpdateSelection(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int) {
        super.onUpdateSelection(a, b, c, d, e, f)
        if (::board.isInitialized && page == Page.LETTERS && capitalise()) show()
    }

    /** A capital at the start of a sentence, where the field asks for it. True if something changed. */
    private fun capitalise(): Boolean {
        if (shift == Shift.LOCKED) return false
        val type = currentInputEditorInfo?.inputType ?: 0
        val next = if (type != 0 && (currentInputConnection?.getCursorCapsMode(type) ?: 0) != 0) Shift.ONCE else Shift.OFF
        return (next != shift).also { shift = next }
    }

    /** Brings the board up to date. Shift only changes the signs on the keys: replacing them would swallow fast typing. */
    private fun show() {
        if (!::board.isInitialized) return
        if (drawn != page) { draw(); drawn = page }
        val large = shift != Shift.OFF
        letters.forEach { (key, sign) -> key.text = if (large) sign.uppercase() else sign.toString() }
        shiftKey?.run {
            text = if (shift == Shift.LOCKED) "⇪" else "⇧"
            setBackgroundResource(if (large) R.drawable.key else R.drawable.key_soft)
        }
    }

    private fun draw() {
        board.removeAllViews()
        letters.clear()
        shiftKey = null
        if (page == Page.DIGITS) return digits()
        page.rows.forEachIndexed { i, signs ->
            val row = row()
            val last = i == page.rows.lastIndex
            if (last && page == Page.LETTERS) shiftKey = row.key("⇧", 1.5f, soft = true, spoken = R.string.key_shift) {
                shift = when (shift) { Shift.OFF -> Shift.ONCE; Shift.ONCE -> Shift.LOCKED; Shift.LOCKED -> Shift.OFF }
                show()
            }
            for (sign in signs) {
                val key = row.key(sign.toString(), 1f) { write(if (page == Page.LETTERS && shift != Shift.OFF) sign.uppercase() else sign.toString()) }
                if (page == Page.LETTERS && sign.isLetter()) letters += key to sign
            }
            if (last) row.key("⌫", 1.5f, soft = true, spoken = R.string.key_delete, repeats = true, action = ::delete)
        }
        row().run {
            key(if (page == Page.LETTERS) "?123" else "ABC", 1.5f, soft = true) { page = if (page == Page.LETTERS) Page.SIGNS else Page.LETTERS; show() }
            key(if (page == Page.SCIENCE) "?123" else "x²√π", 1.5f, soft = true) { page = if (page == Page.SCIENCE) Page.SIGNS else Page.SCIENCE; show() }
            key(",", 1f) { write(",") }
            key("", 4f, spoken = R.string.key_space) { write(" ") }
            key(".", 1f) { write(".") }
            key("⏎", 2f, soft = true, spoken = R.string.key_enter) { sendKeyChar('\n') }
        }
    }

    private fun digits() = page.rows.forEach { signs ->
        val row = row()
        row.gap()
        if (signs == "0") row.key("⌫", 1f, soft = true, spoken = R.string.key_delete, repeats = true, action = ::delete)
        for (sign in signs) row.key(sign.toString(), 1f) { write(sign.toString()) }
        if (signs == "0") row.key("⏎", 1f, soft = true, spoken = R.string.key_enter) { sendKeyChar('\n') }
        row.gap()
    }

    private fun LinearLayout.gap() = addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))

    private fun write(text: String) {
        currentInputConnection?.commitText(text, 1)
        if (shift == Shift.ONCE) { shift = Shift.OFF; show() }
    }

    private fun delete() {
        val input = currentInputConnection ?: return
        if (input.getSelectedText(0).isNullOrEmpty()) sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) else input.commitText("", 1)
    }

    private fun dp(value: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun row() = LinearLayout(look).apply { gravity = Gravity.CENTER }.also { board.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54))) }

    private fun LinearLayout.key(text: String, weight: Float, soft: Boolean = false, spoken: Int? = null, repeats: Boolean = false, action: () -> Unit): TextView {
        val key = TextView(context).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextColor(context.getColor(R.color.ink))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, if (text.length > 1) 16f else 22f)
            setBackgroundResource(if (soft) R.drawable.key_soft else R.drawable.key)
            spoken?.let { contentDescription = context.getString(it) }
            isClickable = true
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action() }
        }
        if (repeats) key.setOnLongClickListener {
            val again = object : Runnable { override fun run() { if (key.isPressed) { action(); handler.postDelayed(this, 60) } } }
            again.run()
            true
        }
        addView(key, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        return key
    }
}
