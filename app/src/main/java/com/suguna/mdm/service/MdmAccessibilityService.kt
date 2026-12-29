package com.suguna.mdm.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.Executors

class MdmAccessibilityService : AccessibilityService() {

    // Store the last error for debugging
    var lastError: String = ""
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    // Only used for screenshots that staff ask for. What happens on the screen is not looked at
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        // Interrupted
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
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

    }
}
