package com.suguna.mdm.core

import java.time.Instant
import java.time.ZoneId

/** Tells a student to charge in time: the evening before an exam, and again shortly before it. */
data class ChargeReminder(val exam: Exam, val kind: Kind, val battery: Int) {
    enum class Kind { TONIGHT, NOW }

    val key get() = "${exam.id}|$kind"

    companion object {
        private const val EVENING = 18
        private const val SOON = 2 * 3_600_000L
        private const val ENOUGH_TONIGHT = 80

        fun of(exams: List<Exam>, finished: Set<String>, battery: Int, charging: Boolean, now: Long, zone: ZoneId): ChargeReminder? {
            if (charging || battery !in 0..100) return null
            val exam = exams.filter { it.startsAt > now && it.id !in finished }.minByOrNull { it.startsAt } ?: return null
            // Enough to start and to last: a tablet that just passes the check could still run empty
            if (exam.startsAt - now <= SOON) return if (battery < maxOf(40, exam.minBattery + 20)) ChargeReminder(exam, Kind.NOW, battery) else null
            val today = Instant.ofEpochMilli(now).atZone(zone)
            val isTomorrow = Instant.ofEpochMilli(exam.startsAt).atZone(zone).toLocalDate() == today.toLocalDate().plusDays(1)
            return if (isTomorrow && today.hour >= EVENING && battery < ENOUGH_TONIGHT) ChargeReminder(exam, Kind.TONIGHT, battery) else null
        }
    }
}
