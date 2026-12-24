package com.suguna.mdm.model

data class MdmCommand(
    val commandId: String,
    val type: CommandType,
    val payload: Map<String, Any> = emptyMap()
)

data class CommandResult(
    val commandId: String,
    val deviceId: String,
    val status: ResultStatus,
    val message: String
)

data class DeviceRegistration(
    val deviceId: String,
    val deviceName: String,
    val model: String,
    val manufacturer: String,
    val androidVersion: String,
    val serialNumber: String
)

enum class CommandType {
    // Network
    ENABLE_WIFI,
    DISABLE_WIFI,
    CONNECT_WIFI,            // payload: { "ssid": "NetworkName", "password": "pass" }
    ENABLE_MOBILE_DATA,
    DISABLE_MOBILE_DATA,

    // UI Restrictions
    ENABLE_STATUS_BAR,
    DISABLE_STATUS_BAR,

    // App control
    SET_APP_ALLOWLIST,       // payload: { "packages": ["com.example.app"] }
    ENABLE_APP,              // payload: { "packageName": "com.example.app" }
    DISABLE_APP,             // payload: { "packageName": "com.example.app" }
    CLEAR_APP_ALLOWLIST,
    SET_APP_CONFIG,          // payload: { "packages": ["com.example.app"], "config": {"key": "value"} }
    CLEAR_APP_DATA,          // payload: { "packageName": "com.example.app" }
    INSTALL_APP,             // payload: { "url": "https://example.com/app.apk" }

    // Device
    LOCK_SCREEN,
    GET_DEVICE_INFO,
    REBOOT,
    REQUEST_SCREENSHOT,

    // Security restrictions
    BLOCK_USB_DEBUGGING,
    ALLOW_USB_DEBUGGING,
    BLOCK_FACTORY_RESET,
    ALLOW_FACTORY_RESET,
    BLOCK_SAFE_BOOT,
    ALLOW_SAFE_BOOT,
    BLOCK_APP_STORES,
    ALLOW_APP_STORES,

    // Hardware & UI Controls
    DISABLE_RECENT_APPS,
    ENABLE_RECENT_APPS,
    DISABLE_VOLUME_BUTTONS,
    ENABLE_VOLUME_BUTTONS,
    SET_VOLUME,              // payload: { "level": 50 }
    SET_BRIGHTNESS,          // payload: { "level": 50 }

    // MDM removal
    REMOVE_MDM,   // Clears Device Owner — app becomes normal and uninstallable
    FACTORY_RESET, // Wipes the device completely (use with caution)

    // Bulk app visibility
//    HIDE_ALL_APPS,  // Hides all apps except essential system + MDM
//    SHOW_ALL_APPS,  // Un-hides all previously hidden apps

    // Custom launcher
    SET_LAUNCHER_APPS,      // payload: {"packages": ["com.whatsapp", ...]}
    ENABLE_MDM_LAUNCHER,    // Force MDM app as default home screen
    DISABLE_MDM_LAUNCHER,   // Restore stock launcher

    // Location
    GET_LOCATION,           // Returns current GPS/network location

    // Display
    SET_WALLPAPER,          // payload: { "url": "https://..." }

    // Storage
    CLEAR_DOWNLOADS         // Deletes all cached APKs and wallpaper from cacheDir
}

enum class ResultStatus {
    SUCCESS,
    FAILURE,
    REQUIRES_DEVICE_OWNER
}
