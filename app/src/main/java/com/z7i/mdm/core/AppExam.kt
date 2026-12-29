package com.z7i.mdm.core

import org.json.JSONObject

/**
 * An exam that the exam app started itself. It ends when the app reports the paper as handed in. The planned end is only a
 * safety net, well after the paper's own time, so that a forgotten paper does not lock the tablet for good.
 */
object AppExam {
    private const val EXTRA_MINUTES = 60
    private val RANGE = 90..480

    fun create(id: String, title: String, packageName: String, minutes: Int, now: Long): Exam =
        Exam(id, title.take(120).ifBlank { "Exam" }, packageName, emptySet(), now, now, now + (minutes.coerceIn(0, 480) + EXTRA_MINUTES).coerceIn(RANGE) * 60_000L, false, true, 0, true, true)

    fun toText(e: Exam): String = JSONObject().put("id", e.id).put("title", e.title).put("package", e.packageName).put("startsAt", e.startsAt).put("endsAt", e.endsAt).toString()

    fun parse(text: String?): Exam? = try {
        text?.let(::JSONObject)?.run { Exam(getString("id"), getString("title"), getString("package"), emptySet(), getLong("startsAt"), getLong("startsAt"), getLong("endsAt"), false, true, 0, true, true) }
    } catch (_: org.json.JSONException) {
        null
    }

    /** The policy as the tablet applies it: with the exam that was started here. */
    fun Policy.with(own: Exam?): Policy = if (own == null) this else copy(exams = exams + own)
}
