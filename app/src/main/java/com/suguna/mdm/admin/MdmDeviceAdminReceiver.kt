package com.suguna.mdm.admin

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.suguna.mdm.MainActivity

class MdmDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        // Samsung setup reports an error unless this is called, whatever the management mode
        runCatching { dpm.setProfileEnabled(ComponentName(context, MdmDeviceAdminReceiver::class.java)) }
        runCatching { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w("MdmAdmin", "Setup screen did not open: ${it.javaClass.simpleName}") }
    }
}
