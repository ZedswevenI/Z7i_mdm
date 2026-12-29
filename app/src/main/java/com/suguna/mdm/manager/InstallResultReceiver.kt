package com.suguna.mdm.manager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import com.suguna.mdm.sync.Mdm

/** Android's answer to an installation. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val packageName = intent.getStringExtra(AppInstallerManager.EXTRA_PACKAGE) ?: return
        val sha = intent.getStringExtra(AppInstallerManager.EXTRA_SHA) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Mdm.get(context).onInstallResult(packageName, sha, status == PackageInstaller.STATUS_SUCCESS, reason(status))
    }

    private fun reason(status: Int) = when (status) {
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "Signed with a different key, or older than the installed app"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Not made for this tablet"
        PackageInstaller.STATUS_FAILURE_INVALID -> "Damaged file"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Blocked by the tablet"
        PackageInstaller.STATUS_PENDING_USER_ACTION -> "The app is not Device Owner"
        else -> "Android error $status"
    }
}
