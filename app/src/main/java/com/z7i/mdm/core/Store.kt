package com.z7i.mdm.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.z7i.mdm.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class ControlResult(val key: String, val status: Status, val reason: String = "") {
    enum class Status { APPLIED, FAILED, UNSUPPORTED }
}

/** Everything the app remembers. Private to the app; the recovery secret is encrypted as well. */
class Store private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("mdm_state", Context.MODE_PRIVATE)
    private val serverKey by lazy { SignedEnvelope.publicKey(BuildConfig.POLICY_PUBLIC_KEY) }

    // ── Identity ────────────────────────────────────────────────────────────
    var deviceId: String?
        get() = prefs.getString("device_id", null)
        private set(v) = prefs.edit().putString("device_id", v).apply()
    val isEnrolled get() = deviceId != null
    var pendingToken: String?
        get() = prefs.getString("enroll_token", null)
        set(v) = prefs.edit().putString("enroll_token", v).apply()

    fun saveEnrollment(id: String, recoverySecret: String) {
        prefs.edit().putString("recovery", encrypt(recoverySecret)).commit()
        deviceId = id
        pendingToken = null
    }

    val recoverySecret: String? get() = prefs.getString("recovery", null)?.let(::decrypt)

    // ── Policy ──────────────────────────────────────────────────────────────
    @Volatile private var cached: Policy? = null

    /** The last valid policy. Checked again on every start, so a changed file is not trusted. */
    val policy: Policy?
        get() = cached ?: prefs.getString("policy", null)?.let(::verified)?.also { cached = it }

    /** Returns false if the text is not a newer (or the same) policy for this tablet. */
    @Synchronized
    fun acceptPolicy(envelope: String): Boolean {
        val next = verified(envelope) ?: return false
        if (next.version < prefs.getInt("policy_version", 0)) return false
        prefs.edit().putString("policy", envelope).putInt("policy_version", next.version).commit()
        cached = next
        return true
    }

    private fun verified(envelope: String): Policy? = try {
        SignedEnvelope.open(envelope, serverKey, Policy.TYPE)?.payload
            ?.takeIf { it.getString("aud") == deviceId }
            ?.let(Policy::parse)
    } catch (_: Exception) {
        null
    }

    fun openCommand(envelope: String): JSONObject? =
        SignedEnvelope.open(envelope, serverKey, "mdm-command")?.payload?.takeIf { it.optString("aud") == deviceId }

    // ── Commands: each runs once, and its answer is kept until the server has it ──
    @Synchronized
    fun commandResult(id: String): Pair<String, String>? =
        history().optJSONArray(id)?.let { it.getString(0) to it.getString(1) }

    @Synchronized
    fun saveCommandResult(id: String, status: String, message: String) {
        val h = history()
        while (h.length() >= 200) h.remove(h.keys().next())
        h.put(id, JSONArray().put(status).put(message.take(500)))
        prefs.edit().putString("commands", h.toString()).commit()
    }

    private fun history() = JSONObject(prefs.getString("commands", "{}")!!)

    // ── Modes ───────────────────────────────────────────────────────────────
    var exam: ExamMemory
        get() = ExamMemory(prefs.getString("exam_entered", null), prefs.getStringSet("exam_finished", emptySet())!!.toSet())
        set(v) {
            prefs.edit().putString("exam_entered", v.enteredId).putStringSet("exam_finished", v.finishedIds.toList().takeLast(50).toSet()).commit()
        }
    /** The exam that the exam app started, see [AppExam]. */
    var appExam: Exam?
        get() = AppExam.parse(prefs.getString("app_exam", null))
        set(v) { prefs.edit().putString("app_exam", v?.let(AppExam::toText)).commit() }

    /** When the exam app was opened. Kept across a restart: Android 16 restarts when an allowed app crashes while it opens. */
    var examLaunches: List<Long>
        get() = prefs.getString("exam_launches", "")!!.split(',').mapNotNull(String::toLongOrNull)
        set(v) { prefs.edit().putString("exam_launches", v.takeLast(10).joinToString(",")).commit() }
    /** Start of the tablet and time since then. Not a time of day, which could be moved; a restart ends maintenance. */
    var maintenance: Pair<Int, Long>
        get() = prefs.getInt("maintenance_boot", -1) to prefs.getLong("maintenance_end", 0)
        set(v) { prefs.edit().putInt("maintenance_boot", v.first).putLong("maintenance_end", v.second).commit() }
    // For each purpose, so that nobody can block the exam code by typing nonsense under "Forgot PIN"
    fun failedCodes(purpose: String) = prefs.getInt("code_failures_$purpose", 0)
    fun setFailedCodes(purpose: String, v: Int) { prefs.edit().putInt("code_failures_$purpose", v).commit() }
    /** The last staff code that was used, see [RecoveryCode.find]. Only later ones work, so a student who saw it being typed gains nothing. */
    fun lastCode(purpose: String) = prefs.getLong("code_last_$purpose", -1)
    fun setLastCode(purpose: String, v: Long) { prefs.edit().putLong("code_last_$purpose", v).commit() }
    fun codesBlockedUntil(purpose: String) = prefs.getLong("code_block_$purpose", 0)
    fun setCodesBlockedUntil(purpose: String, v: Long) { prefs.edit().putLong("code_block_$purpose", v).commit() }

    /** The last message from staff the student has not read yet. */
    var message: String?
        get() = prefs.getString("message", null)
        set(v) { prefs.edit().putString("message", v).commit() }

    // ── The student's PIN ───────────────────────────────────────────────────
    /** Student, salt and hash. Encrypted with a key of this tablet, because a short PIN alone is quick to guess. */
    var pin: String?
        get() = prefs.getString("pin", null)?.let(::decrypt)
        set(v) { prefs.edit().putString("pin", v?.let(::encrypt)).commit() }
    /** For which student and which start of the tablet it is unlocked. */
    var unlockedFor: String?
        get() = prefs.getString("pin_unlocked", null)
        set(v) { prefs.edit().putString("pin_unlocked", v).commit() }
    var pinFailures: Int
        get() = prefs.getInt("pin_failures", 0)
        set(v) { prefs.edit().putInt("pin_failures", v).commit() }
    var pinBlockedUntil: Long
        get() = prefs.getLong("pin_block", 0)
        set(v) { prefs.edit().putLong("pin_block", v).commit() }

    // ── Enforcement ─────────────────────────────────────────────────────────
    /** Apps this app has blocked, so that exactly those can be given back. */
    var blockedApps: Set<String>
        get() = prefs.getStringSet("blocked", emptySet())!!.toSet()
        set(v) { prefs.edit().putStringSet("blocked", v).commit() }
    var controls: List<ControlResult>
        get() = JSONArray(prefs.getString("controls", "[]")).let { a ->
            (0 until a.length()).map { i -> a.getJSONArray(i).let { ControlResult(it.getString(0), ControlResult.Status.valueOf(it.getString(1)), it.getString(2)) } }
        }
        set(v) {
            val a = JSONArray()
            v.forEach { a.put(JSONArray().put(it.key).put(it.status.name).put(it.reason)) }
            prefs.edit().putString("controls", a.toString()).apply()
        }

    /** Text values that are applied once per change, such as volume or wallpaper. */
    fun applied(name: String): String? = prefs.getString("applied_$name", null)
    fun setApplied(name: String, value: String?) = prefs.edit().putString("applied_$name", value).apply()

    var lastSyncAt: Long
        get() = prefs.getLong("last_sync", 0)
        set(v) { prefs.edit().putLong("last_sync", v).apply() }

    // ── Events waiting for the server ───────────────────────────────────────
    @Synchronized
    fun addEvent(type: String, at: Long, data: Map<String, Any?> = emptyMap()) {
        val all = events()
        while (all.length() >= 300) all.remove(0)
        all.put(JSONObject().put("type", type).put("at", at).put("data", JSONObject(data)))
        prefs.edit().putString("events", all.toString()).commit()
    }

    @Synchronized
    fun nextEvents(): JSONArray = events().let { a -> JSONArray().also { out -> for (i in 0 until minOf(a.length(), 100)) out.put(a.get(i)) } }

    @Synchronized
    fun dropEvents(count: Int) {
        val all = events()
        repeat(minOf(count, all.length())) { all.remove(0) }
        prefs.edit().putString("events", all.toString()).commit()
    }

    private fun events() = JSONArray(prefs.getString("events", "[]"))

    // ── Encryption with a key that cannot leave this tablet ─────────────────
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            )
            generateKey()
        }
    }

    private fun encrypt(text: String): String = Cipher.getInstance(AES).run {
        init(Cipher.ENCRYPT_MODE, key())
        Base64.encodeToString(iv + doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(text: String): String? = try {
        val all = Base64.decode(text, Base64.NO_WRAP)
        Cipher.getInstance(AES).run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
            String(doFinal(all, 12, all.size - 12))
        }
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val ALIAS = "mdm_store"
        private const val AES = "AES/GCM/NoPadding"

        @Volatile private var instance: Store? = null
        fun get(context: Context): Store = instance ?: synchronized(this) { instance ?: Store(context.applicationContext).also { instance = it } }
    }
}
