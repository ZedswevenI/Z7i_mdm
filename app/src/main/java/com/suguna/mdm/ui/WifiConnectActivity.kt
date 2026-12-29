package com.suguna.mdm.ui

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.suguna.mdm.R
import com.suguna.mdm.admin.MdmDeviceAdminReceiver
import com.suguna.mdm.manager.NetworkManager

class WifiConnectActivity : AppCompatActivity() {

    private val networkManager by lazy { NetworkManager(this) }
    private val wifiManager by lazy { applicationContext.getSystemService(WIFI_SERVICE) as WifiManager }
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var rvNetworks: RecyclerView
    private lateinit var progressScan: ProgressBar
    private lateinit var tvHint: TextView
    private lateinit var tvStatus: TextView
    private lateinit var panelPassword: LinearLayout
    private lateinit var tvPanelSsid: TextView
    private lateinit var etPassword: EditText
    private lateinit var btnTogglePassword: TextView

    private val networks = mutableListOf<WifiNetwork>()
    private lateinit var adapter: WifiNetworkAdapter
    private var selectedSsid: String? = null
    private var passwordVisible = false

    private val scanReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) {
                populateNetworks()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep keyboard from pushing layout — password panel sits above keyboard
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        setContentView(R.layout.activity_wifi_connect)

        rvNetworks     = findViewById(R.id.rvNetworks)
        progressScan   = findViewById(R.id.progressScan)
        tvHint         = findViewById(R.id.tvHint)
        tvStatus       = findViewById(R.id.tvStatus)
        panelPassword  = findViewById(R.id.panelPassword)
        tvPanelSsid    = findViewById(R.id.tvPanelSsid)
        etPassword     = findViewById(R.id.etPassword)
        btnTogglePassword = findViewById(R.id.btnTogglePassword)

        adapter = WifiNetworkAdapter(networks,
            onTap = { network -> onNetworkTapped(network) },
            onLongTap = { network -> onNetworkLongTapped(network) }
        )
        rvNetworks.layoutManager = LinearLayoutManager(this)
        rvNetworks.adapter = adapter

        findViewById<TextView>(R.id.btnBack).setOnClickListener {
            if (panelPassword.visibility == View.VISIBLE) hidePasswordPanel()
            else finish()
        }
        findViewById<TextView>(R.id.btnRefresh).setOnClickListener { startScan() }

        findViewById<TextView>(R.id.btnCancelConnect).setOnClickListener { hidePasswordPanel() }
        findViewById<TextView>(R.id.btnConnect).setOnClickListener { onConnectClicked() }

        btnTogglePassword.setOnClickListener { togglePasswordVisibility() }

        etPassword.setOnEditorActionListener { _, _, _ ->
            onConnectClicked()
            true
        }

        grantLocationPermission()
        registerReceiver(scanReceiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
        startScan()
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(scanReceiver) } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
    }

    override fun onBackPressed() {
        if (panelPassword.visibility == View.VISIBLE) hidePasswordPanel()
        else super.onBackPressed()
    }

    // ── Permissions ─────────────────────────────────────────────────────────

    private fun grantLocationPermission() {
        if (hasLocationPermission()) return
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (!dpm.isDeviceOwnerApp(packageName)) return
        val admin = ComponentName(this, MdmDeviceAdminReceiver::class.java)
        listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .forEach { permission ->
                dpm.setPermissionGrantState(
                    admin, packageName, permission,
                    DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                )
            }
    }

    // ── Scan ────────────────────────────────────────────────────────────────

    private fun startScan() {
        hidePasswordPanel()
        progressScan.visibility = View.VISIBLE
        tvHint.text = "Scanning for networks..."
        tvHint.visibility = View.VISIBLE

        if (!wifiManager.isWifiEnabled) networkManager.setWifiEnabled(true)

        if (!hasLocationPermission()) {
            progressScan.visibility = View.GONE
            tvHint.text = "Location permission required to scan Wi-Fi"
            return
        }

        @Suppress("DEPRECATION")
        wifiManager.startScan()
        populateNetworks()
    }

    private fun populateNetworks() {
        progressScan.visibility = View.GONE
        if (!hasLocationPermission()) return

        val currentSsid = networkManager.getCurrentSsid()
        val results = wifiManager.scanResults
            .filter { it.SSID.isNotBlank() }
            .distinctBy { it.SSID }
            .sortedWith(
                compareByDescending<ScanResult> { it.SSID == currentSsid }
                    .thenByDescending { it.level }
            )

        networks.clear()
        networks.addAll(results.map { r ->
            WifiNetwork(
                ssid       = r.SSID,
                level      = WifiManager.calculateSignalLevel(r.level, 4),
                secured    = isSecured(r),
                wpa3Only   = r.capabilities.contains("SAE") && !r.capabilities.contains("PSK"),
                enterprise = r.capabilities.contains("EAP"),
                connected  = r.SSID == currentSsid
            )
        })
        adapter.notifyDataSetChanged()

        tvHint.visibility = if (networks.isEmpty()) View.VISIBLE else View.GONE
        if (networks.isEmpty()) tvHint.text = "No networks found. Tap ↻ to scan again."
    }

    // ── Network tap ─────────────────────────────────────────────────────────

    private fun onNetworkTapped(network: WifiNetwork) {
        if (network.connected) {
            showStatus("Already connected to ${network.ssid}", "#4CAF50")
            return
        }
        if (network.enterprise) {
            showStatus("${network.ssid} needs a username — not supported yet", "#FFC107")
            return
        }
        if (network.secured) {
            showPasswordPanel(network.ssid)
        } else {
            initiateConnect(network.ssid, null)
        }
    }

    private fun onNetworkLongTapped(network: WifiNetwork) {
        if (!networkManager.isSavedNetwork(network.ssid)) {
            showStatus("${network.ssid} isn't a saved network", "#FFC107")
            return
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Forget network?")
            .setMessage("\"${network.ssid}\" will be removed from saved networks.")
            .setPositiveButton("Forget") { _, _ -> forgetNetwork(network.ssid) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun forgetNetwork(ssid: String) {
        val wasConnected = ssid == networkManager.getCurrentSsid()
        val ok = networkManager.forgetNetwork(ssid)
        if (ok) {
            showStatus("Forgot $ssid", "#4CAF50")
            if (wasConnected) startScan() else populateNetworks()
        } else {
            showStatus("Could not forget $ssid", "#F44336")
        }
    }

    // ── Password panel ───────────────────────────────────────────────────────

    private fun showPasswordPanel(ssid: String) {
        selectedSsid = ssid
        tvPanelSsid.text = ssid
        etPassword.setText("")
        passwordVisible = false
        etPassword.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        btnTogglePassword.text = "👁"

        panelPassword.visibility = View.VISIBLE
        etPassword.requestFocus()
        showKeyboard()
    }

    private fun hidePasswordPanel() {
        selectedSsid = null
        panelPassword.visibility = View.GONE
        hideKeyboard()
    }

    private fun togglePasswordVisibility() {
        passwordVisible = !passwordVisible
        val pos = etPassword.selectionEnd
        if (passwordVisible) {
            etPassword.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            btnTogglePassword.text = "🙈"
        } else {
            etPassword.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            btnTogglePassword.text = "👁"
        }
        etPassword.setSelection(pos.coerceAtLeast(0))
    }

    private fun onConnectClicked() {
        val ssid = selectedSsid ?: return
        val password = etPassword.text.toString() // spaces can be part of a Wi-Fi password
        if (password.isEmpty()) {
            etPassword.error = "Enter password"
            return
        }
        hidePasswordPanel()
        initiateConnect(ssid, password)
    }

    // ── Connect + status polling ─────────────────────────────────────────────

    private fun initiateConnect(ssid: String, password: String?) {
        showStatus("Connecting to $ssid…", "#FFC107")
        val ok = networkManager.connectWifi(ssid, password, networks.any { it.ssid == ssid && it.wpa3Only })
        if (!ok) {
            showStatus("Could not initiate connection — ensure Device Owner", "#F44336")
            return
        }
        pollStatus(ssid, attempts = 0)
    }

    private fun pollStatus(ssid: String, attempts: Int) {
        handler.postDelayed({
            val current = networkManager.getCurrentSsid()
            when {
                current == ssid -> {
                    showStatus("Connected to $ssid ✓", "#4CAF50")
                    populateNetworks()
                }
                attempts >= MAX_POLL_ATTEMPTS -> {
                    showStatus("Could not connect to $ssid — wrong password?", "#F44336")
                }
                else -> pollStatus(ssid, attempts + 1)
            }
        }, POLL_INTERVAL_MS)
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private fun showStatus(message: String, colorHex: String) {
        val color = android.graphics.Color.parseColor(colorHex)
        tvStatus.text = message
        tvStatus.setTextColor(color)
        tvStatus.setBackgroundColor(android.graphics.Color.argb(30,
            android.graphics.Color.red(color),
            android.graphics.Color.green(color),
            android.graphics.Color.blue(color)))
        tvStatus.visibility = View.VISIBLE
    }

    private fun hasLocationPermission() =
        ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    private fun isSecured(r: ScanResult) =
        r.capabilities.contains("WEP") || r.capabilities.contains("WPA") ||
                r.capabilities.contains("PSK") || r.capabilities.contains("SAE") || r.capabilities.contains("EAP")

    private fun showKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(etPassword, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(etPassword.windowToken, 0)
    }

    // ── Data + Adapter ───────────────────────────────────────────────────────

    data class WifiNetwork(
        val ssid: String,
        val level: Int,
        val secured: Boolean,
        val wpa3Only: Boolean,
        val enterprise: Boolean,
        val connected: Boolean
    )

    inner class WifiNetworkAdapter(
        private val items: List<WifiNetwork>,
        private val onTap: (WifiNetwork) -> Unit,
        private val onLongTap: (WifiNetwork) -> Unit
    ) : RecyclerView.Adapter<WifiNetworkAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvBars: TextView      = view.findViewById(R.id.tvSignalIcon)
            val tvSsid: TextView      = view.findViewById(R.id.tvSsid)
            val tvMeta: TextView      = view.findViewById(R.id.tvMeta)
            val tvTag: TextView       = view.findViewById(R.id.tvConnected)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context)
                .inflate(R.layout.item_wifi_network, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val n = items[position]
            holder.tvSsid.text = n.ssid
            holder.tvBars.text = bars(n.level)
            holder.tvMeta.text = "${if (n.secured) "Secured" else "Open"} · ${signalLabel(n.level)}"
            holder.tvTag.visibility = if (n.connected) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener { onTap(n) }
            holder.itemView.setOnLongClickListener { onLongTap(n); true }
        }

        private fun bars(level: Int) = when (level) {
            4 -> "▂▄▆█"
            3 -> "▂▄▆·"
            2 -> "▂▄··"
            1 -> "▂···"
            else -> "····"
        }

        private fun signalLabel(level: Int) = when (level) {
            4 -> "Excellent"
            3 -> "Good"
            2 -> "Fair"
            1 -> "Weak"
            else -> "No signal"
        }
    }

    companion object {
        private const val POLL_INTERVAL_MS = 1500L
        private const val MAX_POLL_ATTEMPTS = 12
    }
}
