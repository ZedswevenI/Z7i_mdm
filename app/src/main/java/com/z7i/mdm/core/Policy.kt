package com.z7i.mdm.core

import org.json.JSONArray
import org.json.JSONObject

data class Student(val name: String, val enrollmentNumber: String, val batch: String = "")

data class Period(val days: Set<Int>, val startMinute: Int, val endMinute: Int)

data class Schedule(val timeZone: String, val periods: List<Period>, val afterHoursPackages: Set<String>)

data class Classroom(
    val kiosk: Boolean,
    val packages: Set<String>,
    /** What the policy says. Not used: students can never take a picture of the screen, see Rules. */
    val blockCapture: Boolean,
    val blockCamera: Boolean,
    val blockBluetooth: Boolean,
    val blockVolume: Boolean,
    val volume: Int?,
    val brightness: Int?,
    val wallpaper: String?,
    val schedule: Schedule?,
    /** Each student protects the tablet with a PIN of their own. */
    val studentPin: Boolean = false
)

data class Exam(
    val id: String,
    val title: String,
    val packageName: String,
    val extraPackages: Set<String>,
    val opensAt: Long,
    val startsAt: Long,
    val endsAt: Long,
    val mandatory: Boolean,
    val appMayFinish: Boolean,
    val minBattery: Int,
    val blockCamera: Boolean,
    val blockBluetooth: Boolean
)

/** An app file the server has checked. Nothing else is ever installed. */
data class Release(val packageName: String, val url: String, val sha256: String, val signerSha256: String, val clearOnUpdate: Boolean = false)

data class Policy(
    val version: Int,
    val student: Student?,
    val locked: Boolean,
    val lockMessage: String,
    val classroom: Classroom,
    val exams: List<Exam>,
    val releases: List<Release>,
    /** Google account ids of the school. After a reset with the hardware buttons only these accounts can set the tablet up again. */
    val resetAccounts: List<String> = emptyList(),
    /** Apps that staff want to start fresh, and when they asked for it. */
    val refreshes: Map<String, Long> = emptyMap(),
    /** Apps that may start the exam lock themselves, when the student begins a paper. */
    val examApps: Set<String> = emptySet()
) {
    companion object {
        const val TYPE = "mdm-policy"

        fun parse(payload: JSONObject): Policy {
            val content = payload.getJSONObject("content")
            val c = content.getJSONObject("classroom")
            val lock = content.getJSONObject("lock")
            return Policy(
                version = payload.getInt("version"),
                student = content.optJSONObject("student")?.let { Student(it.getString("name"), it.getString("enrollmentNumber"), it.optString("batch")) },
                locked = lock.getBoolean("locked"),
                lockMessage = lock.optString("message"),
                classroom = Classroom(
                    kiosk = c.getBoolean("kiosk"),
                    packages = c.getJSONArray("packages").strings().toSet(),
                    blockCapture = c.getBoolean("blockCapture"),
                    blockCamera = c.getBoolean("blockCamera"),
                    blockBluetooth = c.getBoolean("blockBluetooth"),
                    blockVolume = c.getBoolean("blockVolume"),
                    volume = c.intOrNull("volume"),
                    brightness = c.intOrNull("brightness"),
                    wallpaper = if (c.isNull("wallpaper")) null else c.getString("wallpaper"),
                    schedule = c.optJSONObject("schedule")?.let(::schedule),
                    studentPin = c.optBoolean("studentPin", false)
                ),
                exams = content.getJSONArray("exams").objects().map(::exam),
                releases = content.getJSONArray("releases").objects().map {
                    Release(it.getString("package"), it.getString("url"), it.getString("sha256"), it.getString("signerSha256"), it.optBoolean("clearOnUpdate"))
                },
                resetAccounts = content.optJSONArray("resetAccounts")?.strings().orEmpty(),
                refreshes = content.optJSONArray("refreshes")?.objects().orEmpty().associate { it.getString("package") to it.getLong("at") },
                examApps = content.optJSONArray("examApps")?.strings().orEmpty().toSet()
            )
        }

        private fun schedule(o: JSONObject) = Schedule(
            timeZone = o.getString("timeZone"),
            periods = o.getJSONArray("periods").objects().map { p ->
                val days = p.getJSONArray("days")
                Period((0 until days.length()).map(days::getInt).toSet(), minute(p.getString("start")), minute(p.getString("end")))
            },
            afterHoursPackages = o.getJSONArray("afterHoursPackages").strings().toSet()
        )

        private fun exam(o: JSONObject) = Exam(
            id = o.getString("id"),
            title = o.getString("title"),
            packageName = o.getString("package"),
            extraPackages = o.getJSONArray("extraPackages").strings().toSet(),
            opensAt = o.getLong("opensAt"),
            startsAt = o.getLong("startsAt"),
            endsAt = o.getLong("endsAt"),
            mandatory = o.getBoolean("mandatory"),
            appMayFinish = o.getBoolean("appMayFinish"),
            minBattery = o.getInt("minBattery"),
            blockCamera = o.getBoolean("blockCamera"),
            blockBluetooth = o.getBoolean("blockBluetooth")
        )

        private fun minute(text: String): Int = text.split(':').let { (h, m) -> h.toInt() * 60 + m.toInt() }
        private fun JSONObject.intOrNull(name: String): Int? = if (isNull(name)) null else getInt(name)
        private fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)
        private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)
    }
}
