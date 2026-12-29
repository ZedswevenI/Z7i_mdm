package com.suguna.mdm.core

import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Codes staff read from the server and type on a tablet that may have no network. */
object RecoveryCode {
    private const val WINDOW_MS = 15 * 60 * 1000L

    fun matches(secret: String, purpose: String, typed: String, now: Long): Boolean {
        val digits = typed.filter(Char::isDigit)
        // The previous window too, so a code never runs out while it is being typed
        return listOf(now, now - WINDOW_MS).any { constantTimeEquals(code(secret, purpose, it), digits) }
    }

    fun code(secret: String, purpose: String, now: Long): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(Base64.getUrlDecoder().decode(secret), "HmacSHA256"))
        val hash = mac.doFinal("$purpose:${now / WINDOW_MS}".toByteArray())
        val at = hash[31].toInt() and 0x0f
        val number = (0..3).fold(0L) { n, i -> (n shl 8) or (hash[at + i].toLong() and 0xff) } and 0x7fffffffL
        return (number % 100_000_000).toString().padStart(8, '0')
    }

    private fun constantTimeEquals(a: String, b: String) = java.security.MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
