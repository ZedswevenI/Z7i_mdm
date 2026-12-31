package com.z7i.mdm.sync

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.z7i.mdm.core.Mode
import com.z7i.mdm.core.Store
import com.z7i.mdm.manager.DeviceLocationManager
import com.z7i.mdm.service.MdmAccessibilityService
import com.z7i.mdm.service.MdmWebSocketService
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Runs signed commands, each one once. A repeated command only gets the saved answer again. */
class CommandRunner private constructor(private val context: Context) {
    private val store = Store.get(context)
    private val mdm get() = Mdm.get(context)
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun run(envelope: String) {
        val command = store.openCommand(envelope)
        if (command == null) {
            mdm.event("COMMAND_REJECTED", "reason" to "signature")
            return
        }
        val id = command.getString("jti")
        store.commandResult(id)?.let { (status, message) -> return send(id, status, message) }
        if (command.getLong("exp") < mdm.now()) return answer(id, false, "Expired")
        // Remembered before running, so a restart in the middle cannot run it twice
        store.saveCommandResult(id, "FAILURE", "Interrupted")
        try {
            execute(id, command.getString("type"), command.optJSONObject("args") ?: JSONObject())
        } catch (e: Exception) {
            answer(id, false, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun execute(id: String, type: String, args: JSONObject) {
        val enforcer = mdm.enforcer
        val inExam = mdm.state.value.decision.mode == Mode.EXAM
        if (inExam && type in setOf("REBOOT", "CLEAR_APP_DATA", "REQUEST_SCREENSHOT")) return answer(id, false, "Not possible during an exam")
        when (type) {
            "LOCK_SCREEN" -> { enforcer.lockScreen(); answer(id, true, "Screen locked") }
            "GET_DEVICE_INFO" -> answer(id, true, "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${mdm.state.value.decision.mode}")
            "GET_LOCATION" -> main.post { location(id) }
            "REQUEST_SCREENSHOT" -> main.post { screenshot(id) }
            "CLEAR_APP_DATA" -> {
                val app = args.getString("packageName")
                require(app in mdm.state.value.policy?.classroom?.packages.orEmpty()) { "Not one of the approved apps" }
                enforcer.clearData(app) { ok -> answer(id, ok, if (ok) "Data cleared" else "Could not clear the data") }
            }
            "MESSAGE" -> {
                val text = args.getString("text").trim().take(300)
                require(text.isNotEmpty()) { "Empty message" }
                mdm.showMessage(text)
                answer(id, true, "Message shown")
            }
            "END_EXAM" -> mdm.endExam().let { answer(id, it, if (it) "Exam ended" else "No exam is running") }
            "RESET_STUDENT_PIN" -> {
                mdm.pin.reset()
                if (mdm.pin.isLocked(mdm.state.value)) mdm.showHome()
                answer(id, true, "The student chooses a new PIN")
            }
            "REBOOT" -> afterAnswer(id, "Restarting") { enforcer.reboot() }
            "REMOVE_MDM" -> afterAnswer(id, "Tablet released") { enforcer.release() }
            "FACTORY_RESET" -> afterAnswer(id, "Erasing the tablet") { enforcer.wipe() }
            else -> answer(id, false, "Not supported by this app version")
        }
    }

    /** The answer must leave before the tablet restarts or is erased. */
    private fun afterAnswer(id: String, message: String, action: () -> Unit) {
        check(mdm.enforcer.isDeviceOwner) { "The app is not Device Owner" }
        answer(id, true, message)
        main.postDelayed({ try { action() } catch (e: Exception) { answer(id, false, e.message ?: "Failed") } }, 2000)
    }

    private fun answer(id: String, ok: Boolean, message: String) {
        val status = if (ok) "SUCCESS" else "FAILURE"
        store.saveCommandResult(id, status, message)
        send(id, status, message)
    }

    private fun send(id: String, status: String, message: String) =
        MdmWebSocketService.send(JSONObject().put("event", "COMMAND_RESULT").put("commandId", id).put("status", status).put("message", message))

    private fun location(id: String) = DeviceLocationManager(context).getCurrentLocation { l ->
        if (l == null) return@getCurrentLocation answer(id, false, "Location is not available")
        store.saveCommandResult(id, "SUCCESS", "Location sent")
        MdmWebSocketService.send(
            JSONObject().put("event", "LOCATION_RESULT").put("commandId", id).put("latitude", l.latitude).put("longitude", l.longitude).put("accuracy", l.accuracy.toDouble()).put("provider", l.provider ?: "unknown")
        )
    }

    private fun screenshot(id: String) {
        val service = MdmAccessibilityService.instance ?: return answer(id, false, "The screenshot service is not switched on")
        val enforcer = mdm.enforcer
        enforcer.allowCapture(true)
        // Also when Android never answers
        val close = Runnable { mdm.reconcile() }
        main.postDelayed(close, 5000)
        // The windows on the screen need a moment to notice
        main.postDelayed({ capture(id, service) { enforcer.allowCapture(false); main.removeCallbacks(close); mdm.reconcile() } }, 500)
    }

    private fun capture(id: String, service: MdmAccessibilityService, done: () -> Unit) {
        service.captureScreenshot { bitmap ->
            done()
            if (bitmap == null) return@captureScreenshot answer(id, false, service.lastError)
            val image = ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 60, it) }.toByteArray()
            bitmap.recycle()
            store.saveCommandResult(id, "SUCCESS", "Screenshot sent")
            MdmWebSocketService.send(JSONObject().put("event", "SCREENSHOT_RESULT").put("commandId", id).put("image", Base64.encodeToString(image, Base64.NO_WRAP)))
        }
    }

    companion object {
        @Volatile private var instance: CommandRunner? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: CommandRunner(context.applicationContext).also { instance = it } }
    }
}
