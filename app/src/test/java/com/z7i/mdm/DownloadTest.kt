package com.z7i.mdm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.z7i.mdm.core.Release
import com.z7i.mdm.core.Store
import com.z7i.mdm.manager.AppInstallerManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

/** Many new tablets on one Wi-Fi: the connection breaks again and again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val content = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private fun sha(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(b))
    private val release = Release("com.example.app", "https://files.test/app.apk", sha(content), "signer")
    private val asked = mutableListOf<String?>()
    private val folder = File(app.cacheDir, "apps")

    @Before fun fresh() { Store::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null) }

    /** Sends at most [atOnce] bytes, then the connection breaks. [ranges] false: a server that always starts at the beginning. */
    private fun server(atOnce: Int, ranges: Boolean = true) = OkHttpClient.Builder().addInterceptor { chain ->
        val range = chain.request().header("Range").also { asked += it }
        val from = if (ranges) range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0 else 0
        val rest = content.copyOfRange(from.coerceAtMost(content.size), content.size)
        val source = object : ForwardingSource(Buffer().write(rest)) {
            var sent = 0L
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (sent >= atOnce) throw IOException("Wi-Fi gone")
                return super.read(sink, minOf(byteCount, atOnce - sent)).also { if (it > 0) sent += it }
            }
        }
        val body = object : ResponseBody() { override fun contentType() = "application/octet-stream".toMediaType(); override fun contentLength() = rest.size.toLong(); override fun source() = source.buffer() }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (from > 0) 206 else 200).message("OK").body(body).build()
    }.build()

    private fun manager(http: OkHttpClient) = AppInstallerManager(app, http, pauseMs = 0)
    private val part get() = folder.listFiles().orEmpty().singleOrNull()

    @Test fun `it goes on where it was interrupted`() {
        // The bytes are no real app. That it says so proves that the whole file arrived and its content was right
        assertEquals("The file contains a different app", manager(server(70_000)).install(release) { true })
        assertEquals(5, asked.size)
        assertEquals(listOf(null, "bytes=70000-", "bytes=140000-", "bytes=210000-", "bytes=280000-"), asked)
        assertNull("nothing is left behind", part)
    }

    @Test fun `without a connection it keeps what it has and tries again within a minute`() {
        val m = manager(server(0))
        folder.mkdirs(); File(folder, "com.example.app-${release.sha256.take(16)}.apk").writeBytes(content.copyOf(100_000)); File(folder, "old.apk").writeBytes(content)
        val other = Release("com.example.other", release.url, release.sha256, "signer")
        m.keepOnly(listOf(release, other))
        assertEquals(AppInstallerManager.NO_DOWNLOAD, m.install(release) { true })
        assertEquals(AppInstallerManager.NO_DOWNLOAD, m.install(other) { true })
        assertEquals("the first third stays although another app was next, old files go", 100_000L, folder.listFiles()!!.single { it.name.startsWith("com.example.app-") }.length())
        assertFalse(File(folder, "old.apk").exists())
        assertFalse("not at once", m.needsInstall(release))
        val until = Store.get(app).applied("fail_com.example.app")!!.split('|')[2].toLong() - System.currentTimeMillis()
        assertTrue("$until", until in 30_000..60_000)
        assertEquals("The file contains a different app", manager(server(1_000_000)).install(release) { true })
        assertEquals("bytes=100000-", asked.last())
    }

    @Test fun `a server that cannot continue and a changed file do no harm`() {
        folder.mkdirs(); File(folder, "com.example.app-${release.sha256.take(16)}.apk").writeBytes(ByteArray(50_000))
        assertEquals("starts over", "The file contains a different app", manager(server(1_000_000, ranges = false)).install(release) { true })
        File(folder, "com.example.app-${release.sha256.take(16)}.apk").writeBytes(ByteArray(50_000))
        assertEquals("The file is not the one staff checked", manager(server(1_000_000)).install(release) { true })
        assertNull("so the next try is a clean one", part)
    }

    @Test fun `an exam that begins stops it`() {
        assertEquals(AppInstallerManager.POSTPONED, manager(server(1_000_000)).install(release) { false })
        assertTrue(asked.isEmpty())
    }
}
