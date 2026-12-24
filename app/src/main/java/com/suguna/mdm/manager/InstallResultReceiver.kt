package com.suguna.mdm.manager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import android.widget.Toast
import com.suguna.mdm.service.MdmWebSocketService
import java.io.File

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
            ?: intent.getStringExtra(AppInstallerManager.EXTRA_TARGET_PACKAGE)
        val label = intent.getStringExtra(AppInstallerManager.EXTRA_APP_LABEL) ?: packageName ?: "App"
        val apkFile = intent.getStringExtra(AppInstallerManager.EXTRA_APK_PATH)?.let { File(it) }

        if (intent.action == AppInstallerManager.ACTION_UNINSTALL_COMPLETE) {
            handleUninstallResult(context, status, message, label, apkFile)
            return
        }

        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                apkFile?.delete()
                Log.i(TAG, "Installation succeeded for $packageName")
                Toast.makeText(context, "$label installed", Toast.LENGTH_LONG).show()
                // A fresh install (after uninstall) has lost its managed config — push it again
                if (packageName in StudentEnrollmentManager.TARGET_PACKAGES) repushEnrollmentConfig(context)
                context.sendBroadcast(
                    Intent(com.suguna.mdm.LauncherActivity.ACTION_REFRESH_LAUNCHER)
                        .setPackage(context.packageName)
                )
            }
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                apkFile?.delete()
                Log.w(TAG, "User action required for $packageName — MDM is not Device Owner?")
                Toast.makeText(context, "$label needs confirmation — MDM is not device owner", Toast.LENGTH_LONG).show()
            }
            else -> {
                Log.e(TAG, "Installation failed for $packageName: status=$status, $message")
                val alreadyRetried = intent.getBooleanExtra(AppInstallerManager.EXTRA_REINSTALL_ATTEMPTED, false)
                val conflictPackage = packageName ?: apkFile?.let { readPackageName(context, it) }

                if (isSignatureMismatch(message) && !alreadyRetried && apkFile?.exists() == true && conflictPackage != null) {
                    Toast.makeText(context, "$label was signed with a different key — replacing it…", Toast.LENGTH_LONG).show()
                    if (!AppInstallerManager(context).uninstallThenReinstall(conflictPackage, apkFile, label)) {
                        apkFile.delete()
                        Toast.makeText(context, "$label: could not remove the old version", Toast.LENGTH_LONG).show()
                    }
                    return
                }

                apkFile?.delete()
                Toast.makeText(context, "$label install failed: ${friendlyReason(status, message)}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun handleUninstallResult(context: Context, status: Int, message: String?, label: String, apkFile: File?) {
        if (status == PackageInstaller.STATUS_SUCCESS && apkFile?.exists() == true) {
            Log.i(TAG, "Old $label removed — reinstalling from ${apkFile.name}")
            if (!AppInstallerManager(context).performSilentInstall(apkFile, label, reinstallAttempted = true)) {
                apkFile.delete()
                Toast.makeText(context, "$label: old version removed but reinstall could not start", Toast.LENGTH_LONG).show()
            }
            return
        }
        apkFile?.delete()
        Log.e(TAG, "Uninstall failed for $label: status=$status, $message")
        Toast.makeText(context, "$label: could not remove the old version (${friendlyReason(status, message)})", Toast.LENGTH_LONG).show()
    }

    private fun repushEnrollmentConfig(context: Context) {
        val enrollment = context.getSharedPreferences(MdmWebSocketService.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(StudentEnrollmentManager.KEY_ENROLLMENT_NUMBER, null)
        if (!enrollment.isNullOrBlank()) StudentEnrollmentManager(context).pushMdmConfigToApps(enrollment)
    }

    private fun readPackageName(context: Context, apkFile: File): String? =
        @Suppress("DEPRECATION")
        context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)?.packageName

    private fun isSignatureMismatch(message: String?): Boolean {
        val raw = message ?: return false
        return raw.contains("UPDATE_INCOMPATIBLE", ignoreCase = true) ||
            raw.contains("signatures do not match", ignoreCase = true)
    }

    private fun friendlyReason(status: Int, message: String?): String {
        val raw = message ?: ""
        return when {
            isSignatureMismatch(raw) ->
                "signed with a different key than the installed app"
            raw.contains("VERSION_DOWNGRADE", ignoreCase = true) ->
                "uploaded build number is lower than the installed one"
            raw.contains("INSUFFICIENT_STORAGE", ignoreCase = true) ||
            status == PackageInstaller.STATUS_FAILURE_STORAGE ->
                "not enough storage"
            raw.contains("MISSING_SPLIT", ignoreCase = true) ->
                "APK is a split bundle, not a full APK"
            status == PackageInstaller.STATUS_FAILURE_BLOCKED ->
                "blocked by a device policy"
            status == PackageInstaller.STATUS_FAILURE_INVALID ->
                "APK file is corrupt or incomplete"
            raw.isNotBlank() -> raw.substringBefore(':').take(60)
            else -> "error $status"
        }
    }

    companion object {
        private const val TAG = "InstallResult"
    }
}
