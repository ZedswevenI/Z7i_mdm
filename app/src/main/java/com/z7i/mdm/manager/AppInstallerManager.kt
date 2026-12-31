package com.z7i.mdm.manager

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import com.z7i.mdm.core.Release
import com.z7i.mdm.core.Store
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Base64

/**
 * Installs exactly the files staff have checked on the server. The file's SHA-256 comes in the signed policy,
 * so a changed or swapped download is never installed, whatever address it came from.
 */
class AppInstallerManager(private val context: Context, private val http: OkHttpClient, private val pauseMs: Long = 3000) {
    private val pm = context.packageManager
    private val store = Store.get(context)
    private val folder = File(context.cacheDir, "apps").apply { mkdirs() }

    /** SHA-256 of the installed app file, or null. Read again only after an update. */
    fun installedSha(packageName: String): String? = try {
        val info = pm.getPackageInfo(packageName, 0)
        val source = info.applicationInfo?.sourceDir ?: throw PackageManager.NameNotFoundException()
        val key = "sha_$packageName"
        val saved = store.applied(key)?.split('|')
        if (saved?.get(0) == info.lastUpdateTime.toString()) saved[1]
        else File(source).inputStream().use(::sha256).also { store.setApplied(key, "${info.lastUpdateTime}|$it") }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun needsInstall(r: Release): Boolean = installedSha(r.packageName) != r.sha256 && !waiting(r)

    /** Named after its content, so that the first half of one version is never continued with another. */
    private fun fileOf(r: Release) = File(folder, "${r.packageName}-${r.sha256.take(16)}.apk")

    /** Unfinished downloads of these stay, everything else goes. */
    fun keepOnly(releases: List<Release>) {
        val keep = releases.map(::fileOf).toSet()
        folder.listFiles().orEmpty().filter { it !in keep }.forEach { it.delete() }
    }

    /** Downloads, checks and hands the file to Android. Returns what went wrong, or null. The result arrives in [InstallResultReceiver]. */
    fun install(r: Release, stillAllowed: () -> Boolean): String? {
        val file = fileOf(r)
        val problem = try {
            if (!download(r.url, file, stillAllowed)) return POSTPONED
            when {
                file.inputStream().use(::sha256) != r.sha256 -> "The file is not the one staff checked"
                archivePackage(file) != r.packageName -> "The file contains a different app"
                // The download can take minutes, and an exam may have begun
                !stillAllowed() -> return POSTPONED
                else -> { giveTime(r); commit(r, file); null }
            }
        } catch (e: IOException) {
            // What has arrived stays, and the rest is fetched soon
            store.setApplied("fail_${r.packageName}", "${r.sha256}|0|${System.currentTimeMillis() + SOON_MS}")
            return NO_DOWNLOAD
        } catch (e: Exception) {
            "Installation failed: ${e.javaClass.simpleName}"
        }
        file.delete()
        if (problem != null) failed(r.packageName, r.sha256)
        return problem
    }

    /** Android needs a moment to install. The next check must not download the same file again meanwhile. */
    private fun giveTime(r: Release) {
        val count = store.applied("fail_${r.packageName}")?.split('|')?.takeIf { it[0] == r.sha256 }?.get(1) ?: "0"
        store.setApplied("fail_${r.packageName}", "${r.sha256}|$count|${System.currentTimeMillis() + SOON_MS}")
    }

    /** Waits longer after each failure, so a broken file does not use up data and battery. */
    fun failed(packageName: String, sha: String) {
        val count = store.applied("fail_$packageName")?.split('|')?.takeIf { it[0] == sha }?.get(1)?.toInt() ?: 0
        val minutes = minOf(5L shl minOf(count, 8), 720L)
        store.setApplied("fail_$packageName", "$sha|${count + 1}|${System.currentTimeMillis() + minutes * 60_000}")
    }

    fun succeeded(packageName: String) = store.setApplied("fail_$packageName", null)

    private fun waiting(r: Release): Boolean =
        store.applied("fail_${r.packageName}")?.split('|')?.let { it[0] == r.sha256 && System.currentTimeMillis() < it[2].toLong() } ?: false

    /**
     * Goes on where it was interrupted: in a room full of new tablets the Wi-Fi drops often, and starting again would never end.
     * Gives up after some tries that brought nothing. False when an exam has begun.
     */
    private fun download(url: String, file: File, stillAllowed: () -> Boolean): Boolean {
        require(url.startsWith("https://")) { "Not https" }
        var inVain = 0
        while (true) {
            if (!stillAllowed()) return false
            val have = file.length()
            try {
                val request = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
                http.newCall(request).execute().use { response ->
                    // Already complete, or the file on the server is another one now. The check of its content decides
                    if (response.code == 416) return true
                    val body = response.body
                    if (!response.isSuccessful || body == null) throw IOException("HTTP ${response.code}")
                    if (body.contentLength() > folder.usableSpace / 2) throw IOException("Not enough storage")
                    java.io.FileOutputStream(file, response.code == 206).use { body.byteStream().copyTo(it) }
                }
                return true
            } catch (e: IOException) {
                inVain = if (file.length() > have) 0 else inVain + 1
                if (inVain >= TRIES) throw e
                Thread.sleep(pauseMs * (inVain + 1))
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun archivePackage(file: File) = pm.getPackageArchiveInfo(file.absolutePath, 0)?.packageName

    private fun commit(r: Release, file: File) {
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(r.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(context, InstallResultReceiver::class.java).putExtra(EXTRA_PACKAGE, r.packageName).putExtra(EXTRA_SHA, r.sha256)
                // Android adds the result to this intent, so it has to be mutable. It can only reach our own receiver
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest())
    }

    companion object {
        const val POSTPONED = "postponed"
        const val NO_DOWNLOAD = "Download failed"
        const val SOON_MS = 60_000L
        private const val TRIES = 5
        const val EXTRA_PACKAGE = "mdm_package"
        const val EXTRA_SHA = "mdm_sha"
    }
}
