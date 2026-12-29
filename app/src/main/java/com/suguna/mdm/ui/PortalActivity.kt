package com.suguna.mdm.ui

import android.annotation.SuppressLint
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import com.suguna.mdm.R

/**
 * The sign-in page of a public Wi-Fi. Runs in its own process and is tied to that one network. It exists only while Android
 * reports a sign-in page, closes itself as soon as the internet works, and after ten minutes in any case.
 */
class PortalActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var network: Network
    private var page: WebView? = null
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }

    private val watch = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) { if (n == network && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) finish() }
        override fun onLost(n: Network) { if (n == network) finish() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        val given: Network? = intent.getParcelableExtra(NETWORK)
        val needed = given != null && connectivity.getNetworkCapabilities(given)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true
        if (!needed || !connectivity.bindProcessToNetwork(given)) return finish()
        network = given!!
        setContentView(R.layout.activity_portal)
        findViewById<TextView>(R.id.barTitle).setText(R.string.portal_title)
        findViewById<View>(R.id.back).setOnClickListener { finish() }
        if (Build.VERSION.SDK_INT >= 28) runCatching { WebView.setDataDirectorySuffix("portal") }
        page = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setGeolocationEnabled(false)
            webViewClient = object : WebViewClient() {
                // Web pages only: no other apps, files or phone numbers
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme !in setOf("http", "https")
                override fun onPageFinished(view: WebView, url: String) = connectivity.reportNetworkConnectivity(network, true)
            }
            loadUrl(PROBE)
        }
        findViewById<FrameLayout>(R.id.page).addView(page)
        findViewById<View>(R.id.action).setOnClickListener { page?.reload() }
        onBackPressedDispatcher.addCallback(this) { page?.takeIf { it.canGoBack() }?.goBack() ?: finish() }
        connectivity.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), watch)
        handler.postDelayed(::finish, 10 * 60_000L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        page?.let {
            runCatching { connectivity.unregisterNetworkCallback(watch) }
            CookieManager.getInstance().removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
            it.clearCache(true)
            it.destroy()
        }
        connectivity.bindProcessToNetwork(null)
        super.onDestroy()
    }

    companion object {
        const val NETWORK = "network"
        /** An address without encryption, which a sign-in page can redirect. */
        private const val PROBE = "http://connectivitycheck.gstatic.com/generate_204"
    }
}
