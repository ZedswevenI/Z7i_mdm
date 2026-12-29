package com.suguna.mdm.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.suguna.mdm.ui.Display
import java.util.concurrent.Executors

class MdmAccessibilityService : AccessibilityService() {

    // Store the last error for debugging
    var lastError: String = ""
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Display.refresh()
    }

    private val worker by lazy { Executors.newSingleThreadExecutor() }
    private var tint: View? = null

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        showTint()
    }

    /** Reading mode: a see-through amber layer over every app. Touches go straight through it. */
    fun showTint() {
        val color = Display.tint(this)
        val windows = getSystemService(WindowManager::class.java)
        try {
            if (color == Color.TRANSPARENT) {
                tint?.let(windows::removeView)
                tint = null
                return
            }
            tint?.let { it.setBackgroundColor(color); return }
            val layout = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            if (Build.VERSION.SDK_INT >= 30) {
                layout.fitInsetsTypes = 0
                layout.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            val view = View(this).apply { setBackgroundColor(color); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            windows.addView(view, layout)
            tint = view
        } catch (e: RuntimeException) {
            Log.w(TAG, "Reading mode not shown: ${e.javaClass.simpleName}")
        }
    }

    // Used for reading mode and for screenshots that staff ask for. What happens on the screen is not looked at
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        // Interrupted
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        tint?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        tint = null
        instance = null
        Display.refresh()
        return super.onUnbind(intent)
    }

    @android.annotation.SuppressLint("NewApi") // The version is checked first
    fun captureScreenshot(callback: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            lastError = "Device is running Android ${Build.VERSION.SDK_INT}, needs API 30+ (Android 11)"
            Log.e(TAG, lastError)
            callback(null)
            return
        }

        Log.i(TAG, "Taking screenshot...")
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, worker, object : TakeScreenshotCallback {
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
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Too fast — wait a few seconds between screenshots"
                        ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "Android internal error"
                        ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "Accessibility permission not granted"
                        ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "The screen is not available"
                        ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "The app on the screen does not allow screenshots"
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

        var instance: MdmAccessibilityService? = null
            private set

    }
}
