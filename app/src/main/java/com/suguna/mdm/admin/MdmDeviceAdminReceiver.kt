package com.suguna.mdm.admin

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log

class MdmDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        Log.i(TAG, "Device admin enabled")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Log.w(TAG, "Device admin disabled")
    }

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        Log.i(TAG, "Provisioning complete")

        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val adminComponent = ComponentName(context, MdmDeviceAdminReceiver::class.java)

        val isDeviceOwner = dpm.isDeviceOwnerApp(context.packageName)
        val isProfileOwner = dpm.isProfileOwnerApp(context.packageName)

        Log.i(TAG, "isDeviceOwner=$isDeviceOwner  isProfileOwner=$isProfileOwner")

        // Samsung REQUIRES setProfileEnabled() to be called during provisioning,
        // otherwise it shows "cannot setup device" regardless of provisioning mode.
        try {
            dpm.setProfileEnabled(adminComponent)
            Log.i(TAG, "setProfileEnabled called successfully")
        } catch (e: Exception) {
            Log.w(TAG, "setProfileEnabled skipped: ${e.message}")
        }

        // Samsung requires the DPC to launch an activity that handles
        // ACTION_PROVISIONING_SUCCESSFUL to complete the setup wizard.
        // Without this the wizard shows "Something went wrong".
        try {
            val intent = Intent("android.app.action.PROVISIONING_SUCCESSFUL")
                .setPackage(context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Log.i(TAG, "Launched PROVISIONING_SUCCESSFUL activity")
        } catch (e: Exception) {
            Log.w(TAG, "PROVISIONING_SUCCESSFUL launch failed, trying launcher: ${e.message}")
            try {
                val launchIntent = context.packageManager
                    .getLaunchIntentForPackage(context.packageName)
                    ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                if (launchIntent != null) {
                    context.startActivity(launchIntent)
                    Log.i(TAG, "Launched MainActivity as fallback")
                }
            } catch (e2: Exception) {
                Log.e(TAG, "Failed to launch any activity: ${e2.message}")
            }
        }
    }

    companion object {
        private const val TAG = "MdmDeviceAdminReceiver"
    }
}
