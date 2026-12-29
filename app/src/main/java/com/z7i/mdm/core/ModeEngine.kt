package com.z7i.mdm.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

enum class Mode {
    UNASSIGNED, CLASSROOM, AFTER_HOURS, EXAM_READY, EXAM, LOCKED, MAINTENANCE;

    /** A Wi-Fi sign-in page is a small web browser, and a phone can pretend to need one. So never where the web must stay closed. */
    val allowsSignInPage get() = this != EXAM && this != EXAM_READY && this != LOCKED
}

/** What the tablet remembers about exams. Saved, so a crash or restart changes nothing. */
data class ExamMemory(val enteredId: String? = null, val finishedIds: Set<String> = emptySet())

data class Decision(
    val mode: Mode,
    /** The exam that is running, or that the student may enter now. */
    val exam: Exam? = null,
    /** When the answer may change without any news from the server. */
    val nextChangeAt: Long? = null
)

/** Decides which rules apply. Needs no network: everything comes from the stored policy and the clock. */
object ModeEngine {

    /**
     * [certain] is a time that has surely passed; it is earlier than [now] when the clock could be false. Then nothing gets
     * looser: exams do not end and the time after class does not begin until the server has given the time.
     */
    fun decide(policy: Policy?, memory: ExamMemory, maintenanceUntil: Long, now: Long, certain: Long = now): Decision {
        val times = mutableListOf<Long>()
        if (maintenanceUntil > now) return Decision(Mode.MAINTENANCE, nextChangeAt = maintenanceUntil)
        if (policy == null) return Decision(Mode.UNASSIGNED)

        val open = policy.exams.filter { it.endsAt > certain && it.id !in memory.finishedIds }.sortedBy { it.startsAt }
        open.forEach { times += listOf(it.opensAt, it.startsAt, it.endsAt) }
        policy.classroom.schedule?.let { times += nextBoundary(it, now) }
        val next = times.filter { it > now }.minOrNull()

        if (policy.locked) return Decision(Mode.LOCKED, nextChangeAt = next)
        open.firstOrNull { it.id == memory.enteredId }?.let { return Decision(Mode.EXAM, it, next) }

        val current = open.firstOrNull { it.opensAt <= now }
        if (current != null && current.mandatory && current.startsAt <= now) return Decision(Mode.EXAM_READY, current, next)
        val inClass = certain < now || policy.classroom.schedule?.let { isInPeriod(it, now) } ?: true
        return Decision(if (inClass) Mode.CLASSROOM else Mode.AFTER_HOURS, current, next)
    }

    private fun zone(s: Schedule): ZoneId = runCatching { ZoneId.of(s.timeZone) }.getOrDefault(ZoneId.systemDefault())

    private fun isInPeriod(s: Schedule, now: Long): Boolean {
        val t = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone(s))
        val minute = t.hour * 60 + t.minute
        val today = t.dayOfWeek
        return s.periods.any { p ->
            if (p.startMinute < p.endMinute) today.value in p.days && minute >= p.startMinute && minute < p.endMinute
            // A period that runs past midnight belongs to the day it starts on
            else (today.value in p.days && minute >= p.startMinute) || (yesterday(today).value in p.days && minute < p.endMinute)
        }
    }

    private fun yesterday(day: DayOfWeek) = day.minus(1)

    private fun nextBoundary(s: Schedule, now: Long): List<Long> {
        val start = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone(s)).toLocalDate()
        return (0L..1L).flatMap { d ->
            s.periods.flatMap { listOf(it.startMinute, it.endMinute) }.distinct().map { m ->
                start.plusDays(d).atTime(m / 60, m % 60).atZone(zone(s)).toInstant().toEpochMilli()
            }
        }
    }
}
