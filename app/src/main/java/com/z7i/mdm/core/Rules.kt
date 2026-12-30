package com.z7i.mdm.core

import android.app.admin.DevicePolicyManager
import android.os.UserManager

/** The complete wanted state of the tablet. Applying the same rules twice changes nothing. */
data class Rules(
    val mode: Mode,
    /** Only [allowed] apps can run, inside lock task mode. */
    val kiosk: Boolean,
    val allowed: Set<String>,
    /** Websites the managed browser may open. The browser itself is only available if this is not empty. */
    val blockCapture: Boolean,
    val blockCamera: Boolean,
    val restrictions: Set<String>,
    val lockTaskFeatures: Int
) {
    companion object {
        /** Never allowed, whatever a policy says. Browsers that are not in this list are found on the tablet itself. */
        val BROWSERS = setOf(
            "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.android.browser", "com.sec.android.app.sbrowser", "org.mozilla.firefox", "org.mozilla.focus",
            "com.microsoft.emmx", "com.opera.browser", "com.opera.mini.native", "com.brave.browser", "com.duckduckgo.mobile.android", "com.UCMobile.intl", "com.vivaldi.browser", "com.kiwibrowser.browser"
        )

        // Written as text where the constant is newer than the oldest Android version we support
        private const val NO_PRIVATE_DNS = "disallow_config_private_dns"
        private const val NO_CONTENT_CAPTURE = "no_content_capture"
        private const val NO_CONTENT_SUGGESTIONS = "no_content_suggestions"
        private const val NO_PRINTING = "no_printing"
        private const val NO_USER_SWITCH = "no_user_switch"
        private const val NO_ERROR_DIALOGS = "no_system_error_dialogs"
        private const val NO_BLUETOOTH = "no_bluetooth"
        private const val NO_BLUETOOTH_SHARING = "no_bluetooth_sharing"
        private const val NO_WIFI_DIRECT = "no_wifi_direct"
        private const val NO_ASSIST_CONTENT = "no_assist_content"
        private const val NO_UNKNOWN_SOURCES_GLOBALLY = "no_install_unknown_sources_globally"

        /** First Android version that knows a restriction. Older versions report it as unsupported. */
        val SINCE = mapOf(
            NO_PRIVATE_DNS to 29, NO_CONTENT_CAPTURE to 29, NO_CONTENT_SUGGESTIONS to 29, NO_UNKNOWN_SOURCES_GLOBALLY to 29,
            NO_PRINTING to 28, NO_USER_SWITCH to 28, NO_ERROR_DIALOGS to 28, NO_WIFI_DIRECT to 33, NO_ASSIST_CONTENT to 35
        )

        /** Stay on for as long as the tablet is managed, also during staff maintenance. */
        val PERMANENT = setOf(
            UserManager.DISALLOW_FACTORY_RESET,
            UserManager.DISALLOW_SAFE_BOOT,
            UserManager.DISALLOW_ADD_USER,
            UserManager.DISALLOW_ADD_MANAGED_PROFILE,
            NO_USER_SWITCH,
            UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
            NO_UNKNOWN_SOURCES_GLOBALLY
        )

        val STUDENT = PERMANENT + setOf(
            UserManager.DISALLOW_DEBUGGING_FEATURES,
            UserManager.DISALLOW_USB_FILE_TRANSFER,
            UserManager.DISALLOW_MOUNT_PHYSICAL_MEDIA,
            UserManager.DISALLOW_APPS_CONTROL,
            UserManager.DISALLOW_UNINSTALL_APPS,
            UserManager.DISALLOW_CONFIG_DATE_TIME,
            UserManager.DISALLOW_CONFIG_VPN,
            NO_PRIVATE_DNS,
            UserManager.DISALLOW_CONFIG_TETHERING,
            UserManager.DISALLOW_NETWORK_RESET,
            UserManager.DISALLOW_CONFIG_CREDENTIALS,
            UserManager.DISALLOW_MODIFY_ACCOUNTS,
            UserManager.DISALLOW_CREATE_WINDOWS,
            UserManager.DISALLOW_OUTGOING_BEAM,
            NO_BLUETOOTH_SHARING,
            NO_WIFI_DIRECT,
            NO_ASSIST_CONTENT,
            // A SIM card is for the internet only, when the Wi-Fi fails. Emergency calls stay possible
            UserManager.DISALLOW_OUTGOING_CALLS,
            UserManager.DISALLOW_SMS,
            UserManager.DISALLOW_AIRPLANE_MODE,
            // The box "app keeps stopping" has a button that leads to the settings
            NO_ERROR_DIALOGS
        )

        private val EXAM = setOf(NO_CONTENT_CAPTURE, NO_CONTENT_SUGGESTIONS, NO_PRINTING, UserManager.DISALLOW_AUTOFILL)

        // Without SYSTEM_INFO the tablet's own bar stays empty, also when it is pulled down.
        // Without KEYGUARD its swipe screen with widgets stays away; the home screen has its own
        private const val CLASS_FEATURES = DevicePolicyManager.LOCK_TASK_FEATURE_HOME or DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS

        fun of(decision: Decision, policy: Policy?): Rules {
            val room = policy?.classroom
            val exam = decision.exam
            fun rules(kiosk: Boolean, apps: Set<String>, capture: Boolean, camera: Boolean, more: Set<String> = emptySet(), features: Int = CLASS_FEATURES) =
                Rules(decision.mode, kiosk, apps - BROWSERS, capture, camera, STUDENT + more, features)

            fun volume() = if (room?.blockVolume == true) setOf(UserManager.DISALLOW_ADJUST_VOLUME) else emptySet()
            fun bluetooth(block: Boolean) = if (block) setOf(NO_BLUETOOTH) else emptySet()
            return when (decision.mode) {
                Mode.MAINTENANCE -> Rules(decision.mode, false, emptySet(), false, false, PERMANENT, CLASS_FEATURES)
                Mode.UNASSIGNED -> rules(true, emptySet(), capture = false, camera = false)
                Mode.LOCKED -> rules(true, emptySet(), capture = true, camera = true)
                Mode.EXAM_READY -> rules(true, emptySet(), capture = true, camera = exam!!.blockCamera, more = EXAM + bluetooth(exam.blockBluetooth))
                Mode.EXAM -> rules(
                    true, exam!!.extraPackages + exam.packageName, capture = true, camera = exam.blockCamera,
                    // No Home button and no power menu: the only way out is through the exam's own rules
                    more = EXAM + bluetooth(exam.blockBluetooth), features = DevicePolicyManager.LOCK_TASK_FEATURE_NONE
                )
                Mode.CLASSROOM, Mode.AFTER_HOURS -> {
                    val extra = if (decision.mode == Mode.AFTER_HOURS) room!!.schedule!!.afterHoursPackages else emptySet()
                    rules(room!!.kiosk, room.packages + extra, room.blockCapture, room.blockCamera, volume() + bluetooth(room.blockBluetooth))
                }
            }
        }
    }
}
