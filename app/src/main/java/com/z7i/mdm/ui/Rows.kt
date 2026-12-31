package com.z7i.mdm.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.z7i.mdm.R
import com.z7i.mdm.databinding.RowCheckBinding

/** One line in a list of facts: icon, title, optional explanation and value. */
fun LinearLayout.addRow(icon: Int, tint: Int, title: String, detail: String? = null, value: String? = null) {
    val row = RowCheckBinding.inflate(LayoutInflater.from(context), this, true)
    row.icon.setImageResource(icon)
    row.icon.imageTintList = ColorStateList.valueOf(context.getColor(tint))
    row.title.text = title
    row.detail.text = detail
    row.detail.isVisible = !detail.isNullOrEmpty()
    row.value.text = value
}

/** Names people understand, for the settings MDM reports. */
fun android.content.Context.controlLabel(key: String): String = when (key) {
    "device.owner" -> getString(R.string.check_managed)
    "apps.allowlist" -> getString(R.string.control_apps)
    "web.allowlist" -> getString(R.string.control_web)
    "kiosk" -> getString(R.string.control_kiosk)
    "capture" -> getString(R.string.control_capture)
    "holdhome" -> getString(R.string.control_assist)
    "camera" -> getString(R.string.control_camera)
    "statusbar" -> getString(R.string.control_statusbar)
    "keyguard" -> getString(R.string.control_keyguard)
    "windowbar" -> getString(R.string.control_windowbar)
    "keyboards" -> getString(R.string.control_keyboards)
    "selfprotection" -> getString(R.string.control_self)
    "messages" -> getString(R.string.control_messages)
    "clock" -> getString(R.string.check_clock)
    "resetprotection" -> getString(R.string.control_frp)
    "usb" -> getString(R.string.control_usb)
    "appconfig" -> getString(R.string.control_config)
    "restrict.no_usb_file_transfer" -> getString(R.string.control_files)
    "restrict.no_physical_media" -> getString(R.string.control_media)
    "restrict.no_factory_reset" -> getString(R.string.control_reset)
    "restrict.no_safe_boot" -> getString(R.string.control_safe)
    "restrict.no_debugging_features" -> getString(R.string.control_debug)
    "restrict.no_config_vpn" -> getString(R.string.control_vpn)
    "restrict.no_create_windows" -> getString(R.string.control_windows)
    "restrict.no_add_user", "restrict.no_add_managed_profile", "restrict.no_user_switch" -> getString(R.string.control_users)
    "restrict.no_install_unknown_sources", "restrict.no_install_unknown_sources_globally" -> getString(R.string.control_unknown)
    "restrict.no_bluetooth", "restrict.no_bluetooth_sharing" -> getString(R.string.control_bluetooth)
    "restrict.no_wifi_direct" -> getString(R.string.control_direct)
    "restrict.no_assist_content", "restrict.no_content_capture", "restrict.no_content_suggestions" -> getString(R.string.control_assist)
    "restrict.no_printing" -> getString(R.string.control_printing)
    else -> getString(R.string.control_other, key.removePrefix("restrict.no_").replace('_', ' '))
}
