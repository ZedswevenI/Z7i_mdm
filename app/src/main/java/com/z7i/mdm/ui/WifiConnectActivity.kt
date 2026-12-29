package com.z7i.mdm.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.z7i.mdm.R
import com.z7i.mdm.databinding.ActivityWifiConnectBinding
import com.z7i.mdm.databinding.DialogWifiBinding
import com.z7i.mdm.databinding.ItemWifiNetworkBinding
import com.z7i.mdm.manager.Internet
import com.z7i.mdm.manager.NetworkManager
import com.z7i.mdm.manager.Security
import com.z7i.mdm.manager.WifiNetwork

class WifiConnectActivity : AppCompatActivity() {
    private lateinit var views: ActivityWifiConnectBinding
    private lateinit var wifi: NetworkManager
    private val handler = Handler(Looper.getMainLooper())
    private var items = emptyList<WifiNetwork>()

    /** The attempt in progress. */
    private class Attempt(val name: String, /** Number of a newly added network, to remove it again if it does not work. */ val added: Int?)
    private var attempt: Attempt? = null
    private val giveUp = Runnable { failed() }

    private val results = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) { views.progress.isInvisible = attempt == null; refresh() } }
    private val changes = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) { handler.post { refresh() } }
        override fun onLost(network: Network) { handler.post { refresh() } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Passwords are typed here
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        wifi = NetworkManager(this)
        views = ActivityWifiConnectBinding.inflate(layoutInflater)
        setContentView(views.root)
        findViewById<TextView>(R.id.barTitle).setText(R.string.wifi_title)
        findViewById<android.view.View>(R.id.back).setOnClickListener { finish() }
        findViewById<android.view.View>(R.id.action).setOnClickListener { search() }
        views.networks.layoutManager = LinearLayoutManager(this)
        views.networks.adapter = Adapter()
        views.other.setOnClickListener { ask(null) }
        // A hotspot can pretend to need a sign-in page and show the whole web in it, so staff decide
        views.signIn.setOnClickListener {
            if (mayBrowse()) askStaffCode("wifi", R.string.portal_open) { wifi.wifiNetwork()?.let { startActivity(Intent(this, PortalActivity::class.java).putExtra(PortalActivity.NETWORK, it)) } }
        }
        com.z7i.mdm.sync.Mdm.get(this).enforcer.grantOwnPermissions()
    }

    override fun onStart() {
        super.onStart()
        androidx.core.content.ContextCompat.registerReceiver(this, results, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        val request = android.net.NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, changes)
        runCatching { wifi.ensureOn() }
        search()
    }

    override fun onStop() {
        unregisterReceiver(results)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(changes)
        handler.removeCallbacksAndMessages(null)
        super.onStop()
    }

    private fun mayBrowse() = com.z7i.mdm.sync.Mdm.get(this).state.value.decision.mode.allowsSignInPage

    private fun search() {
        val location = getSystemService(LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= 28 && !location.isLocationEnabled) message(getString(R.string.wifi_location))
        // Android allows four searches in two minutes; the last results stay useful
        val started = runCatching { wifi.scan() }.getOrDefault(false)
        views.progress.isInvisible = !started
        if (!started && items.isNotEmpty() && attempt == null) message(getString(R.string.wifi_wait))
        refresh()
    }

    private fun refresh() {
        items = runCatching { wifi.networks() }.getOrDefault(emptyList())
        @Suppress("NotifyDataSetChanged") views.networks.adapter?.notifyDataSetChanged()
        val internet = wifi.internet()
        val current = attempt
        if (current != null && wifi.currentName() == current.name && internet != null) {
            handler.removeCallbacks(giveUp)
            attempt = null
            views.progress.isInvisible = true
        }
        if (attempt != null) return
        views.signIn.isVisible = internet == Internet.SIGN_IN && mayBrowse()
        when (internet) {
            Internet.WORKS -> if (current != null) message(getString(R.string.wifi_ok, current.name))
            Internet.SIGN_IN -> message(getString(if (mayBrowse()) R.string.portal_needed else R.string.portal_blocked))
            Internet.NONE -> message(getString(R.string.wifi_no_internet))
            null -> if (items.isEmpty()) message(getString(if (views.progress.isInvisible) R.string.wifi_none else R.string.wifi_searching)) else if (views.messageText.text == getString(R.string.wifi_none)) views.message.isVisible = false
        }
    }

    private fun message(text: String) { views.message.isVisible = true; views.messageText.text = text }

    private fun tapped(n: WifiNetwork) {
        when {
            n.connected -> refresh()
            n.saved -> connect(n.name) { if (wifi.join(n.name)) null else -1 }
            n.security == Security.OPEN -> connect(n.name) { wifi.add(n.name, Security.OPEN, "") }
            n.security == Security.OLD -> message(getString(R.string.wifi_old))
            n.security == Security.COMPANY && Build.VERSION.SDK_INT < 33 -> message(getString(R.string.wifi_company_unsupported))
            else -> ask(n)
        }
    }

    /** Asks for the password; without a network also for its name, because it may be hidden. */
    private fun ask(n: WifiNetwork?) {
        val form = DialogWifiBinding.inflate(layoutInflater)
        val company = n?.security == Security.COMPANY
        form.nameField.isVisible = n == null
        form.userField.isVisible = company
        val dialog = MaterialAlertDialogBuilder(this).setTitle(n?.name ?: getString(R.string.wifi_other)).setView(form.root)
            .setMessage(if (company) getString(R.string.wifi_trust) else null)
            .setPositiveButton(R.string.wifi_connect, null).setNegativeButton(R.string.cancel, null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        fun submit() {
            // Spaces can belong to a Wi-Fi password, so nothing is trimmed
            val password = form.password.text.toString()
            val name = n?.name ?: form.name.text.toString()
            if (name.isEmpty()) return
            if (!company && password.length < 8 && !(n == null && password.isEmpty())) { form.passwordField.error = getString(R.string.wifi_password_short); return }
            val security = n?.security ?: if (password.isEmpty()) Security.OPEN else Security.PASSWORD
            dialog.dismiss()
            connect(name) { wifi.add(name, security, password, form.user.text.toString(), hidden = n == null) }
        }
        dialog.setOnShowListener { dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() } }
        form.password.setOnEditorActionListener { _, _, _ -> submit(); true }
        dialog.show()
    }

    /** [join] returns the number of an added network, null for a saved one, or -1 if Android refused. */
    private fun connect(name: String, join: () -> Int?) {
        views.signIn.isVisible = false
        message(getString(R.string.wifi_connecting, name))
        views.progress.isInvisible = false
        val id = runCatching(join).getOrDefault(-1)
        attempt = Attempt(name, id)
        handler.removeCallbacks(giveUp)
        if (id == -1) failed() else handler.postDelayed(giveUp, 30_000)
    }

    private fun failed() {
        val a = attempt ?: return
        attempt = null
        // Only the new entry goes; networks that worked before stay saved
        if (a.added != null && a.added != -1) runCatching { wifi.remove(a.added) }
        views.progress.isInvisible = true
        message(getString(R.string.wifi_failed, a.name))
    }

    private fun held(n: WifiNetwork): Boolean {
        if (!n.saved) return false
        MaterialAlertDialogBuilder(this).setTitle(getString(R.string.wifi_forget, n.name)).setPositiveButton(R.string.wifi_forget_button) { _, _ -> runCatching { wifi.forget(n.name) }; refresh() }.setNegativeButton(R.string.cancel, null).show()
        return true
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Holder(ItemWifiNetworkBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun onBindViewHolder(h: Holder, position: Int) {
            val n = items[position]
            h.views.name.text = n.name
            h.views.icon.alpha = listOf(0.4f, 0.6f, 0.8f, 1f)[n.level.coerceIn(0, 3)]
            h.views.icon.imageTintList = getColorStateList(if (n.connected) R.color.accent else R.color.ink)
            h.views.secured.isVisible = n.security != Security.OPEN
            h.views.detail.setText(
                when {
                    n.connected -> R.string.wifi_connected
                    n.saved -> R.string.wifi_saved
                    n.security == Security.OPEN -> R.string.wifi_public
                    n.security == Security.COMPANY -> R.string.wifi_company
                    n.security == Security.OLD -> R.string.wifi_old
                    else -> R.string.wifi_secured
                }
            )
            h.views.root.setOnClickListener { tapped(n) }
            h.views.root.setOnLongClickListener { held(n) }
        }
    }

    private class Holder(val views: ItemWifiNetworkBinding) : RecyclerView.ViewHolder(views.root)
}
