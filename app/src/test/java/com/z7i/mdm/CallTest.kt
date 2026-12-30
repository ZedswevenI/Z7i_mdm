package com.z7i.mdm

import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.z7i.mdm.admin.MdmDeviceAdminReceiver
import com.z7i.mdm.core.Store
import com.z7i.mdm.receiver.CallReceiver
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowTelecomManager

/** Robolectric's own version does nothing when a call is ended. */
@Implements(TelecomManager::class)
class Phone : ShadowTelecomManager() {
    @Implementation override fun endCall(): Boolean { ended++; return true }
    companion object { var ended = 0 }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34], shadows = [Phone::class])
class CallTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before fun fresh() {
        for (c in listOf(com.z7i.mdm.sync.Mdm::class.java, Store::class.java)) c.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        Phone.ended = 0
    }

    private fun ring(state: String = TelephonyManager.EXTRA_STATE_RINGING) {
        CallReceiver().onReceive(app, Intent(TelephonyManager.ACTION_PHONE_STATE_CHANGED).putExtra(TelephonyManager.EXTRA_STATE, state))
    }
    private fun rejected() = Store.get(app).nextEvents().let { e -> (0 until e.length()).map { e.getJSONObject(it).toString() }.count { "CALL_REJECTED" in it && "\"ended\":true" in it } }

    @Test fun `a call that comes in is ended and reported`() {
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setDeviceOwner(ComponentName(app, MdmDeviceAdminReceiver::class.java))
        ring()
        assertEquals(1, Phone.ended)
        assertEquals(1, rejected())
        // Such as an emergency call that the student makes
        ring(TelephonyManager.EXTRA_STATE_OFFHOOK)
        assertEquals(1, Phone.ended)
        assertEquals(1, rejected())
    }

    @Test fun `a tablet that is not managed is left alone`() {
        ring()
        assertEquals(0, Phone.ended)
        assertEquals(0, rejected())
    }
}
