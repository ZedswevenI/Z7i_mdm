package com.suguna.mdm.manager

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class AppInstallerManager(private val context: Context) {

    companion object {
        private const val TAG = "AppInstallerManager"
        const val ACTION_INSTALL_COMPLETE = "com.suguna.mdm.INSTALL_COMPLETE"
        const val ACTION_UNINSTALL_COMPLETE = "com.suguna.mdm.UNINSTALL_COMPLETE"
        const val EXTRA_APP_LABEL = "app_label"
        const val EXTRA_APK_PATH = "apk_path"
        const val EXTRA_TARGET_PACKAGE = "target_package"
        const val EXTRA_REINSTALL_ATTEMPTED = "reinstall_attempted"
    }

    /**
     * Downloads an APK from the given URL and performs a silent install.
     * @param packageName used to name the cached APK file uniquely, avoiding collisions.
     */
    fun installAppFromUrl(url: String, packageName: String = "unknown"): Boolean {
        thread {
            try {
                Log.i(TAG, "Starting download for $packageName from $url")
                val apkFile = downloadFile(url, packageName) ?: return@thread
                Log.i(TAG, "Download complete: ${apkFile.absolutePath}")
                performSilentInstall(apkFile)
            } catch (e: Exception) {
                Log.e(TAG, "Installation flow failed for $packageName: ${e.message}")
            }
        }
        return true
    }

    /**
     * Downloads APK, checks version against installed build, and installs only if newer.
     * [onResult] is called on the main thread with a human-readable status message.
     */
    fun installIfNewer(url: String, packageName: String, onResult: (String) -> Unit) {
        thread {
            try {
                Log.i(TAG, "Checking update for $packageName")
                val apkFile = downloadFile(url, packageName) ?: run {
                    mainThread { onResult("Download failed for $packageName") }
                    return@thread
                }
                @Suppress("DEPRECATION")
                val apkInfo = context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
                if (apkInfo == null) {
                    apkFile.delete()
                    mainThread { onResult("Could not read APK info for $packageName") }
                    return@thread
                }
                checkVersionAndInstall(apkFile, packageName, apkInfo, onResult)
            } catch (e: Exception) {
                Log.e(TAG, "installIfNewer failed for $packageName: ${e.message}")
                mainThread { onResult("Error: ${e.message}") }
            }
        }
    }

    /**
     * Downloads APK from [url], reads the package name from APK metadata, then
     * version-checks and installs if newer. Use this when the package name is not known
     * ahead of time (e.g. fallback default URLs).
     */
    fun installFromUrl(url: String, onResult: (String) -> Unit) {
        thread {
            try {
                val tempName = "pending_${url.substringAfterLast("/").removeSuffix(".apk")}"
                Log.i(TAG, "Auto-detect install from $url")
                val tempFile = downloadFile(url, tempName) ?: run {
                    mainThread { onResult("Download failed: ${url.substringAfterLast("/")}") }
                    return@thread
                }
                @Suppress("DEPRECATION")
                val apkInfo = context.packageManager.getPackageArchiveInfo(tempFile.absolutePath, 0)
                if (apkInfo == null) {
                    tempFile.delete()
                    mainThread { onResult("Could not read APK: ${url.substringAfterLast("/")}") }
                    return@thread
                }
                val packageName = apkInfo.packageName
                // Rename to <packageName>.apk so future runs reuse the cached file
                val namedFile = File(context.cacheDir, "$packageName.apk")
                if (namedFile.exists()) namedFile.delete()
                tempFile.renameTo(namedFile)
                checkVersionAndInstall(namedFile, packageName, apkInfo, onResult)
            } catch (e: Exception) {
                Log.e(TAG, "installFromUrl failed: ${e.message}")
                mainThread { onResult("Error: ${e.message}") }
            }
        }
    }

    private fun checkVersionAndInstall(
        apkFile: File,
        packageName: String,
        apkInfo: android.content.pm.PackageInfo,
        onResult: (String) -> Unit
    ) {
        val downloadedCode = apkInfo.longVersionCode
        val installedCode = try {
            context.packageManager.getPackageInfo(packageName, 0).longVersionCode
        } catch (_: Exception) { -1L }

        val name = try {
            context.packageManager.getApplicationLabel(
                context.packageManager.getApplicationInfo(packageName, 0)
            ).toString()
        } catch (_: Exception) {
            apkInfo.applicationInfo?.let { ai ->
                ai.sourceDir = apkFile.absolutePath
                ai.publicSourceDir = apkFile.absolutePath
                ai.loadLabel(context.packageManager).toString().takeIf { it != packageName }
            } ?: packageName.substringAfterLast(".").replaceFirstChar { it.uppercase() }
        }
        val installedVer = try {
            context.packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (_: Exception) { "not installed" }

        when {
            installedCode == downloadedCode -> {
                apkFile.delete()
                mainThread { onResult("$name is already up to date (v${apkInfo.versionName})") }
                Log.i(TAG, "$packageName up to date ($installedCode)")
            }
            installedCode > downloadedCode -> {
                apkFile.delete()
                mainThread { onResult("$name: installed v$installedVer is newer than available v${apkInfo.versionName} — skipped") }
                Log.i(TAG, "$packageName installed ($installedCode) > apk ($downloadedCode) — skipped")
            }
            else -> {
                Log.i(TAG, "Updating $packageName: v$installedVer → v${apkInfo.versionName}")
                val started = performSilentInstall(apkFile, name)
                mainThread {
                    onResult(
                        if (started) "Installing $name v${apkInfo.versionName}…"
                        else "Could not start install for $name — see device log"
                    )
                }
            }
        }
    }

    private fun mainThread(block: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post(block)
    }

    private fun downloadFile(urlStr: String, packageName: String): File? {
        return try {
            val url = URL(urlStr)
            val connection = url.openConnection() as HttpURLConnection
            connection.connect()

            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                Log.e(TAG, "Server returned HTTP ${connection.responseCode}")
                return null
            }

            val file = File(context.cacheDir, "${packageName}.apk")
            if (file.exists()) file.delete()

            val input = BufferedInputStream(connection.inputStream)
            val output = FileOutputStream(file)

            val data = ByteArray(1024)
            var count: Int
            while (input.read(data).also { count = it } != -1) {
                output.write(data, 0, count)
            }

            output.flush()
            output.close()
            input.close()
            file
        } catch (e: Exception) {
            Log.e(TAG, "Download failed: ${e.message}")
            null
        }
    }

    /**
     * Silently removes [packageName] (Device Owner needs no confirmation). The result is
     * delivered to [InstallResultReceiver] as ACTION_UNINSTALL_COMPLETE, carrying [apkFile]
     * so the receiver can reinstall the new build once the old one is gone.
     */
    fun uninstallThenReinstall(packageName: String, apkFile: File, label: String): Boolean {
        return try {
            val intent = Intent(context, InstallResultReceiver::class.java).apply {
                action = ACTION_UNINSTALL_COMPLETE
                putExtra(EXTRA_TARGET_PACKAGE, packageName)
                putExtra(EXTRA_APP_LABEL, label)
                putExtra(EXTRA_APK_PATH, apkFile.absolutePath)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                packageName.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            Log.i(TAG, "Uninstalling $packageName before reinstall ($label)")
            context.packageManager.packageInstaller.uninstall(packageName, pendingIntent.intentSender)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Uninstall failed for $packageName: ${e.message}")
            false
        }
    }

    /** Hands the APK to Android's PackageInstaller. Returns false if the session could not even be committed. */
    fun performSilentInstall(
        apkFile: File,
        label: String = apkFile.nameWithoutExtension,
        reinstallAttempted: Boolean = false
    ): Boolean {
        return try {
            val packageInstaller = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }

            val sessionId = packageInstaller.createSession(params)
            val session = packageInstaller.openSession(sessionId)

            val out = session.openWrite("package", 0, apkFile.length())
            val `in` = apkFile.inputStream()
            val buffer = ByteArray(65536)
            var c: Int
            while (`in`.read(buffer).also { c = it } != -1) {
                out.write(buffer, 0, c)
            }
            session.fsync(out)
            `in`.close()
            out.close()

            // Create a pending intent to receive the result
            val intent = Intent(context, InstallResultReceiver::class.java).apply {
                action = ACTION_INSTALL_COMPLETE
                putExtra(EXTRA_APP_LABEL, label)
                putExtra(EXTRA_APK_PATH, apkFile.absolutePath)
                putExtra(EXTRA_REINSTALL_ATTEMPTED, reinstallAttempted)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                sessionId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )

            Log.i(TAG, "Committing installation session $sessionId for $label")
            session.commit(pendingIntent.intentSender)
            session.close()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Silent install failed for $label: ${e.message}")
            false
        }
    }
}
