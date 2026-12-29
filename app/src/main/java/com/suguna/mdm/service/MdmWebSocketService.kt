package com.suguna.mdm.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.suguna.mdm.BuildConfig
import com.suguna.mdm.R
import com.suguna.mdm.handler.CommandHandler
import com.suguna.mdm.manager.StudentEnrollmentManager
import com.suguna.mdm.receiver.WatchdogReceiver
import com.suguna.mdm.manager.DeviceInfoManager
import com.suguna.mdm.model.CommandResult
import com.suguna.mdm.model.CommandType
import com.suguna.mdm.model.MdmCommand
import com.suguna.mdm.service.MdmAccessibilityService
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MdmWebSocketService : Service() {

    private lateinit var prefs: SharedPreferences
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var commandHandler: CommandHandler
    private lateinit var deviceInfoManager: DeviceInfoManager
    private val gson = Gson()

    private var webSocket: WebSocket? = null
    private var isConnected = false
    private var isConnecting = false
    private var isShuttingDown = false
    private var reconnectDelayMs = RECONNECT_DELAY_MIN

    private val locationHandler = Handler(Looper.getMainLooper())
    private val locationRunnable: Runnable = object : Runnable {
        override fun run() {
            pushLocationUpdate()
            locationHandler.postDelayed(this, LOCATION_INTERVAL_MS)
        }
    }

    private val reconnectHandler = Handler(Looper.getMainLooper())
    private val reconnectRunnable = Runnable { connect() }

    private var usbConnected = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Post to main thread — connect() and shared state are not thread-safe
            reconnectHandler.post {
                Log.i(TAG, "Network available — triggering immediate reconnect")
                reconnectHandler.removeCallbacks(reconnectRunnable)
                reconnectDelayMs = RECONNECT_DELAY_MIN
                if (!isConnected && !isConnecting) connect()
            }
        }

        override fun onLost(network: Network) {
            Log.w(TAG, "Network lost — WebSocket will detect via ping timeout")
        }
    }

    private val usbStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_STATE) return
            val connected = intent.getBooleanExtra(EXTRA_USB_CONNECTED, false)
            if (connected && !usbConnected) {
                usbConnected = true
                Log.i(TAG, "USB cable connected — logging activity")
                sendActivityLog(
                    "USB_CONNECT_ATTEMPT",
                    mapOf("configured" to intent.getBooleanExtra(EXTRA_USB_CONFIGURED, false))
                )
            } else if (!connected) {
                usbConnected = false
            }
        }
    }

    companion object {
        // Debug builds use the development server, release builds use production
        const val DEFAULT_SERVER_URL = BuildConfig.SERVER_URL
        const val CHANNEL_ID = "mdm_service_channel"
        const val NOTIFICATION_ID = 1001
        const val RECONNECT_DELAY_MIN = 5_000L
        const val RECONNECT_DELAY_MAX = 60_000L
        const val LOCATION_INTERVAL_MS = 5 * 60 * 1000L  // 5 minutes

        // android.hardware.usb.UsbManager.ACTION_USB_STATE / EXTRA_* are @hide — use raw values
        const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"
        const val EXTRA_USB_CONNECTED = "connected"
        const val EXTRA_USB_CONFIGURED = "configured"
        const val PREFS_NAME = "mdm_prefs"
        const val KEY_SERVER_URL = "server_url"
        private const val TAG = "MdmWebSocketService"

        // Broadcast action to update UI
        const val ACTION_STATUS_UPDATE = "com.suguna.mdm.STATUS_UPDATE"
        const val EXTRA_CONNECTED = "connected"

        var instance: MdmWebSocketService? = null
            private set

        val isSocketConnected: Boolean
            get() = instance?.isConnected == true
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        commandHandler = CommandHandler(this)
        deviceInfoManager = DeviceInfoManager(this)
        okHttpClient = OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)   // detect dead connections faster
            .connectTimeout(15, TimeUnit.SECONDS) // more time on slow networks
            .readTimeout(0, TimeUnit.SECONDS)     // 0 = infinite (WebSocket must stay open)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        createNotificationChannel()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }

        ContextCompat.registerReceiver(
            this,
            usbStateReceiver,
            IntentFilter(ACTION_USB_STATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        cm.registerNetworkCallback(request, networkCallback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Watchdog re-triggers this every 2 min — reset backoff so a stuck
        // 60s delay doesn't keep the device disconnected between watchdog kicks.
        if (!isConnected && !isConnecting) {
            reconnectHandler.removeCallbacks(reconnectRunnable)
            reconnectDelayMs = RECONNECT_DELAY_MIN
            connect()
        }
        WatchdogReceiver.schedule(this)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isShuttingDown = true
        instance = null
        locationHandler.removeCallbacks(locationRunnable)
        reconnectHandler.removeCallbacks(reconnectRunnable)
        try {
            unregisterReceiver(usbStateReceiver)
        } catch (_: IllegalArgumentException) {}
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {}
        webSocket?.close(1000, "Service stopped")
        okHttpClient.dispatcher.executorService.shutdown()
        super.onDestroy()
    }

    private fun connect() {
        val serverUrl = prefs.getString(KEY_SERVER_URL, null)
        if (serverUrl.isNullOrBlank()) {
            Log.w(TAG, "No server URL configured — waiting")
            return
        }

        isConnecting = true
        webSocket?.close(1000, "Reconnecting")
        webSocket = null
        reconnectHandler.removeCallbacks(reconnectRunnable)

        val deviceId = deviceInfoManager.getDeviceId()
        val wsUrl = "${serverUrl.trimEnd('/')}/ws/$deviceId"

        Log.i(TAG, "Connecting to $wsUrl")

        val request = Request.Builder().url(wsUrl).build()
        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {

            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "WebSocket connected")
                isConnecting = false
                isConnected = true
                reconnectDelayMs = RECONNECT_DELAY_MIN
                broadcastStatus(true)
                sendRegistration(webSocket)
                StudentEnrollmentManager(this@MdmWebSocketService).applyDeferredCommands()
                locationHandler.removeCallbacks(locationRunnable)
                locationHandler.post(locationRunnable)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                // The text can hold Wi-Fi passwords and student details, so it is never logged
                handleMessage(text, webSocket)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.w(TAG, "WebSocket closing: $reason")
                webSocket.close(1000, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== this@MdmWebSocketService.webSocket) return
                Log.e(TAG, "WebSocket failure: ${t.message}")
                isConnecting = false
                isConnected = false
                broadcastStatus(false)
                locationHandler.removeCallbacks(locationRunnable)
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== this@MdmWebSocketService.webSocket) return
                Log.w(TAG, "WebSocket closed: code=$code reason=$reason")
                isConnecting = false
                isConnected = false
                broadcastStatus(false)
                locationHandler.removeCallbacks(locationRunnable)
                // Always reconnect — server may legitimately close with 1000 (idle timeout, restart)
                // Only skip if WE are shutting down the service
                if (!isShuttingDown) scheduleReconnect()
            }
        })
    }

    private fun handleMessage(text: String, webSocket: WebSocket) {
        try {
            val json = JSONObject(text)
            val typeStr = json.optString("type", "")

            if (typeStr == "POLICY_PUSH") {
                handlePolicyPush(json.optJSONObject("payload"), webSocket)
                return
            }

            val commandId = json.optString("commandId", "")
            val payloadJson = json.optJSONObject("payload")

            val type = try {
                CommandType.valueOf(typeStr)
            } catch (e: IllegalArgumentException) {
                Log.e(TAG, "Unknown command type: $typeStr")
                sendResult(webSocket, CommandResult(commandId, deviceInfoManager.getDeviceId(), com.suguna.mdm.model.ResultStatus.FAILURE, "Not supported by this app version"))
                return
            }

            val payload: Map<String, Any> = if (payloadJson != null) {
                val mapType = object : TypeToken<Map<String, Any>>() {}.type
                gson.fromJson(payloadJson.toString(), mapType)
            } else emptyMap()

            val command = MdmCommand(commandId, type, payload)

            when (type) {
                CommandType.REQUEST_SCREENSHOT -> handleScreenshotRequest(commandId, webSocket)
                CommandType.GET_LOCATION -> handleLocationRequest(commandId, webSocket)
                else -> {
                    val result = commandHandler.handle(command)
                    sendResult(webSocket, result)
                }
            }

        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse message: ${e.message}")
        }
    }

    private fun handlePolicyPush(payloadJson: JSONObject?, webSocket: WebSocket) {
        if (payloadJson == null) {
            Log.w(TAG, "POLICY_PUSH: missing payload")
            return
        }

        Log.i(TAG, "POLICY_PUSH received — applying via policy flow")

        // Clear launcher apps — the new policy is the source of truth.
        // SET_APP_ALLOWLIST will repopulate if present; otherwise launcher shows clean.
        val launcherPrefs = getSharedPreferences(
            com.suguna.mdm.LauncherActivity.PREFS_NAME, android.content.Context.MODE_PRIVATE
        )
        launcherPrefs.edit().remove(com.suguna.mdm.LauncherActivity.KEY_LAUNCHER_APPS).apply()
        sendBroadcast(
            android.content.Intent(com.suguna.mdm.LauncherActivity.ACTION_REFRESH_LAUNCHER)
                .setPackage(packageName)
        )

        val enrollmentManager = StudentEnrollmentManager(this)
        enrollmentManager.applyPolicy(payloadJson)
        enrollmentManager.applyDeferredCommands()

        // Re-push enrollment number to all apps after policy update
        val enrollmentNo = enrollmentManager.getEnrollmentNumber()
        if (!enrollmentNo.isNullOrBlank()) {
            enrollmentManager.pushMdmConfigToApps(enrollmentNo)
        }
    }

    private fun handleScreenshotRequest(commandId: String, webSocket: WebSocket) {
        val service = MdmAccessibilityService.instance
        if (service == null) {
            sendResult(webSocket, CommandResult(commandId, deviceInfoManager.getDeviceId(), com.suguna.mdm.model.ResultStatus.FAILURE, "Accessibility Service not enabled by user"))
            return
        }

        service.captureScreenshot { bitmap ->
            if (bitmap != null) {
                try {
                    val stream = java.io.ByteArrayOutputStream()
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 60, stream)
                    val base64Image = android.util.Base64.encodeToString(stream.toByteArray(), android.util.Base64.NO_WRAP)
                    
                    val json = JSONObject().apply {
                        put("event", "SCREENSHOT_RESULT")
                        put("commandId", commandId)
                        put("deviceId", deviceInfoManager.getDeviceId())
                        put("image", base64Image)
                    }
                    webSocket.send(json.toString())
                    Log.i(TAG, "Screenshot sent for command $commandId")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to encode screenshot", e)
                    sendResult(webSocket, CommandResult(commandId, deviceInfoManager.getDeviceId(), com.suguna.mdm.model.ResultStatus.FAILURE, "Failed to encode screenshot"))
                } finally {
                    bitmap.recycle()
                }
            } else {
                val errorDetail = service.lastError.ifEmpty { "Unknown failure" }
                sendResult(webSocket, CommandResult(commandId, deviceInfoManager.getDeviceId(), com.suguna.mdm.model.ResultStatus.FAILURE, "Screenshot failed: $errorDetail"))
            }
        }
    }

    private fun pushLocationUpdate() {
        val ws = webSocket ?: return
        if (!isConnected) return
        val locationManager = com.suguna.mdm.manager.DeviceLocationManager(this)
        locationManager.getCurrentLocation { location ->
            if (location != null) {
                val json = JSONObject().apply {
                    put("event", "LOCATION_UPDATE")
                    put("deviceId", deviceInfoManager.getDeviceId())
                    put("latitude", location.latitude)
                    put("longitude", location.longitude)
                    put("accuracy", location.accuracy)
                    put("provider", location.provider ?: "unknown")
                    put("mdmVersion", deviceInfoManager.getMdmVersion())
                }
                ws.send(json.toString())
                Log.i(TAG, "Periodic location pushed")
            } else {
                Log.w(TAG, "Periodic location push skipped — location unavailable")
            }
        }
    }

    private fun handleLocationRequest(commandId: String, webSocket: WebSocket) {
        val locationManager = com.suguna.mdm.manager.DeviceLocationManager(this)
        locationManager.getCurrentLocation { location ->
            if (location != null) {
                val json = JSONObject().apply {
                    put("event", "LOCATION_RESULT")
                    put("commandId", commandId)
                    put("deviceId", deviceInfoManager.getDeviceId())
                    put("latitude", location.latitude)
                    put("longitude", location.longitude)
                    put("accuracy", location.accuracy)
                    put("provider", location.provider ?: "unknown")
                }
                webSocket.send(json.toString())
                Log.i(TAG, "Location sent for command $commandId")
            } else {
                sendResult(webSocket, CommandResult(commandId, deviceInfoManager.getDeviceId(), com.suguna.mdm.model.ResultStatus.FAILURE, "Location unavailable — check GPS/permission"))
            }
        }
    }

    private fun sendRegistration(webSocket: WebSocket) {
        val info = deviceInfoManager.getDeviceInfo()
        val json = JSONObject(info as Map<*, *>)
        json.put("event", "REGISTER")
        webSocket.send(json.toString())
        Log.i(TAG, "Registration sent")
    }

    /** Called by [MdmAccessibilityService] when the foreground app is outside the launcher allowlist. */
    fun reportPolicyViolation(packageName: String) {
        sendActivityLog("POLICY_VIOLATION", mapOf("packageName" to packageName, "reason" to "UNAUTHORIZED_APP_OPENED"))
    }

    private fun sendActivityLog(activityType: String, meta: Map<String, Any> = emptyMap()) {
        val ws = webSocket ?: return
        if (!isConnected) return
        val json = JSONObject().apply {
            put("event", "ACTIVITY_LOG")
            put("deviceId", deviceInfoManager.getDeviceId())
            put("activityType", activityType)
            put("meta", JSONObject(meta))
        }
        ws.send(json.toString())
        Log.i(TAG, "Activity log sent: $activityType")
    }

    private fun sendResult(webSocket: WebSocket, result: CommandResult) {
        val json = JSONObject().apply {
            put("event", "COMMAND_RESULT")
            put("commandId", result.commandId)
            put("deviceId", result.deviceId)
            put("status", result.status.name)
            put("message", result.message)
        }
        webSocket.send(json.toString())
        Log.d(TAG, "Result sent: ${result.status} — ${result.message}")
    }

    private fun scheduleReconnect() {
        reconnectHandler.removeCallbacks(reconnectRunnable)
        Log.i(TAG, "Reconnecting in ${reconnectDelayMs}ms")
        reconnectHandler.postDelayed(reconnectRunnable, reconnectDelayMs)
        // Double AFTER scheduling so the current wait uses the current delay,
        // and the next failure uses the doubled one (5s → 10s → 20s → 40s → 60s).
        reconnectDelayMs = minOf(reconnectDelayMs * 2, RECONNECT_DELAY_MAX)
    }

    private fun broadcastStatus(connected: Boolean) {
        val intent = Intent(ACTION_STATUS_UPDATE).apply {
            putExtra(EXTRA_CONNECTED, connected)
            setPackage(packageName)  // explicit — required on Android 14+ for RECEIVER_NOT_EXPORTED
        }
        sendBroadcast(intent)
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }
}
