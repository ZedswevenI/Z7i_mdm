package com.suguna.mdm.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.suguna.mdm.LauncherActivity
import java.util.concurrent.Executors

class MdmAccessibilityService : AccessibilityService() {

    // Store the last error for debugging
    var lastError: String = ""
        private set

    // Debounce — only report when the foreground app actually changes
    private var lastForegroundPackage: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val info = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPES_ALL_MASK
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        serviceInfo = info
        Log.i(TAG, "Accessibility Service Connected — ready for screenshots")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == lastForegroundPackage) return
        lastForegroundPackage = pkg

        if (isPolicyViolation(pkg)) {
            Log.w(TAG, "Policy violation — foreground app outside allowlist: $pkg")
            MdmWebSocketService.instance?.reportPolicyViolation(pkg)
        }
    }

    /** True if [pkg] is neither our own app, an allowed system surface, nor in the launcher allowlist. */
    private fun isPolicyViolation(pkg: String): Boolean {
        if (pkg == packageName) return false
        if (pkg in ALLOWED_SYSTEM_PACKAGES) return false

        val prefs = getSharedPreferences(LauncherActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val allowedApps = prefs.getStringSet(LauncherActivity.KEY_LAUNCHER_APPS, emptySet()) ?: emptySet()
        return pkg !in allowedApps
    }

    override fun onInterrupt() {
        // Interrupted
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    fun clearRecentApps(onDone: (() -> Unit)? = null) {
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        // Wait for recents animation to finish before searching for the button
        Handler(Looper.getMainLooper()).postDelayed({
            val found = findAndClickClearAll()
            // Whether we found it or not, return to the launcher
            Handler(Looper.getMainLooper()).postDelayed({
                performGlobalAction(GLOBAL_ACTION_HOME)
                onDone?.invoke()
            }, if (found) 400L else 100L)
        }, 600)
    }

    private fun findAndClickClearAll(): Boolean {
        val root = rootInActiveWindow ?: return false

        // Samsung One UI uses different text across versions — try all variants
        val clearTexts = listOf("Clear all", "CLEAR ALL", "Close all", "CLOSE ALL")
        for (text in clearTexts) {
            val nodes = root.findAccessibilityNodeInfosByText(text)
            if (nodes.isNotEmpty()) {
                nodes[0].performAction(AccessibilityNodeInfo.ACTION_CLICK)
                Log.i(TAG, "Cleared recents via text: $text")
                return true
            }
        }

        // Fallback: try Samsung and AOSP view IDs
        val viewIds = listOf(
            "com.samsung.android.recents:id/clear_all_button",
            "com.android.systemui:id/clear_all",
            "com.android.systemui:id/dismiss_all"
        )
        for (id in viewIds) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            if (nodes.isNotEmpty()) {
                nodes[0].performAction(AccessibilityNodeInfo.ACTION_CLICK)
                Log.i(TAG, "Cleared recents via view id: $id")
                return true
            }
        }

        Log.w(TAG, "No recent apps to clear or button not found")
        return false
    }

    fun captureScreenshot(callback: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            lastError = "Device is running Android ${Build.VERSION.SDK_INT}, needs API 30+ (Android 11)"
            Log.e(TAG, lastError)
            callback(null)
            return
        }

        Log.i(TAG, "Taking screenshot...")
        val executor = Executors.newSingleThreadExecutor()

        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    Log.i(TAG, "takeScreenshot onSuccess called")
                    try {
                        val hwBuffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        Log.i(TAG, "HardwareBuffer: ${hwBuffer.width}x${hwBuffer.height}, format=${hwBuffer.format}")

                        // Step 1: Wrap HardwareBuffer into a hardware-backed Bitmap
                        val hardwareBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                        if (hardwareBitmap == null) {
                            lastError = "Bitmap.wrapHardwareBuffer returned null"
                            Log.e(TAG, lastError)
                            hwBuffer.close()
                            callback(null)
                            return
                        }

                        Log.i(TAG, "Hardware bitmap created: ${hardwareBitmap.width}x${hardwareBitmap.height}, config=${hardwareBitmap.config}")

                        // Step 2: Copy hardware bitmap to software ARGB_8888 bitmap
                        val softBitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false)

                        // Clean up hardware resources
                        hardwareBitmap.recycle()
                        hwBuffer.close()

                        if (softBitmap == null) {
                            lastError = "Bitmap.copy to ARGB_8888 returned null"
                            Log.e(TAG, lastError)
                            callback(null)
                            return
                        }

                        Log.i(TAG, "Software bitmap ready: ${softBitmap.width}x${softBitmap.height}")
                        lastError = ""
                        callback(softBitmap)
                    } catch (e: Exception) {
                        lastError = "Processing failed: ${e.message}"
                        Log.e(TAG, lastError, e)
                        callback(null)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    val reason = when (errorCode) {
                        TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Too fast — wait a few seconds between screenshots"
                        TAKE_SCREENSHOT_INTERNAL_ERROR -> "Android internal error"
                        TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "Accessibility permission not granted"
                        TAKE_SCREENSHOT_TIMESTAMP_SAME -> "Duplicate timestamp — try again"
                        else -> "Unknown error code: $errorCode"
                    }
                    lastError = "takeScreenshot failed: $reason (code=$errorCode)"
                    Log.e(TAG, lastError)
                    callback(null)
                }
            })
        } catch (e: Exception) {
            lastError = "takeScreenshot threw exception: ${e.message}"
            Log.e(TAG, lastError, e)
            callback(null)
        }
    }

    companion object {
        private const val TAG = "MdmAccessibility"

        // Error codes from Android source
        private const val TAKE_SCREENSHOT_INTERVAL_TIME_SHORT = 1
        private const val TAKE_SCREENSHOT_INTERNAL_ERROR = 2
        private const val TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS = 3
        private const val TAKE_SCREENSHOT_TIMESTAMP_SAME = 4

        var instance: MdmAccessibilityService? = null
            private set

        // System surfaces that legitimately appear over the launcher — never violations
        private val ALLOWED_SYSTEM_PACKAGES = setOf(
            "android",
            "com.android.systemui"
        )
    }
}
