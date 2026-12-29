package com.suguna.mdm.manager

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.suguna.mdm.handler.CommandHandler
import com.suguna.mdm.model.CommandType
import com.suguna.mdm.model.MdmCommand
import com.suguna.mdm.service.MdmWebSocketService
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

class StudentEnrollmentManager(private val context: Context) {

    private val client = OkHttpClient()
    private val gson = Gson()
    private val commandHandler = CommandHandler(context)
    private val deviceInfoManager = DeviceInfoManager(context)
    private val prefs = context.getSharedPreferences(MdmWebSocketService.PREFS_NAME, Context.MODE_PRIVATE)

    fun registerDevice(
        enrollmentNumber: String,
        onSuccess: (studentName: String, policyName: String?) -> Unit,
        onError: (message: String) -> Unit
    ) {
        val serverUrl = prefs.getString(MdmWebSocketService.KEY_SERVER_URL, MdmWebSocketService.DEFAULT_SERVER_URL)
        val deviceId = deviceInfoManager.getDeviceId()

        val body = JSONObject().apply {
            put("enrollmentNumber", enrollmentNumber)
            put("deviceId", deviceId)
        }.toString().toRequestBody("application/json".toMediaType())

        val request = Request.Builder()
            .url("${serverUrl?.trimEnd('/')}/api/mob/student/register-device")
            .post(body)
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.e(TAG, "register-device failed: ${e.message}")
                onError("Network error — check your connection")
            }

            override fun onResponse(call: Call, response: Response) {
                val responseBody = response.body?.string() ?: ""
                Log.d(TAG, "register-device response: HTTP ${response.code}")

                if (!response.isSuccessful) {
                    val message = try {
                        JSONObject(responseBody).optString("message", "Registration failed")
                    } catch (_: Exception) { "Registration failed" }
                    onError(message)
                    return
                }

                try {
                    val json = JSONObject(responseBody)
                    val data = json.getJSONObject("data")
                    val student = data.getJSONObject("student")
                    val studentName = student.optString("name", "")
                    val policyJson = data.optJSONObject("policy")
                    val policyName = policyJson?.optString("name")

                    // Persist student info to launcher prefs immediately — independent of policy commands
                    val launcherPrefs = context.getSharedPreferences(
                        com.suguna.mdm.LauncherActivity.PREFS_NAME, android.content.Context.MODE_PRIVATE
                    )
                    launcherPrefs.edit().apply {
                        val name = student.optString("name", "")
                        val enr  = student.optString("enrollmentNumber", "")
                        val sid  = student.optString("studentId", "")
                        if (name.isNotEmpty()) putString(com.suguna.mdm.LauncherActivity.KEY_STUDENT_NAME, name)
                        if (enr.isNotEmpty())  putString(com.suguna.mdm.LauncherActivity.KEY_ENROLLMENT_NUMBER, enr)
                        if (sid.isNotEmpty())  putString(com.suguna.mdm.LauncherActivity.KEY_STUDENT_ID, sid)
                    }.apply()
                    context.sendBroadcast(
                        android.content.Intent(com.suguna.mdm.LauncherActivity.ACTION_REFRESH_LAUNCHER)
                            .setPackage(context.packageName)
                    )

                    // Always disable volume buttons on registration, independent of
                    // whatever policy gets assigned — students shouldn't be able to
                    // adjust volume on an enrolled device by default.
                    UiRestrictionManager(context).setVolumeButtonDisabled(true)

                    // Apply policy commands if present
                    if (policyJson != null) {
                        applyPolicy(policyJson, student)
                    }

                    // Push enrollment number as MDM managed config to all allowed apps
                    val enrollmentNo = student.optString("enrollmentNumber", "")
                    if (enrollmentNo.isNotEmpty()) {
                        pushMdmConfigToApps(enrollmentNo)
                    }

                    // Save enrollment number locally
                    prefs.edit().putString(KEY_ENROLLMENT_NUMBER, enrollmentNumber).apply()

                    onSuccess(studentName, policyName)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to parse response: ${e.message}")
                    onError("Invalid response from server")
                }
            }
        })
    }

    // These commands are safe to apply immediately during registration
    private val safeForRegistration = setOf(
        CommandType.ENABLE_WIFI,
        CommandType.DISABLE_WIFI,
        CommandType.CONNECT_WIFI,
        CommandType.ENABLE_MOBILE_DATA,
        CommandType.DISABLE_MOBILE_DATA,
        CommandType.BLOCK_USB_DEBUGGING,
        CommandType.ALLOW_USB_DEBUGGING,
        CommandType.BLOCK_FACTORY_RESET,
        CommandType.ALLOW_FACTORY_RESET,
        CommandType.BLOCK_SAFE_BOOT,
        CommandType.ALLOW_SAFE_BOOT,
        CommandType.BLOCK_APP_STORES,
        CommandType.ALLOW_APP_STORES,
        CommandType.SET_VOLUME,
        CommandType.SET_BRIGHTNESS,
        CommandType.SET_WALLPAPER,
        CommandType.SET_APP_CONFIG,
        CommandType.SET_APP_ALLOWLIST,
        CommandType.SET_LAUNCHER_APPS,
        CommandType.ENABLE_MDM_LAUNCHER,
        CommandType.DISABLE_STATUS_BAR,
        CommandType.DISABLE_VOLUME_BUTTONS,
        CommandType.DISABLE_RECENT_APPS
    )

    fun applyPolicy(policyJson: JSONObject, student: JSONObject? = null) {
        try {
            val commandsArray = policyJson.optJSONArray("commands") ?: return
            Log.i(TAG, "Applying policy — ${commandsArray.length()} commands total")

            for (i in 0 until commandsArray.length()) {
                val cmd = commandsArray.getJSONObject(i)
                val typeStr = cmd.optString("type", "")
                var payloadJson = cmd.optJSONObject("payload")

                val type = try {
                    CommandType.valueOf(typeStr)
                } catch (_: IllegalArgumentException) {
                    Log.w(TAG, "Unknown command: $typeStr — skipping")
                    continue
                }

                // Inject student info into SET_APP_CONFIG so name + enrollment number are persisted
                if (type == CommandType.SET_APP_CONFIG && student != null) {
                    val existingPayload = payloadJson ?: JSONObject()
                    val config = existingPayload.optJSONObject("config") ?: JSONObject()
                    if (!student.optString("name").isNullOrEmpty()) config.put("name", student.getString("name"))
                    if (!student.optString("enrollmentNumber").isNullOrEmpty()) config.put("enrollmentNumber", student.getString("enrollmentNumber"))
                    if (!student.optString("studentId").isNullOrEmpty()) config.put("studentId", student.getString("studentId"))
                    existingPayload.put("config", config)
                    payloadJson = existingPayload
                }

                if (type !in safeForRegistration) {
                    Log.i(TAG, "Saving $typeStr — will apply after WebSocket connects")
                    saveDeferredCommand(cmd)
                    continue
                }

                val payload: Map<String, Any> = if (payloadJson != null) {
                    val mapType = object : TypeToken<Map<String, Any>>() {}.type
                    gson.fromJson(payloadJson.toString(), mapType)
                } else emptyMap()

                val result = commandHandler.handle(MdmCommand(UUID.randomUUID().toString(), type, payload))
                Log.i(TAG, "$typeStr → ${result.status}: ${result.message}")
            }

        } catch (e: Exception) {
            Log.e(TAG, "Failed to apply policy: ${e.message}")
        }
    }

    private fun saveDeferredCommand(cmd: JSONObject) {
        val existing = prefs.getString(KEY_DEFERRED_COMMANDS, "[]")
        val array = org.json.JSONArray(existing)
        array.put(cmd)
        prefs.edit().putString(KEY_DEFERRED_COMMANDS, array.toString()).apply()
    }

    fun applyDeferredCommands() {
        val json = prefs.getString(KEY_DEFERRED_COMMANDS, "[]") ?: return
        val array = try { org.json.JSONArray(json) } catch (_: Exception) { return }
        if (array.length() == 0) return

        Log.i(TAG, "Applying ${array.length()} deferred commands after WebSocket connect")

        val order = listOf(
            "SET_APP_ALLOWLIST", "SET_LAUNCHER_APPS", "ENABLE_MDM_LAUNCHER", "DISABLE_MDM_LAUNCHER",
            "DISABLE_STATUS_BAR", "DISABLE_VOLUME_BUTTONS", "DISABLE_RECENT_APPS"
        )
        val commands = (0 until array.length()).map { array.getJSONObject(it) }
            .sortedBy { cmd ->
                val idx = order.indexOf(cmd.optString("type"))
                if (idx == -1) 999 else idx
            }

        val handler = Handler(Looper.getMainLooper())
        commands.forEachIndexed { index, cmd ->
            val delayMs = 5000L + (index * 5000L) // 5s, 10s, 15s, 20s...
            handler.postDelayed({
                val typeStr = cmd.optString("type", "")
                val payloadJson = cmd.optJSONObject("payload")
                val type = try { CommandType.valueOf(typeStr) }
                    catch (_: IllegalArgumentException) { return@postDelayed }
                val payload: Map<String, Any> = if (payloadJson != null) {
                    val mapType = object : TypeToken<Map<String, Any>>() {}.type
                    gson.fromJson(payloadJson.toString(), mapType)
                } else emptyMap()
                val result = CommandHandler(context).handle(MdmCommand(UUID.randomUUID().toString(), type, payload))
                Log.i(TAG, "Deferred $typeStr → ${result.status}")

                // Clear after last command
                if (index == commands.lastIndex) {
                    prefs.edit().remove(KEY_DEFERRED_COMMANDS).apply()
                    Log.i(TAG, "All deferred commands applied")
                }
            }, delayMs)
        }
    }

    /**
     * Pushes enrollmentNumber as a managed config restriction to the known
     * student-facing apps so they can silently authenticate via ManagedConfigurations.
     */
    fun pushMdmConfigToApps(enrollmentNumber: String) {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as android.app.admin.DevicePolicyManager
        if (!dpm.isDeviceOwnerApp(context.packageName)) {
            Log.w(TAG, "Not device owner — cannot push MDM config to apps")
            return
        }

        val adminComponent = android.content.ComponentName(context, com.suguna.mdm.admin.MdmDeviceAdminReceiver::class.java)
        val bundle = android.os.Bundle().apply {
            putString("enrollmentNumber", enrollmentNumber)
        }

        TARGET_PACKAGES.forEach { pkg ->
            try {
                dpm.setApplicationRestrictions(adminComponent, pkg, bundle)
                Log.i(TAG, "Pushed enrollmentNumber to $pkg")
            } catch (e: Exception) {
                Log.w(TAG, "Could not push config to $pkg: ${e.message}")
            }
        }
    }

    fun isDeviceRegistered(): Boolean =
        prefs.getString(KEY_ENROLLMENT_NUMBER, null).isNullOrBlank().not()

    fun getEnrollmentNumber(): String? =
        prefs.getString(KEY_ENROLLMENT_NUMBER, null)

    companion object {
        private const val TAG = "StudentEnrollmentManager"
        const val KEY_ENROLLMENT_NUMBER = "enrollment_number"
        const val KEY_DEFERRED_COMMANDS = "deferred_policy_commands"

        val TARGET_PACKAGES = listOf(
            "com.example.suguna_student_app",
            "com.suguna.suguna_assignment_app",
            "com.example.suguna_exam_app"
        )
    }
}
