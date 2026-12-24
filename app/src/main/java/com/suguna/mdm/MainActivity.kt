package com.suguna.mdm

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.suguna.mdm.databinding.ActivityMainBinding
import com.suguna.mdm.manager.DeviceInfoManager
import com.suguna.mdm.manager.StudentEnrollmentManager
import com.suguna.mdm.service.MdmAccessibilityService
import com.suguna.mdm.service.MdmWebSocketService

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var deviceInfoManager: DeviceInfoManager
    private lateinit var studentEnrollmentManager: StudentEnrollmentManager
    private lateinit var dpm: DevicePolicyManager
    private lateinit var prefs: android.content.SharedPreferences

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val connected = intent.getBooleanExtra(MdmWebSocketService.EXTRA_CONNECTED, false)
            updateConnectionStatus(connected)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        deviceInfoManager = DeviceInfoManager(this)
        studentEnrollmentManager = StudentEnrollmentManager(this)
        prefs = getSharedPreferences(MdmWebSocketService.PREFS_NAME, Context.MODE_PRIVATE)

        setupUI()
        setupEnrollmentUI()
        setupStudentEnrollmentUI()
        setupAccessibilityUI()
        grantLocationPermission()
        disableBatteryOptimisation()

        // Always apply the default URL — update this constant when server changes
        prefs.edit().putString(MdmWebSocketService.KEY_SERVER_URL, MdmWebSocketService.DEFAULT_SERVER_URL).apply()
        safeStartMdmService()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        // ContextCompat.registerReceiver works on all API levels (fix for API < 33 crash)
        ContextCompat.registerReceiver(
            this,
            statusReceiver,
            IntentFilter(MdmWebSocketService.ACTION_STATUS_UPDATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(statusReceiver)
        } catch (e: IllegalArgumentException) {
            // Receiver was not registered — safe to ignore
        }
    }

    private fun setupUI() {
        val savedUrl = prefs.getString(MdmWebSocketService.KEY_SERVER_URL, MdmWebSocketService.DEFAULT_SERVER_URL)
        binding.etServerUrl.setText(savedUrl)

        binding.btnSaveAndConnect.setOnClickListener {
            val url = binding.etServerUrl.text?.toString()?.trim() ?: ""
            if (url.isBlank()) {
                Toast.makeText(this, "Please enter a server URL", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.edit().putString(MdmWebSocketService.KEY_SERVER_URL, url).apply()
            safeRestartMdmService()
            Toast.makeText(this, "Saved. Connecting...", Toast.LENGTH_SHORT).show()

            // Only hide after student has enrolled — keep visible until then
            if (dpm.isDeviceOwnerApp(packageName) && studentEnrollmentManager.isDeviceRegistered()) {
                hideAppIcon()
            }
        }
    }

    private fun setupEnrollmentUI() {
        val isOwner = dpm.isDeviceOwnerApp(packageName)
        binding.cardEnroll.visibility = if (isOwner) View.GONE else View.VISIBLE

        binding.btnPrepareEnroll.setOnClickListener {
            if (!hasWriteSecureSettings()) {
                Toast.makeText(
                    this,
                    "Permission not granted. Run: adb shell pm grant com.suguna.mdm android.permission.WRITE_SECURE_SETTINGS",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            try {
                // Reset provisioning flags so ADB dpm command is allowed
                Settings.Global.putInt(contentResolver, Settings.Global.DEVICE_PROVISIONED, 0)
                Settings.Secure.putInt(contentResolver, "user_setup_complete", 0)

                val cmd = "adb shell dpm set-device-owner com.suguna.mdm/.admin.MdmDeviceAdminReceiver"
                binding.tvAdbCommand.visibility = View.VISIBLE
                binding.tvAdbCommand.text = "✓ Device ready! Now run on your Mac:\n\n$cmd\n\nThen come back to this screen."
                Toast.makeText(this, "Device prepared! Run the ADB command now.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun hasWriteSecureSettings(): Boolean {
        return try {
            Settings.Global.putInt(contentResolver, "mdm_permission_test", 1)
            Settings.Global.putInt(contentResolver, "mdm_permission_test", 0)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun refreshStatus() {
        val isOwner = dpm.isDeviceOwnerApp(packageName)
        binding.tvDeviceOwnerStatus.text = if (isOwner) "Active" else "Not Active"
        binding.tvDeviceOwnerStatus.setTextColor(
            getColor(if (isOwner) R.color.status_active else R.color.status_inactive)
        )
        binding.tvDeviceId.text = deviceInfoManager.getDeviceId().take(12) + "..."

        binding.cardEnroll.visibility = if (isOwner) View.GONE else View.VISIBLE
        binding.cardRemoveMdm.visibility = if (isOwner) View.VISIBLE else View.GONE
        binding.cardStudentEnroll.visibility = if (isOwner) View.VISIBLE else View.GONE

        binding.btnRemoveMdm.setOnClickListener {
            try {
                dpm.clearDeviceOwnerApp(packageName)
                Toast.makeText(this, "MDM removed. You can now uninstall the app.", Toast.LENGTH_LONG).show()
                refreshStatus()
            } catch (e: Exception) {
                Toast.makeText(this, "Failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        // Restore provisioning flags if we just became Device Owner
        if (isOwner) {
            try {
                Settings.Global.putInt(contentResolver, Settings.Global.DEVICE_PROVISIONED, 1)
                Settings.Secure.putInt(contentResolver, "user_setup_complete", 1)
            } catch (_: Exception) {}
        }

        refreshAccessibilityStatus()
    }

    private fun setupStudentEnrollmentUI() {
        val isOwner = dpm.isDeviceOwnerApp(packageName)

        // Always show when Device Owner so re-registration is possible
        binding.cardStudentEnroll.visibility = if (isOwner) View.VISIBLE else View.GONE

        // Pre-fill with existing enrollment number if already registered
        studentEnrollmentManager.getEnrollmentNumber()?.let {
            binding.etEnrollmentNumber.setText(it)
        }

        binding.btnRegisterDevice.setOnClickListener {
            val enrollmentNumber = binding.etEnrollmentNumber.text?.toString()?.trim() ?: ""
            if (enrollmentNumber.isBlank()) {
                Toast.makeText(this, "Enter your enrollment number", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            binding.btnRegisterDevice.isEnabled = false
            binding.btnRegisterDevice.text = "Registering..."

            studentEnrollmentManager.registerDevice(
                enrollmentNumber = enrollmentNumber,
                onSuccess = { studentName, policyName ->
                    runOnUiThread {
                        binding.btnRegisterDevice.isEnabled = true
                        binding.btnRegisterDevice.text = "Register Device"
                        binding.tvStudentName.visibility = View.VISIBLE
                        binding.tvStudentName.text = "✓ Registered: $studentName"
                        val msg = if (policyName != null) "Policy '$policyName' applied" else "No policy assigned"
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        binding.cardStudentEnroll.visibility = View.GONE
                        // Hide app now that student is registered
                        if (dpm.isDeviceOwnerApp(packageName)) {
                            hideAppIcon()
                        }
                    }
                },
                onError = { message ->
                    runOnUiThread {
                        binding.btnRegisterDevice.isEnabled = true
                        binding.btnRegisterDevice.text = "Register Device"
                        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    }
                }
            )
        }
    }

    private fun setupAccessibilityUI() {
        binding.btnEnableAccessibility.setOnClickListener {
            if (dpm.isDeviceOwnerApp(packageName)) {
                enableAccessibilitySilently()
            } else {
                openAccessibilitySettings()
            }
        }
    }

    private fun refreshAccessibilityStatus() {
        val enabled = isAccessibilityServiceEnabled()
        binding.tvAccessibilityStatus.text = if (enabled) "Enabled" else "Disabled"
        binding.tvAccessibilityStatus.setTextColor(
            getColor(if (enabled) R.color.status_active else R.color.status_inactive)
        )
        binding.btnEnableAccessibility.visibility = if (enabled) View.GONE else View.VISIBLE
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        // Android stores the full class name: com.example.pkg/com.example.pkg.service.MyService
        val serviceName = "$packageName/${MdmAccessibilityService::class.java.name}"
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: ""
        return enabled.split(":").any { it.equals(serviceName, ignoreCase = true) }
    }

    private fun enableAccessibilitySilently() {
        val serviceName = "$packageName/${MdmAccessibilityService::class.java.name}"
        val current = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: ""
        val updated = when {
            current.isEmpty() -> serviceName
            current.split(":").any { it.equals(serviceName, ignoreCase = true) } -> current
            else -> "$current:$serviceName"
        }

        // Try direct write first (WRITE_SECURE_SETTINGS is granted in manifest)
        var success = false
        try {
            Settings.Secure.putString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, updated)
            Settings.Secure.putInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            Log.i(TAG, "Accessibility enabled via Settings.Secure.putString")
            success = true
        } catch (e: Exception) {
            Log.w(TAG, "Settings.Secure.putString failed: ${e.message}")
        }

        // Fall back to DPM setSecureSetting if direct write failed
        if (!success) {
            try {
                val adminComponent = ComponentName(this, com.suguna.mdm.admin.MdmDeviceAdminReceiver::class.java)
                dpm.setSecureSetting(adminComponent, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, updated)
                dpm.setSecureSetting(adminComponent, Settings.Secure.ACCESSIBILITY_ENABLED, "1")
                Log.i(TAG, "Accessibility enabled via DPM setSecureSetting")
                success = true
            } catch (e: Exception) {
                Log.e(TAG, "DPM setSecureSetting failed: ${e.message}")
            }
        }

        if (success) {
            Toast.makeText(this, "Accessibility service enabled", Toast.LENGTH_SHORT).show()
            refreshAccessibilityStatus()
        } else {
            Toast.makeText(this, "Auto-enable failed — opening Accessibility Settings", Toast.LENGTH_LONG).show()
            openAccessibilitySettings()
        }
    }

    private fun grantLocationPermission() {
        if (!dpm.isDeviceOwnerApp(packageName)) return
        val adminComponent = ComponentName(this, com.suguna.mdm.admin.MdmDeviceAdminReceiver::class.java)
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).forEach { perm ->
            try {
                dpm.setPermissionGrantState(adminComponent, packageName, perm, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
            } catch (e: Exception) {
                Log.w(TAG, "Could not auto-grant $perm: ${e.message}")
            }
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) {
            Toast.makeText(this, "Open Settings > Accessibility and enable 'Sure MDM Service'", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateConnectionStatus(connected: Boolean) {
        binding.tvConnectionStatus.text = if (connected) "Connected" else "Disconnected"
        binding.tvConnectionStatus.setTextColor(
            getColor(if (connected) R.color.status_active else R.color.status_inactive)
        )
    }

    private fun safeStartMdmService() {
        try {
            startForegroundService(Intent(this, MdmWebSocketService::class.java))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start MDM service: ${e.message}")
        }
    }

    private fun safeRestartMdmService() {
        try {
            stopService(Intent(this, MdmWebSocketService::class.java))
            startForegroundService(Intent(this, MdmWebSocketService::class.java))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to restart MDM service: ${e.message}")
        }
    }

    private fun disableBatteryOptimisation() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Battery optimisation bypass failed: ${e.message}")
        }
    }

    private fun hideAppIcon() {
        try {
            val componentName = ComponentName(this, MainActivity::class.java)
            packageManager.setComponentEnabledSetting(
                componentName,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to hide app icon: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
