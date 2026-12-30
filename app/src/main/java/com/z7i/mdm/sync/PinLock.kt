package com.z7i.mdm.sync

import android.content.Context
import android.provider.Settings
import com.z7i.mdm.core.Mode
import com.z7i.mdm.core.Policy
import com.z7i.mdm.core.Store
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Keeps other students out. The kiosk leaves no way to another app while the PIN screen is open.
 * The PIN never leaves the tablet; staff can only delete it, so that the student chooses a new one.
 */
class PinLock(private val context: Context, private val store: Store, private val now: () -> Long, private val event: (String) -> Unit) {
    enum class Result { OK, WRONG, WAIT }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "mdm-pin") }
    @Volatile private var saved: String? = null
    @Volatile private var loaded = false

    /** Only with the kiosk: without it the student could simply open another app. */
    fun isRequired(p: Policy?) = p?.student != null && p.classroom.studentPin && p.classroom.kiosk

    /** Not during an exam: a screen that goes dark must not cover the student's answers. */
    fun isLocked(state: UiState) = state.deviceOwner && isRequired(state.policy) && state.decision.mode in LOCKABLE && store.unlockedFor != current(state.policy!!)

    /** Whether the swipe screen may be shown: everyday use by a student, with or without a PIN. */
    fun mayCover(state: UiState) = state.deviceOwner && state.policy?.student != null && state.policy.classroom.kiosk && state.decision.mode in LOCKABLE

    fun hasPin(p: Policy?) = p?.student != null && pin()?.startsWith(owner(p) + "|") == true

    fun lock() { store.unlockedFor = null }

    fun waitUntil() = store.pinBlockedUntil

    /** Why this PIN cannot be used, or null. */
    fun isTooSimple(pin: String, p: Policy?): Boolean =
        pin.toSet().size == 1 || pin.zipWithNext().all { (a, b) -> b - a == 1 } || pin.zipWithNext().all { (a, b) -> a - b == 1 } ||
            p?.student?.enrollmentNumber?.filter(Char::isDigit)?.endsWith(pin) == true

    fun create(pin: String, p: Policy, done: () -> Unit) = worker.execute {
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        remember("${owner(p)}|${encode(salt)}|${encode(hash(pin, salt))}")
        store.pinFailures = 0
        store.pinBlockedUntil = 0
        store.unlockedFor = current(p)
        event("STUDENT_PIN_SET")
        done()
    }

    fun check(pin: String, p: Policy, done: (Result) -> Unit) = worker.execute {
        if (now() < store.pinBlockedUntil) return@execute done(Result.WAIT)
        // Counted before it is checked, so switching the tablet off gives no extra tries
        val failures = store.pinFailures + 1
        store.pinFailures = failures
        val (_, salt, hash) = pin()?.split('|') ?: return@execute done(Result.WRONG)
        if (MessageDigest.isEqual(hash(pin, decode(salt)), decode(hash))) {
            store.pinFailures = 0
            store.unlockedFor = current(p)
            return@execute done(Result.OK)
        }
        if (failures >= FREE_TRIES) store.pinBlockedUntil = now() + minOf(30_000L shl minOf(failures - FREE_TRIES, 10), MAX_WAIT)
        if (failures == FREE_TRIES) event("STUDENT_PIN_BLOCKED")
        done(Result.WRONG)
    }

    /** By staff. The tablet stays locked until a new PIN is chosen. */
    fun reset() {
        remember(null)
        store.pinFailures = 0
        store.pinBlockedUntil = 0
        store.unlockedFor = null
        event("STUDENT_PIN_RESET")
    }

    private fun owner(p: Policy) = encode(p.student!!.enrollmentNumber.toByteArray())
    /** Changes with every restart and every new student, so both lock the tablet. */
    private fun current(p: Policy) = owner(p) + "|" + Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    @Synchronized private fun pin(): String? { if (!loaded) { saved = store.pin; loaded = true }; return saved }
    @Synchronized private fun remember(value: String?) { store.pin = value; saved = value; loaded = true }

    private fun hash(pin: String, salt: ByteArray) = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, 60_000, 256)).encoded
    private fun encode(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun decode(s: String) = Base64.getUrlDecoder().decode(s)

    companion object {
        const val MIN = 4
        const val MAX = 6
        private const val FREE_TRIES = 5
        private const val MAX_WAIT = 30 * 60_000L
        private val LOCKABLE = setOf(Mode.CLASSROOM, Mode.AFTER_HOURS, Mode.EXAM_READY)
    }
}
