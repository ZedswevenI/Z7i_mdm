package com.suguna.mdm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import com.suguna.mdm.admin.MdmDeviceAdminReceiver
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import android.widget.TextView
import com.suguna.mdm.adapter.AppAdapter
import com.suguna.mdm.adapter.LauncherApp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LauncherActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var appAdapter: AppAdapter
    private lateinit var rvApps: RecyclerView
    private lateinit var tvTime: TextView
    private lateinit var tvClockLarge: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvBattery: TextView
    private lateinit var tvStudentName: TextView
    private lateinit var tvStudentId: TextView
    private lateinit var tvFooter: TextView

    private lateinit var btnConnectionStatus: android.widget.ImageButton
    private lateinit var btnInfo: android.widget.ImageButton
    private lateinit var btnClearRecents: android.widget.ImageButton

    // Brightness Control Views
    private lateinit var vBrightnessTouch: View
    private lateinit var llBrightnessIndicator: View
    private lateinit var tvBrightnessPercent: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val clockRunnable = object : Runnable {
        override fun run() {
            updateClock()
            handler.postDelayed(this, 30_000) // update every 30s
        }
    }

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_REFRESH_LAUNCHER -> {
                    Log.i(TAG, "Received launcher refresh broadcast")
                    loadApps()
                }
                ACTION_UPDATE_WALLPAPER -> {
                    applyWallpaper()
                }
                ACTION_DISABLE_RECENTS -> {
                    Log.i(TAG, "Starting LockTask mode to disable recents")
                    try { startLockTask() } catch (e: Exception) { Log.e(TAG, "Failed to start LockTask", e) }
                }
                ACTION_ENABLE_RECENTS -> {
                    Log.i(TAG, "Stopping LockTask mode to enable recents")
                    try { stopLockTask() } catch (e: Exception) { Log.e(TAG, "Failed to stop LockTask", e) }
                }
                com.suguna.mdm.service.MdmWebSocketService.ACTION_STATUS_UPDATE -> {
                    updateConnectionStatus(
                        intent.getBooleanExtra(
                            com.suguna.mdm.service.MdmWebSocketService.EXTRA_CONNECTED, false
                        )
                    )
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Stop any leftover LockTask from before reboot
        try { stopLockTask() } catch (_: Exception) {}
        setContentView(R.layout.activity_launcher)

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

        // Find views
        tvTime = findViewById(R.id.tvTime)
        tvClockLarge = findViewById(R.id.tvClockLarge)
        tvDate = findViewById(R.id.tvDate)
        tvBattery = findViewById(R.id.tvBattery)
        tvStudentName = findViewById(R.id.tvStudentName)
        tvStudentId = findViewById(R.id.tvStudentId)
        rvApps = findViewById(R.id.rvApps)
        tvFooter = findViewById(R.id.tvFooter)
        btnConnectionStatus = findViewById(R.id.btnConnectionStatus)
        btnInfo = findViewById(R.id.btnInfo)
        btnClearRecents = findViewById(R.id.btnClearRecents)
        vBrightnessTouch = findViewById(R.id.vBrightnessTouch)
        llBrightnessIndicator = findViewById(R.id.llBrightnessIndicator)
        tvBrightnessPercent = findViewById(R.id.tvBrightnessPercent)

        // Setup app grid
        appAdapter = AppAdapter(emptyList()) { app -> launchApp(app) }
        rvApps.layoutManager = GridLayoutManager(this, 4)
        rvApps.adapter = appAdapter

        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Exception) { "?" }
        tvFooter.text = "Managed Device · v$version"

        setupBrightnessControl()
        setupWifiButton()
        setupClearRecentsButton()
        setupInfoButton()
        setupConnectionStatusButton()

        loadApps()
        updateClock()
    }

    override fun onResume() {
        super.onResume()
        // Actively dismiss the keyguard so lock screen never blocks the launcher
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            (getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager)
                .requestDismissKeyguard(this, null)
        }
        handler.post(clockRunnable)
        loadApps() // refresh in case list changed while paused

        applyWallpaper()

        val filter = IntentFilter().apply {
            addAction(ACTION_REFRESH_LAUNCHER)
            addAction(ACTION_DISABLE_RECENTS)
            addAction(ACTION_ENABLE_RECENTS)
            addAction(ACTION_UPDATE_WALLPAPER)
            addAction(com.suguna.mdm.service.MdmWebSocketService.ACTION_STATUS_UPDATE)
        }

        // Broadcasts are missed while paused, so sync the dot on return
        updateConnectionStatus(com.suguna.mdm.service.MdmWebSocketService.isSocketConnected)

        ContextCompat.registerReceiver(
            this,
            refreshReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        // Always ensure LockTask is active when MDM launcher is in the foreground.
        com.suguna.mdm.manager.LauncherManager(this).reapplyLockTask()
        // Defer the actual startLockTask() call — calling it synchronously inside
        // onResume() can race the WindowManager before it has fully committed this
        // task as foreground, throwing "Invalid task, not in foreground". That
        // failure was triggering a Home-relaunch loop (system kept re-starting this
        // activity every ~400ms). Posting it lets the resume transition settle
        // first, and we skip the call entirely if we're already locked.
        handler.post {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            if (am.lockTaskModeState == android.app.ActivityManager.LOCK_TASK_MODE_NONE) {
                try {
                    startLockTask()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start LockTask: ${e.message}")
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(clockRunnable)
        try {
            unregisterReceiver(refreshReceiver)
        } catch (_: IllegalArgumentException) {}
    }

    /** Override back press to prevent leaving the launcher. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Do nothing — this IS the home screen
    }

    private fun applyWallpaper() {
        val root = findViewById<View>(R.id.rootLauncher)
        val cacheFile = java.io.File(cacheDir, WALLPAPER_CACHE_FILE)
        if (!cacheFile.exists()) {
            root.setBackgroundColor(android.graphics.Color.parseColor("#1A1A2E"))
            return
        }
        try {
            val screenW = resources.displayMetrics.widthPixels
            val screenH = resources.displayMetrics.heightPixels

            // First pass: read image dimensions without allocating pixels
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(cacheFile.absolutePath, bounds)

            // Downsample to at most 2× screen resolution to avoid OOM
            val sample = maxOf(bounds.outWidth / (screenW * 2), bounds.outHeight / (screenH * 2), 1)
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = android.graphics.BitmapFactory.decodeFile(cacheFile.absolutePath, opts)
                ?: run {
                    Log.w(TAG, "Wallpaper decode returned null (OOM or corrupt)")
                    return
                }

            val scaled = android.graphics.Bitmap.createScaledBitmap(bitmap, screenW, screenH, true)
            if (scaled !== bitmap) bitmap.recycle()

            root.background = android.graphics.drawable.BitmapDrawable(resources, scaled)
            Log.i(TAG, "Wallpaper applied ${screenW}x${screenH} (sample=$sample)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to apply wallpaper: ${e.message}")
        }
    }

    private fun setupWifiButton() {
        findViewById<android.widget.ImageButton>(R.id.btnWifi).setOnClickListener {
            startActivity(
                android.content.Intent(this, com.suguna.mdm.ui.WifiConnectActivity::class.java)
            )
        }
    }

    private fun setupInfoButton() {
        btnInfo.setOnClickListener { showInfoDialog() }
    }

    private fun setupConnectionStatusButton() {
        updateConnectionStatus(com.suguna.mdm.service.MdmWebSocketService.isSocketConnected)
        btnConnectionStatus.setOnClickListener {
            if (!com.suguna.mdm.service.MdmWebSocketService.isSocketConnected) {
                Log.i(TAG, "Manual reconnect triggered from launcher")
                startForegroundService(
                    Intent(this, com.suguna.mdm.service.MdmWebSocketService::class.java)
                )
            }
        }
    }

    private fun updateConnectionStatus(connected: Boolean) {
        val color = if (connected) 0xFF4CAF50.toInt() else 0xFFF44336.toInt()
        btnConnectionStatus.setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN)
        btnConnectionStatus.contentDescription = if (connected) "Online" else "Offline — tap to reconnect"
    }

    private fun showInfoDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_device_info, null)

        // ── Device ID + verification ─────────────────────────────────────────
        val deviceId = com.suguna.mdm.manager.DeviceInfoManager(this).getDeviceId()
        view.findViewById<TextView>(R.id.tvDeviceId).text = deviceId
        val btnVerify = view.findViewById<android.widget.Button>(R.id.btnVerifyDevice)
        val tvVerified = view.findViewById<TextView>(R.id.tvVerifiedBadge)
        fun showVerified(verified: Boolean) {
            btnVerify.visibility = if (verified) View.GONE else View.VISIBLE
            tvVerified.visibility = if (verified) View.VISIBLE else View.GONE
        }
        showVerified(prefs.getBoolean(KEY_DEVICE_VERIFIED, false))
        btnVerify.setOnClickListener {
            btnVerify.isEnabled = false
            btnVerify.text = "Verifying…"
            verifyDevice(deviceId) { success, message ->
                if (success) {
                    prefs.edit().putBoolean(KEY_DEVICE_VERIFIED, true).apply()
                    showVerified(true)
                } else {
                    btnVerify.isEnabled = true
                    btnVerify.text = "Verify"
                }
                android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        // ── Storage ─────────────────────────────────────────────────────────
        val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
        val storageTotal = stat.blockCountLong * stat.blockSizeLong
        val storageFree  = stat.availableBlocksLong * stat.blockSizeLong
        val storageUsed  = storageTotal - storageFree
        val storagePct   = if (storageTotal > 0) (storageUsed * 100 / storageTotal).toInt() else 0

        view.findViewById<android.widget.ProgressBar>(R.id.pbStorage).progress = storagePct
        view.findViewById<android.widget.TextView>(R.id.tvStoragePercent).text = "$storagePct% used"
        view.findViewById<android.widget.TextView>(R.id.tvStorageUsed).text = "Used: ${fmtBytes(storageUsed)}"
        view.findViewById<android.widget.TextView>(R.id.tvStorageFree).text = "Free: ${fmtBytes(storageFree)}"

        // ── RAM ──────────────────────────────────────────────────────────────
        val memInfo = android.app.ActivityManager.MemoryInfo()
        (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(memInfo)
        val ramUsed = memInfo.totalMem - memInfo.availMem
        val ramPct  = if (memInfo.totalMem > 0) (ramUsed * 100 / memInfo.totalMem).toInt() else 0

        view.findViewById<android.widget.ProgressBar>(R.id.pbRam).progress = ramPct
        view.findViewById<android.widget.TextView>(R.id.tvRamPercent).text = "$ramPct% used"
        view.findViewById<android.widget.TextView>(R.id.tvRamUsed).text = "Used: ${fmtBytes(ramUsed)}"
        view.findViewById<android.widget.TextView>(R.id.tvRamFree).text = "Free: ${fmtBytes(memInfo.availMem)}"

        // ── Allowed Apps list ─────────────────────────────────────────────────
        val allowedApps = prefs.getStringSet(KEY_LAUNCHER_APPS, emptySet()) ?: emptySet()
        view.findViewById<android.widget.TextView>(R.id.tvAppsCount).text = "${allowedApps.size} apps"

        val llApps = view.findViewById<android.widget.LinearLayout>(R.id.llAppsList)
        allowedApps.forEach { pkg ->
            val label = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) { pkg }
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                setPadding(14.dp, 10.dp, 14.dp, 10.dp)
            }
            val dot = android.widget.TextView(this).apply {
                text = "•"
                setTextColor(0xFF2962FF.toInt())
                textSize = 14f
                setPadding(0, 0, 10.dp, 0)
            }
            val name = android.widget.TextView(this).apply {
                text = label
                setTextColor(0xFFB0BEC5.toInt())
                textSize = 13f
                layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val pkgTv = android.widget.TextView(this).apply {
                text = pkg.substringAfterLast(".")
                setTextColor(0xFF546E7A.toInt())
                textSize = 11f
            }
            row.addView(dot); row.addView(name); row.addView(pkgTv)
            llApps.addView(row)

            // Divider (skip last)
            if (pkg != allowedApps.last()) {
                val div = android.view.View(this).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1
                    ).also { it.setMargins(14.dp, 0, 14.dp, 0) }
                    setBackgroundColor(0xFF2A2A3E.toInt())
                }
                llApps.addView(div)
            }
        }

        val dialog = android.app.AlertDialog.Builder(this)
            .setView(view)
            .create()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))

        view.findViewById<android.widget.TextView>(R.id.tvDialogClose).setOnClickListener { dialog.dismiss() }

        // ── Button: Update Allowed Apps ───────────────────────────────────────
        view.findViewById<android.widget.Button>(R.id.btnUpdateApps).setOnClickListener {
            val installer = com.suguna.mdm.manager.AppInstallerManager(this)
            val storedJson = prefs.getString(KEY_LAUNCHER_APP_URLS, null)
            val urlMap = if (!storedJson.isNullOrBlank()) {
                try { org.json.JSONObject(storedJson) } catch (_: Exception) { null }
            } else null

            val urlKeys = urlMap?.keys()?.asSequence()?.toList() ?: emptyList()

            if (urlKeys.isNotEmpty()) {
                // Backend sent pkg→url mapping via SET_APP_ALLOWLIST — use it directly
                urlKeys.forEach { pkg ->
                    installer.installIfNewer(urlMap!!.getString(pkg), pkg) { msg ->
                        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                android.widget.Toast.makeText(this, "Checking ${urlKeys.size} app(s) for updates…", android.widget.Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            } else {
                // No stored URL map — download from default S3 URLs and auto-detect package names
                DEFAULT_APP_URL_LIST.forEach { url ->
                    installer.installFromUrl(url) { msg ->
                        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                android.widget.Toast.makeText(this, "Checking ${DEFAULT_APP_URL_LIST.size} app(s) for updates…", android.widget.Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }

        // ── Button: Update MDM ────────────────────────────────────────────────
        view.findViewById<android.widget.Button>(R.id.btnUpdateMdm).setOnClickListener {
            val mdmUrl = prefs.getString(KEY_MDM_UPDATE_URL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_MDM_URL
            com.suguna.mdm.manager.AppInstallerManager(this).installIfNewer(mdmUrl, packageName) { msg ->
                android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
            }
            android.widget.Toast.makeText(this, "Checking for MDM update…", android.widget.Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        // ── Button: Clear Downloads ───────────────────────────────────────────
        view.findViewById<android.widget.Button>(R.id.btnClearDownloads).setOnClickListener {
            val count = clearLauncherDownloads()
            android.widget.Toast.makeText(this, "Cleared $count file(s)", android.widget.Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        // ── Button: Clear App Data ────────────────────────────────────────────
        view.findViewById<android.widget.Button>(R.id.btnClearData).setOnClickListener {
            android.app.AlertDialog.Builder(this)
                .setTitle("Clear App Data?")
                .setMessage("This will reset all data (settings, logins) for ${allowedApps.size} allowed app(s). Cannot be undone.")
                .setPositiveButton("Clear") { _, _ ->
                    clearAllowedAppData(allowedApps)
                    android.widget.Toast.makeText(this, "App data cleared", android.widget.Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        dialog.show()
        // Make the dialog fill most of the screen width
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            (resources.displayMetrics.heightPixels * 0.80).toInt()
        )
    }

    /** Marks this device as verified on the server; [onResult] runs on the main thread. */
    private fun verifyDevice(deviceId: String, onResult: (success: Boolean, message: String) -> Unit) {
        val serverUrl = prefs.getString(com.suguna.mdm.service.MdmWebSocketService.KEY_SERVER_URL, null)
            ?.takeIf { it.isNotBlank() }
            ?: com.suguna.mdm.service.MdmWebSocketService.DEFAULT_SERVER_URL
        val body = org.json.JSONObject().put("deviceId", deviceId).toString()
            .toRequestBody("application/json".toMediaType())
        val request = okhttp3.Request.Builder()
            .url("${serverUrl.trimEnd('/')}/api/mob/device/verify")
            .post(body)
            .build()

        okhttp3.OkHttpClient.Builder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .build()
            .newCall(request)
            .enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    Log.e(TAG, "Device verify failed: ${e.message}")
                    runOnUiThread { onResult(false, "Network error — check your connection") }
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val responseBody = response.use { it.body?.string() ?: "" }
                    val serverMessage = try {
                        org.json.JSONObject(responseBody).optString("message")
                    } catch (_: Exception) { "" }
                    runOnUiThread {
                        if (response.isSuccessful) onResult(true, "Device verified")
                        else onResult(false, serverMessage.ifBlank { "Verification failed" })
                    }
                }
            })
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    private fun clearLauncherDownloads(): Int {
        var count = 0
        cacheDir.listFiles()?.forEach { if (it.delete()) count++ }
        return count
    }

    private fun clearAllowedAppData(allowedApps: Set<String>) {
        val dpm = getSystemService(DevicePolicyManager::class.java)
        if (!dpm.isDeviceOwnerApp(packageName)) return
        val adminComponent = ComponentName(this, MdmDeviceAdminReceiver::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            allowedApps.forEach { pkg ->
                try {
                    dpm.clearApplicationUserData(adminComponent, pkg, mainExecutor) { p, ok ->
                        Log.i(TAG, "Cleared data for $p: $ok")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Could not clear data for $pkg: ${e.message}")
                }
            }
        }
    }

    private fun fmtBytes(bytes: Long): String = when {
        bytes >= 1_073_741_824L -> "%.1f GB".format(bytes / 1_073_741_824.0)
        bytes >= 1_048_576L     -> "%.1f MB".format(bytes / 1_048_576.0)
        else                    -> "%.0f KB".format(bytes / 1024.0)
    }

    private fun setupClearRecentsButton() {
        btnClearRecents.setOnClickListener {
            clearRecentApps()
        }
    }

    private fun clearRecentApps() {
        val service = com.suguna.mdm.service.MdmAccessibilityService.instance
        if (service == null) {
            Log.w(TAG, "Accessibility service not running — cannot clear recents")
            return
        }
        service.clearRecentApps {
            Log.i(TAG, "Recent apps cleared")
        }
    }

    private fun loadApps() {
        val allowedJson = prefs.getStringSet(KEY_LAUNCHER_APPS, null)

        val apps = allowedJson
            ?.mapNotNull { pkg -> resolveApp(pkg) }
            ?.sortedBy { it.label.lowercase() }
            ?: emptyList()

        appAdapter.updateApps(apps)
        Log.i(TAG, "Loaded ${apps.size} launcher apps")

        // Update student info
        val studentName = prefs.getString(KEY_STUDENT_NAME, null)
        val enrollmentNumber = prefs.getString(KEY_ENROLLMENT_NUMBER, null)

        if (!studentName.isNullOrEmpty()) {
            tvStudentName.text = studentName
            tvStudentName.visibility = View.VISIBLE
        } else {
            tvStudentName.visibility = View.GONE
        }

        if (!enrollmentNumber.isNullOrEmpty()) {
            tvStudentId.text = "Enrollment: $enrollmentNumber"
            tvStudentId.visibility = View.VISIBLE
        } else {
            tvStudentId.visibility = View.GONE
        }
    }

    private fun resolveApp(packageName: String): LauncherApp? {
        val pm = packageManager
        // Only resolve apps that are actually installed and have a launch intent
        return try {
            val launchIntent = pm.getLaunchIntentForPackage(packageName) ?: return null
            val appInfo = pm.getApplicationInfo(packageName, 0)
            val label = pm.getApplicationLabel(appInfo).toString()
            val icon = pm.getApplicationIcon(appInfo)
            LauncherApp(packageName, label, icon)
        } catch (_: Exception) {
            Log.w(TAG, "App not installed: $packageName")
            null
        }
    }

    private fun launchApp(app: LauncherApp) {
        val intent = packageManager.getLaunchIntentForPackage(app.packageName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } else {
            Log.w(TAG, "No launch intent for: ${app.packageName}")
        }
    }

    private fun updateClock() {
        val now = Date()
        tvTime.text = SimpleDateFormat("h:mm a", Locale.getDefault()).format(now)
        tvClockLarge.text = SimpleDateFormat("h:mm", Locale.getDefault()).format(now)
        tvDate.text = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(now)

        // Battery
        val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        tvBattery.text = "🔋 $level%"
    }

    private fun setupBrightnessControl() {
        var startY = 0f
        var startBrightness = 0f

        vBrightnessTouch.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startY = event.y
                    startBrightness = window.attributes.screenBrightness
                    if (startBrightness < 0) {
                        try {
                            startBrightness = Settings.System.getInt(
                                contentResolver,
                                Settings.System.SCREEN_BRIGHTNESS
                            ) / 255f
                        } catch (e: Settings.SettingNotFoundException) {
                            startBrightness = 0.5f
                        }
                    }
                    llBrightnessIndicator.visibility = View.VISIBLE
                    updateBrightnessUI(startBrightness)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaY = startY - event.y
                    val screenHeight = resources.displayMetrics.heightPixels
                    val brightnessDelta = deltaY / (screenHeight / 2f)
                    val newBrightness = (startBrightness + brightnessDelta).coerceIn(0.05f, 1f)

                    // Update local window brightness instantly for smooth feedback
                    val lp = window.attributes
                    lp.screenBrightness = newBrightness
                    window.attributes = lp

                    updateBrightnessUI(newBrightness)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Hide indicator
                    llBrightnessIndicator.visibility = View.GONE
                    
                    // Save to system brightness using DevicePolicyManager to persist across apps
                    val finalBrightness = window.attributes.screenBrightness
                    val brightnessInt = (finalBrightness * 255).toInt().coerceIn(10, 255)
                    try {
                        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
                        val admin = ComponentName(this, MdmDeviceAdminReceiver::class.java)
                        
                        if (dpm.isDeviceOwnerApp(packageName)) {
                            // Disable auto-brightness first
                            dpm.setSystemSetting(admin, Settings.System.SCREEN_BRIGHTNESS_MODE, "0")
                            // Set manual brightness
                            dpm.setSystemSetting(admin, Settings.System.SCREEN_BRIGHTNESS, brightnessInt.toString())
                        } else {
                            // Fallback if not device owner but has WRITE_SETTINGS (unlikely in this context, but safe)
                            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, brightnessInt)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to save system brightness", e)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun updateBrightnessUI(brightness: Float) {
        val percent = (brightness * 100).toInt()
        tvBrightnessPercent.text = "$percent%"
    }

    companion object {
        private const val TAG = "LauncherActivity"
        const val PREFS_NAME = "mdm_prefs"
        const val KEY_LAUNCHER_APPS = "launcher_apps"
        const val ACTION_REFRESH_LAUNCHER = "com.suguna.mdm.REFRESH_LAUNCHER"
        const val ACTION_DISABLE_RECENTS = "com.suguna.mdm.ACTION_DISABLE_RECENTS"
        const val ACTION_ENABLE_RECENTS = "com.suguna.mdm.ACTION_ENABLE_RECENTS"
        const val KEY_STUDENT_NAME = "student_name"
        const val KEY_STUDENT_ID = "student_id"
        const val KEY_ENROLLMENT_NUMBER = "enrollment_number"
        const val KEY_LOCK_TASK_ENABLED = "lock_task_enabled"
        const val KEY_LAUNCHER_APP_URLS = "launcher_app_urls"   // JSON: {pkg -> url}
        const val KEY_MDM_UPDATE_URL = "mdm_update_url"
        const val KEY_DEVICE_VERIFIED = "device_verified"
        const val DEFAULT_MDM_URL = "https://z7imobileapps.s3.ap-south-1.amazonaws.com/mdm.apk"
        // Fallback URLs when SET_APP_ALLOWLIST hasn't been sent with appUrl fields.
        // Package names are auto-detected from the downloaded APK metadata.
        val DEFAULT_APP_URL_LIST = listOf(
            "https://z7imobileapps.s3.ap-south-1.amazonaws.com/student.apk",
            "https://z7imobileapps.s3.ap-south-1.amazonaws.com/assignment.apk",
            "https://z7imobileapps.s3.ap-south-1.amazonaws.com/exam.apk"
        )
        const val ACTION_UPDATE_WALLPAPER = "com.suguna.mdm.UPDATE_WALLPAPER"
        const val WALLPAPER_CACHE_FILE = "mdm_wallpaper_cache.jpg"
    }
}
