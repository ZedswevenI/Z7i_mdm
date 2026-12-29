package com.z7i.mdm.core

/** Decides whether an app's data has to be deleted once, so that it shows nothing old. */
object AppRefresh {
    /** What is known about the app on this tablet. [doneAt] and [doneSha] describe the last refresh. */
    data class Facts(val firstInstalled: Long, val lastUpdated: Long, val installedSha: String?, val doneAt: Long, val doneSha: String?, val otherStudentBefore: Boolean = false)

    enum class Reason { STAFF, UPDATE, NEW_STUDENT }

    fun due(requestedAt: Long?, clearOnUpdate: Boolean, f: Facts): Reason? = when {
        // The apps are still signed in as the student who had the tablet before
        f.otherStudentBefore -> Reason.NEW_STUDENT
        // An app that was installed after the request has nothing old
        requestedAt != null && requestedAt > maxOf(f.doneAt, f.firstInstalled) -> Reason.STAFF
        clearOnUpdate && f.installedSha != null && f.doneSha != null && f.doneSha != f.installedSha && f.lastUpdated > f.firstInstalled -> Reason.UPDATE
        else -> null
    }

    /** Not before or in an exam: the student may already have signed in. */
    fun allowed(decision: Decision, policy: Policy, now: Long): Boolean =
        (decision.mode == Mode.CLASSROOM || decision.mode == Mode.AFTER_HOURS) && decision.exam == null &&
            policy.exams.none { it.startsAt - now in -(it.endsAt - it.startsAt)..QUIET_MS }

    private const val QUIET_MS = 30 * 60_000L
}
