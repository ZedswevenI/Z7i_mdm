package com.suguna.mdm

import android.accessibilityservice.AccessibilityService
import android.app.Application
import android.graphics.Color
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.core.app.ApplicationProvider
import com.suguna.mdm.service.MdmAccessibilityService
import com.suguna.mdm.ui.Display
import com.suguna.mdm.ui.DisplayActivity
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DisplayTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @After fun tidy() = AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_UNSPECIFIED)

    @Test fun `the chosen appearance is remembered after a restart`() {
        assertEquals(Display.Theme.TABLET, Display.theme(app))
        Robolectric.buildActivity(DisplayActivity::class.java).setup().get().findViewById<View>(R.id.themeDark).performClick()
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode())
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        Display.start(app)
        assertEquals(AppCompatDelegate.MODE_NIGHT_YES, AppCompatDelegate.getDefaultNightMode())
    }

    @Test fun `colours follow when a student switches back and forth`() {
        fun ok() = Robolectric.buildActivity(DisplayActivity::class.java).setup().get().let { androidx.appcompat.content.res.AppCompatResources.getColorStateList(it, R.color.key_ok).getColorForState(intArrayOf(android.R.attr.state_enabled), 0) }
        Display.setTheme(app, Display.Theme.DARK); assertEquals(0xFF8AB0F7.toInt(), ok())
        Display.setTheme(app, Display.Theme.LIGHT); assertEquals(0xFF1D5BBF.toInt(), ok())
        Display.setTheme(app, Display.Theme.DARK); assertEquals(0xFF8AB0F7.toInt(), ok())
    }

    @Test fun `reading mode tints this app until the service can tint every app`() {
        val screen = Robolectric.buildActivity(DisplayActivity::class.java).setup().get()
        fun own() = screen.window.decorView.foreground
        assertNull(own())
        screen.findViewById<View>(R.id.reading).performClick()
        assertNotNull(own())
        assertTrue(screen.findViewById<View>(R.id.readingNote).visibility == View.VISIBLE)

        val service = Robolectric.buildService(MdmAccessibilityService::class.java).create().get()
        AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
        fun layer() = MdmAccessibilityService::class.java.getDeclaredField("tint").apply { isAccessible = true }.get(service) as View?
        assertNull("not tinted twice", own())
        val layout = layer()!!.layoutParams as WindowManager.LayoutParams
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, layout.type)
        assertTrue("touches pass through", layout.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)

        screen.findViewById<View>(R.id.reading).performClick()
        assertNull(layer())
        service.onUnbind(null)
        assertNull(own())
    }

    @Test fun `even the warmest setting stays readable`() {
        Display.setReading(app, true, 500)
        assertTrue(Color.alpha(Display.tint(app)) in 60..100)
        Display.setReading(app, false)
        assertEquals(Color.TRANSPARENT, Display.tint(app))
    }
}
