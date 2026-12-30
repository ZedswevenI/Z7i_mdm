package com.z7i.mdm

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.os.UserManager
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.z7i.mdm.ui.BootScreen
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class BootScreenTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private fun storage(open: Boolean) = shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(open)
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test fun `it waits for the storage and then opens the home screen once`() {
        storage(false)
        val screen = Robolectric.buildActivity(BootScreen::class.java).setup().get()
        pass(5000)
        assertNotNull(screen.findViewById<View>(R.id.bootMark))
        assertNull("too early", shadowOf(screen).nextStartedActivity)
        assertFalse(screen.isFinishing)
        // Even when the message of Android is missed
        storage(true)
        pass(400)
        assertEquals(LauncherActivity::class.java.name, shadowOf(screen).nextStartedActivity.component!!.className)
        assertTrue(screen.isFinishing)
        pass(5000)
        assertNull("only once", shadowOf(screen).nextStartedActivity)
    }

    @Test fun `Back does not close it`() {
        storage(false)
        val screen = Robolectric.buildActivity(BootScreen::class.java).setup().get()
        @Suppress("DEPRECATION") screen.onBackPressed()
        assertFalse(screen.isFinishing)
    }

    @Test fun `the app itself starts without the storage`() {
        storage(false)
        MdmApp().apply { attachBaseContextForTest(app); onCreate() }
    }

    @Test fun `it is off until the tablet is in the kiosk`() {
        val info = app.packageManager.getActivityInfo(ComponentName(app, BootScreen::class.java), PackageManager.MATCH_DISABLED_COMPONENTS)
        assertFalse(info.enabled)
        assertTrue(info.directBootAware)
        assertEquals("com.z7i.mdm:boot", info.processName)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, app.packageManager.getComponentEnabledSetting(ComponentName(app, BootScreen::class.java)))
    }

    private fun MdmApp.attachBaseContextForTest(c: android.content.Context) =
        android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", android.content.Context::class.java).apply { isAccessible = true }.invoke(this, c)
}
