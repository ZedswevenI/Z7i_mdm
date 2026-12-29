package com.z7i.mdm.core

import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Codes staff read from the server and type on a tablet that may have no network. */
object RecoveryCode {
    private const val WINDOW_MS = 15 * 60 * 1000L

    /** Codes per window and purpose, so that staff can get another one at once. The same number as on the server. */
    private const val PER_WINDOW = 10

    /** The place of this code among all codes ever, or null if it is wrong or too old. Later codes have a higher number. */
    fun find(secret: String, purpose: String, typed: String, now: Long): Long? {
        val digits = typed.filter(Char::isDigit)
        // The previous window too, so a code never runs out while it is being typed
        return listOf(now, now - WINDOW_MS).flatMap { at -> (0 until PER_WINDOW).map { at to it } }
            .filter { (at, nth) -> constantTimeEquals(code(secret, purpose, at, nth), digits) }
            .maxOfOrNull { (at, nth) -> at / WINDOW_MS * PER_WINDOW + nth }
    }

    fun code(secret: String, purpose: String, now: Long, nth: Int = 0): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(Base64.getUrlDecoder().decode(secret), "HmacSHA256"))
        val hash = mac.doFinal("$purpose:${now / WINDOW_MS}${if (nth > 0) ":$nth" else ""}".toByteArray())
        val at = hash[31].toInt() and 0x0f
        val number = (0..3).fold(0L) { n, i -> (n shl 8) or (hash[at + i].toLong() and 0xff) } and 0x7fffffffL
        return (number % 100_000_000).toString().padStart(8, '0')
    }

    private fun constantTimeEquals(a: String, b: String) = java.security.MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
