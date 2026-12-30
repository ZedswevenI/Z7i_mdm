package com.z7i.mdm.sync

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import com.z7i.mdm.BuildConfig
import com.z7i.mdm.core.ControlResult
import com.z7i.mdm.core.Decision
import com.z7i.mdm.core.Store
import com.z7i.mdm.core.TrustedClock
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The server answered, but refused. [code] is made for programs, the message for people. */
class ServerRefused(val status: Int, val code: String, message: String) : Exception(message)

/** Blocking calls to the server. Use from a background thread only. */
class ServerClient(private val context: Context) {
    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).pingInterval(25, TimeUnit.SECONDS)
        // Sign-in pages of public Wi-Fi need plain http, so the app as a whole allows it. This client does not
        .connectionSpecs(if (BuildConfig.DEBUG) listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.CLEARTEXT) else listOf(ConnectionSpec.MODERN_TLS)).build()
    private val store = Store.get(context)
    private val clock = TrustedClock(context)
    private var token: String? = null
    private var tokenEndsAt = 0L

    fun enroll(code: String) {
        val hardware = JSONObject()
            .put("deviceName", Build.MODEL).put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
            .put("androidVersion", Build.VERSION.RELEASE).put("sdkVersion", Build.VERSION.SDK_INT.toString()).put("serialNumber", serial())
        val publicKey = DeviceKey.publicKey()
        val data = call("POST", "enroll", JSONObject().put("token", code).put("publicKey", publicKey).put("signature", DeviceKey.sign("enroll:$code")).put("agentVersion", VERSION).put("hardware", hardware), signedIn = false)
        clock.set(data.getLong("serverTime"))
        store.saveEnrollment(data.getString("deviceId"), data.getString("recoverySecret"))
        if (!store.acceptPolicy(data.getString("policy"))) throw IOException("The server's answer could not be verified")
    }

    /** Looks up a student, or with [confirm] gives this tablet to them. Returns the name and the number. */
    fun student(number: String, confirm: Boolean): Pair<String, String> =
        call("POST", "student", JSONObject().put("enrollmentNumber", number).put("confirm", confirm)).let { it.getString("name") to it.getString("enrollmentNumber") }

    @Synchronized
    fun token(): String {
        token?.takeIf { System.nanoTime() < tokenEndsAt }?.let { return it }
        val id = store.deviceId ?: throw IOException("Not enrolled")
        val nonce = call("POST", "nonce", JSONObject().put("deviceId", id), signedIn = false).getString("nonce")
        val data = call("POST", "token", JSONObject().put("deviceId", id).put("nonce", nonce).put("signature", DeviceKey.sign("login:$id:$nonce")), signedIn = false)
        clock.set(data.getLong("serverTime"))
        tokenEndsAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(data.getLong("expiresIn") - 60)
        return data.getString("token").also { token = it }
    }

    @Synchronized
    fun forgetToken() { token = null }

    fun policy(): String = call("GET", "policy").getString("envelope")

    fun commands(): List<String> = call("GET", "commands").getJSONArray("envelopes").let { a -> (0 until a.length()).map(a::getString) }

    fun report(version: Int, decision: Decision, controls: List<ControlResult>) {
        val failed = controls.count { it.status == ControlResult.Status.FAILED }
        val status = if (failed == 0) "APPLIED" else if (failed == controls.size) "FAILED" else "PARTIAL"
        val list = JSONArray()
        controls.forEach { list.put(JSONObject().put("key", it.key.take(60)).put("status", it.status.name).put("reason", it.reason.take(200))) }
        val battery = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        call("POST", "report", JSONObject().put("version", version).put("status", status).put("mode", decision.mode.name).put("controls", list)
            .put("exam", decision.exam?.let { JSONObject().put("id", it.id).put("state", decision.mode.name) } ?: JSONObject.NULL)
            .put("batteryLevel", battery.coerceIn(0, 100)).put("mdmVersion", VERSION).put("serialNumber", serial()).put("androidVersion", Build.VERSION.RELEASE))
    }

    fun events(events: JSONArray) { call("POST", "events", JSONObject().put("events", events)) }

    private fun call(method: String, path: String, body: JSONObject? = null, signedIn: Boolean = true): JSONObject {
        val request = Request.Builder().url("${BuildConfig.SERVER_URL}/api/v2/device/$path").method(method, body?.toString()?.toRequestBody(JSON))
        if (signedIn) request.header("Authorization", "Bearer ${token()}")
        http.newCall(request.build()).execute().use { response ->
            val answer = runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrNull()
            if (response.code == 401 && signedIn) forgetToken()
            if (!response.isSuccessful || answer == null) {
                if (response.code >= 500 || answer == null) throw IOException("Server error ${response.code}")
                throw ServerRefused(response.code, answer.optString("code"), answer.optString("message"))
            }
            return answer.optJSONObject("data") ?: JSONObject()
        }
    }

    /** A Device Owner may read it with READ_PHONE_STATE alone, which lint does not know. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun serial(): String = try {
        Build.getSerial()
    } catch (_: SecurityException) {
        ""
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        /** For the dashboard only. The name stays the same for students, the number tells staff which build it is. */
        val VERSION = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    }
}
