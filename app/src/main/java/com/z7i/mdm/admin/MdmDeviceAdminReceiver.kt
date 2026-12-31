package com.z7i.mdm.admin

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import com.z7i.mdm.MainActivity
import com.z7i.mdm.core.Store

class MdmDeviceAdminReceiver : DeviceAdminReceiver() {

    /** This app has just got control by cable. If its screen was closed meanwhile, it opens again and joins the school. */
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != DevicePolicyManager.ACTION_DEVICE_OWNER_CHANGED) return
        val store = Store.get(context)
        val owner = context.getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(context.packageName)
        if (owner && !store.isEnrolled && store.pendingToken != null) open(context)
    }

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        // Samsung setup reports an error unless this is called, whatever the management mode
        runCatching { dpm.setProfileEnabled(ComponentName(context, MdmDeviceAdminReceiver::class.java)) }
        open(context)
    }

    private fun open(context: Context) {
        runCatching { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
            .onFailure { Log.w("MdmAdmin", "Setup screen did not open: ${it.javaClass.simpleName}") }
    }
}
