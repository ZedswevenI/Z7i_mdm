package com.suguna.mdm.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.suguna.mdm.BuildConfig
import com.suguna.mdm.LauncherActivity
import com.suguna.mdm.R
import com.suguna.mdm.core.Store
import com.suguna.mdm.receiver.WatchdogReceiver
import com.suguna.mdm.sync.CommandRunner
import com.suguna.mdm.sync.Mdm
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import kotlin.random.Random

/** Keeps the app running and the server connection open. The tablet stays protected without it. */
class MdmWebSocketService : Service() {
    private lateinit var thread: HandlerThread
    /** Everything about the connection happens on this one thread. */
    private lateinit var handler: Handler
    private lateinit var mdm: Mdm
    private var socket: WebSocket? = null
    private var connected = false
    private var failures = 0
    private val connect = Runnable { openSocket() }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            // Only when the internet really works, not merely when Wi-Fi is joined
            if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) handler.post { if (!connected && failures > 0) { failures = 0; retry(0) } }
        }
    }

    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { intent.data?.schemeSpecificPart?.let(mdm::onPackageChanged) }
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = mdm.onScreenOff()
    }

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        mdm = Mdm.get(this)
        thread = HandlerThread("mdm-connection").apply { start() }
        handler = Handler(thread.looper)
        instance = this
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
        val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package") }
        androidx.core.content.ContextCompat.registerReceiver(this, packages, filter, androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF))
        mdm.reconcile()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        WatchdogReceiver.schedule(this)
        handler.post { if (!connected && socket == null) retry(0) }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        instance = null
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        runCatching { unregisterReceiver(packages) }
        runCatching { unregisterReceiver(screen) }
        handler.post { socket?.cancel(); socket = null }
        thread.quitSafely()
        mdm.setOnline(false)
        super.onDestroy()
    }

    private fun retry(delay: Long) {
        handler.removeCallbacks(connect)
        handler.postDelayed(connect, delay)
    }

    private fun openSocket() {
        val id = Store.get(this).deviceId ?: return
        if (socket != null) return
        val request = try {
            val address = BuildConfig.SERVER_URL.replaceFirst("http", "ws")
            Request.Builder().url("$address/ws/$id").header("Authorization", "Bearer ${mdm.client.token()}").build()
        } catch (e: Exception) {
            return lost(null)
        }
        socket = mdm.client.http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                handler.post {
                    if (webSocket !== socket) return@post
                    connected = true
                    failures = 0
                    mdm.setOnline(true)
                    webSocket.send(JSONObject().put("event", "REGISTER").toString())
                    // Whatever was missed while offline: policy, commands, reports
                    mdm.sync()
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (message.optString("type")) {
                    "SYNC" -> mdm.sync()
                    "COMMAND" -> handler.post { CommandRunner.get(this@MdmWebSocketService).run(message.optString("envelope")) }
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { handler.post { lost(webSocket) } }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (response?.code == 401) mdm.client.forgetToken()
                handler.post { lost(webSocket) }
            }
        })
    }

    private fun lost(which: WebSocket?) {
        if (which !== null && which !== socket) return
        socket = null
        connected = false
        mdm.setOnline(false)
        failures++
        // 5, 10, 20 ... 300 seconds. The random part keeps a whole school from reconnecting in the same second
        val base = minOf(5_000L shl minOf(failures - 1, 6), 300_000L)
        retry(base + Random.nextLong(base / 2 + 1))
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, LauncherActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL).setContentTitle(getString(R.string.notification_title)).setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_shield).setContentIntent(open).setOngoing(true).setPriority(NotificationCompat.PRIORITY_LOW).build()
        // Android 14+ lets Device Owner apps use this type, which has no time limit
        if (Build.VERSION.SDK_INT >= 34) startForeground(1001, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED) else startForeground(1001, notification)
    }

    companion object {
        private const val TAG = "MdmConnection"
        private const val CHANNEL = "mdm_service_channel"
        @Volatile private var instance: MdmWebSocketService? = null

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, MdmWebSocketService::class.java))
            } catch (e: Exception) {
                Log.e(TAG, "Service could not start: ${e.javaClass.simpleName}")
            }
        }

        /** Dropped without a connection: the server asks again, and the saved answer is sent then. */
        fun send(message: JSONObject) { instance?.let { s -> s.handler.post { if (s.connected) s.socket?.send(message.toString()) } } }
    }
}
