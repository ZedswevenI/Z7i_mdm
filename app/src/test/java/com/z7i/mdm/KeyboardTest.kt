package com.z7i.mdm

import android.content.res.Configuration
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.z7i.mdm.ui.Display
import com.z7i.mdm.ui.Keyboard
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyboardTest {
    private lateinit var keyboard: Keyboard
    private lateinit var board: ViewGroup

    @Before fun open() {
        FakeKeyStore.install()
        keyboard = Robolectric.buildService(Keyboard::class.java).create().get()
        board = keyboard.onCreateInputView() as ViewGroup
    }

    private fun field(type: Int, restarting: Boolean = false, from: String = "com.example.app") =
        keyboard.onStartInputView(EditorInfo().apply { inputType = type; packageName = from }, restarting)
    private fun keys(): List<TextView> = (0 until board.childCount).flatMap { r -> (board.getChildAt(r) as ViewGroup).let { row -> (0 until row.childCount).map(row::getChildAt) } }.filterIsInstance<TextView>()
    private fun key(text: String) = keys().single { it.text.toString() == text }
    private val text = InputType.TYPE_CLASS_TEXT

    @Test fun `opening it again and shift keep the same keys`() {
        field(text)
        val before = keys()
        assertTrue(before.size > 40)
        field(text); field(text, restarting = true)
        key("⇧").performClick()
        assertNotNull(key("Q"))
        key("Q").performClick()
        assertNotNull("one capital only", key("q"))
        key("⇧").performClick(); key("⇧").performClick()
        assertNotNull(key("⇪")); key("W").performClick(); assertNotNull("stays large", key("W"))
        assertEquals(before, keys())
    }

    @Test fun `the page fits the field and does not jump while typing`() {
        field(text); key("?123").performClick()
        assertNotNull(key("₹"))
        field(text, restarting = true); assertNotNull("same field", key("₹"))
        field(InputType.TYPE_CLASS_NUMBER, restarting = true); key("ABC").performClick(); assertNotNull(key("q"))
        field(InputType.TYPE_CLASS_NUMBER, from = keyboard.packageName); assertEquals(12, keys().size)
        field(text, restarting = true); assertNotNull("another field of the same app", key("q"))
    }

    @Test fun `it also shows when Android believes that there is a keyboard with keys`() {
        keyboard.resources.configuration.run { keyboard = Configuration.KEYBOARD_QWERTY; hardKeyboardHidden = Configuration.HARDKEYBOARDHIDDEN_NO }
        assertTrue(keyboard.onEvaluateInputViewShown())
    }

    @Test fun `a change to dark is drawn once`() {
        Display.setTheme(ApplicationProvider.getApplicationContext(), Display.Theme.LIGHT)
        field(text)
        Display.setTheme(ApplicationProvider.getApplicationContext(), Display.Theme.DARK)
        val old = board
        field(text)
        val now = Keyboard::class.java.getDeclaredField("board").apply { isAccessible = true }.get(keyboard) as View
        assertNotSame(old, now)
        field(text)
        assertSame(now, Keyboard::class.java.getDeclaredField("board").apply { isAccessible = true }.get(keyboard))
    }
}
