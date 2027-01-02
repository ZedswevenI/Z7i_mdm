package com.z7i.mdm

import com.z7i.mdm.core.ControlResult
import com.z7i.mdm.core.ControlResult.Status
import com.z7i.mdm.core.Exam
import com.z7i.mdm.exam.Facts
import com.z7i.mdm.exam.Readiness
import com.z7i.mdm.manager.NetworkManager
import com.z7i.mdm.manager.Security
import org.junit.Assert.*
import org.junit.Test

class ReadinessTest {
    private val exam = Exam("e", "Maths", "app.exam", emptySet(), 0, 0, 10, true, true, 20, true, true)
    private val keys = listOf("device.owner", "apps.allowlist", "web.allowlist", "kiosk", "capture", "statusbar", "keyboards", "clock", "usb") +
        listOf("no_debugging_features", "no_usb_file_transfer", "no_physical_media", "no_factory_reset", "no_safe_boot", "no_create_windows", "no_add_user", "no_install_unknown_sources", "no_config_vpn").map { "restrict.$it" }
    private val good = Facts(true, keys.map { ControlResult(it, Status.APPLIED) }, true, 1, 80, false, true, true, false)
    private fun may(f: Facts) = Readiness.mayStart(Readiness.check(exam, f))
    private fun without(key: String, status: Status?) = good.copy(controls = good.controls.mapNotNull { if (it.key != key) it else status?.let { s -> ControlResult(key, s) } })

    @Test fun `an exam starts only when every mandatory protection is confirmed`() {
        assertTrue(may(good))
        for (key in keys - "usb") {
            assertFalse(key, may(without(key, Status.FAILED)))
            assertFalse(key, may(without(key, Status.UNSUPPORTED)))
            assertFalse("$key unknown", may(without(key, null)))
        }
        assertTrue("extra protection that not every tablet has", may(without("usb", Status.UNSUPPORTED)))
    }

    @Test fun `other reasons to refuse or allow`() {
        assertFalse(may(good.copy(examAppReady = false)))
        assertFalse(may(good.copy(displays = 2)))
        assertFalse(may(good.copy(battery = 19)))
        assertTrue(may(good.copy(battery = 5, charging = true)))
        assertFalse(may(good.copy(clockConfirmed = false)))
        assertTrue("offline for a day is allowed", may(good.copy(policyFresh = false)))
        val open = without("restrict.no_debugging_features", Status.UNSUPPORTED)
        assertFalse(may(open)); assertTrue(may(open.copy(developmentBuild = true)))
    }

    @Test fun `Wi-Fi security is recognised`() {
        fun of(s: String) = NetworkManager.securityOf(s)
        assertEquals(Security.PASSWORD, of("[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS]"))
        assertEquals(Security.PASSWORD_WPA3, of("[RSN-SAE-CCMP][ESS]"))
        assertEquals(Security.COMPANY, of("[WPA2-EAP/SHA1-CCMP][ESS]"))
        assertEquals(Security.OPEN, of("[ESS]")); assertEquals(Security.OPEN_ENCRYPTED, of("[RSN-OWE-CCMP][ESS]")); assertEquals(Security.OPEN, of("[OWE_TRANSITION-CCMP][ESS]"))
        assertEquals(Security.OLD, of("[WEP][ESS]"))
    }
}
