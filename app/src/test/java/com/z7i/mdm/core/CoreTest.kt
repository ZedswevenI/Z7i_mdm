package com.z7i.mdm.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Base64

// Uses Android's own JSON and signature code
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CoreTest {
    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private fun pair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun sign(keys: KeyPair, payload: String, typ: String = Policy.TYPE, alg: String = "ES256"): String {
        val body = b64.encodeToString("""{"alg":"$alg","typ":"$typ"}""".toByteArray()) + "." + b64.encodeToString(payload.toByteArray())
        val der = Signature.getInstance("SHA256withECDSA").run { initSign(keys.private); update(body.toByteArray()); sign() }
        fun number(at: Int): Pair<ByteArray, Int> { val n = der[at + 1].toInt(); return der.copyOfRange(at + 2, at + 2 + n) to at + 2 + n }
        val (r, next) = number(2); val (s, _) = number(next)
        fun fixed(b: ByteArray) = ByteArray(32).also { val x = b.dropWhile { v -> v == 0.toByte() }.toByteArray(); x.copyInto(it, 32 - x.size) }
        return body + "." + b64.encodeToString(fixed(r) + fixed(s))
    }

    @Test fun `only messages signed by the server are opened`() {
        val server = pair()
        repeat(40) { assertNotNull(SignedEnvelope.open(sign(server, """{"n":$it}"""), server.public, Policy.TYPE)) }
        val good = sign(server, """{"n":1}""")
        assertNull("other key", SignedEnvelope.open(sign(pair(), """{"n":1}"""), server.public, Policy.TYPE))
        assertNull("other type", SignedEnvelope.open(good, server.public, "mdm-command"))
        assertNull("other algorithm", SignedEnvelope.open(sign(server, "{}", alg = "none"), server.public, Policy.TYPE))
        val (h, _, s) = good.split('.')
        assertNull("changed content", SignedEnvelope.open("$h.${b64.encodeToString("""{"n":2}""".toByteArray())}.$s", server.public, Policy.TYPE))
        for (bad in listOf("", "a.b", "a.b.c", "$h..", good.dropLast(4))) assertNull(SignedEnvelope.open(bad, server.public, Policy.TYPE))
    }

    @Test fun `a message signed by the real server code is opened`() {
        val lines = javaClass.getResource("/server-envelope.txt")!!.readText().trim().lines()
        val policy = Policy.parse(SignedEnvelope.open(lines[1], SignedEnvelope.publicKey(lines[0]), Policy.TYPE)!!.payload)
        assertEquals(7, policy.version)
        assertEquals("Asha", policy.student!!.name)
        assertEquals(listOf("com.example.exam"), policy.exams.map { it.packageName })
        assertEquals(480, policy.classroom.schedule!!.periods[0].startMinute)
        assertNotNull(RecoveryCode.find(lines[2], "exam", lines[3], lines[4].toLong()))
    }

    private val hour = 3_600_000L
    private val t0 = ZonedDateTime.of(2027, 1, 4, 10, 0, 0, 0, ZoneId.of("Asia/Kolkata")).toInstant().toEpochMilli() // a Monday
    private fun exam(id: String = "e", start: Long = t0, mandatory: Boolean = true) =
        Exam(id, "Maths", "app.exam", setOf("app.calc"), start - 900_000, start, start + 2 * hour, mandatory, true, 20, true, true)
    private fun policy(exams: List<Exam> = emptyList(), locked: Boolean = false, schedule: Schedule? = null, kiosk: Boolean = true) =
        Policy(1, Student("Asha", "260101"), locked, "", Classroom(kiosk, setOf("app.learn"), false, false, false, false, null, null, null, schedule), exams, emptyList())
    private fun mode(p: Policy?, now: Long, memory: ExamMemory = ExamMemory(), maintenance: Long = 0) = ModeEngine.decide(p, memory, maintenance, now)

    @Test fun `an exam opens, is entered, survives and ends by itself`() {
        val p = policy(listOf(exam()))
        assertNull(mode(p, t0 - hour).exam)
        assertEquals(t0 - 900_000, mode(p, t0 - hour).nextChangeAt)
        mode(p, t0 - 600_000).let { assertEquals(Mode.CLASSROOM, it.mode); assertEquals("e", it.exam!!.id); assertEquals(t0, it.nextChangeAt) }
        assertEquals(Mode.EXAM_READY, mode(p, t0).mode)
        val inside = ExamMemory("e")
        assertEquals(Mode.EXAM, mode(p, t0 + hour, inside).mode)
        assertEquals(t0 + 2 * hour, mode(p, t0 + hour, inside).nextChangeAt)
        assertEquals("ends without a server", Mode.CLASSROOM, mode(p, t0 + 2 * hour, inside).mode)
        assertEquals("finished stays finished", Mode.CLASSROOM, mode(p, t0 + hour, ExamMemory("e", setOf("e"))).mode)
        assertEquals("cancelled by staff", Mode.CLASSROOM, mode(policy(), t0 + hour, inside).mode)
        assertEquals(Mode.CLASSROOM, mode(policy(listOf(exam(mandatory = false))), t0 + 1).mode)
    }

    @Test fun `students are told to charge the evening before and shortly before an exam`() {
        val zone = ZoneId.of("Asia/Kolkata") // the exam is on Monday at 10:00
        fun kind(before: Long, battery: Int, charging: Boolean = false, finished: Set<String> = emptySet(), exams: List<Exam> = listOf(exam())) =
            ChargeReminder.of(exams, finished, battery, charging, t0 - before, zone)?.kind
        val evening = 15 * hour // Sunday 19:00
        assertEquals(ChargeReminder.Kind.TONIGHT, kind(evening, 60))
        assertNull("charged", kind(evening, 85))
        assertNull("charging", kind(evening, 20, charging = true))
        assertNull("still afternoon", kind(18 * hour, 20))
        assertNull("two evenings before", kind(evening + 24 * hour, 20))
        assertEquals(ChargeReminder.Kind.NOW, kind(hour, 30))
        assertNull("lasts long enough", kind(hour, 45))
        assertEquals("a strict exam asks for more", ChargeReminder.Kind.NOW, kind(hour, 45, exams = listOf(exam().copy(minBattery = 50))))
        assertNull("already begun", kind(-1, 5))
        assertNull("finished", kind(hour, 5, finished = setOf("e")))
        assertNull("no exam", kind(hour, 5, exams = emptyList()))
        assertNull("battery unknown", kind(hour, Int.MIN_VALUE))
    }

    @Test fun `an exam started by the app locks until it is handed in`() {
        with(AppExam) {
            val own = AppExam.create("app-1", "Physics", "app.exam", 60, t0)
            assertEquals(own, AppExam.parse(AppExam.toText(own)))
            assertNull(AppExam.parse("nonsense"))
            val p = policy().with(own)
            fun at(now: Long, m: ExamMemory) = mode(p, now, m)
            at(t0 + 1, ExamMemory("app-1")).let { assertEquals(Mode.EXAM, it.mode); assertEquals(setOf("app.exam"), Rules.of(it, p).allowed) }
            assertEquals("time over, not handed in", Mode.EXAM, at(t0 + 90 * 60_000, ExamMemory("app-1")).mode)
            assertEquals("handed in", Mode.CLASSROOM, at(t0 + 1, ExamMemory(null, setOf("app-1"))).mode)
            assertEquals("forgotten", Mode.CLASSROOM, at(t0 + 121 * 60_000, ExamMemory("app-1")).mode)
            assertEquals("a lock by the school comes first", Mode.LOCKED, mode(policy(locked = true).with(own), t0 + 1, ExamMemory("app-1")).mode)
            assertEquals(480, (AppExam.create("x", "", "a", 9999, 0).endsAt / 60_000).toInt())
        }
    }

    @Test fun `app data is deleted once, when staff ask or after an update`() {
        fun facts(first: Long = 100, last: Long = 100, sha: String? = "new", doneAt: Long = 0, doneSha: String? = null) = AppRefresh.Facts(first, last, sha, doneAt, doneSha)
        assertEquals(AppRefresh.Reason.STAFF, AppRefresh.due(200, false, facts()))
        assertNull("only once", AppRefresh.due(200, false, facts(doneAt = 200)))
        assertEquals("asked again", AppRefresh.Reason.STAFF, AppRefresh.due(300, false, facts(doneAt = 200)))
        assertNull("installed later, nothing old", AppRefresh.due(200, false, facts(first = 250, last = 250)))
        assertEquals(AppRefresh.Reason.UPDATE, AppRefresh.due(null, true, facts(last = 150, doneSha = "old")))
        assertNull("not switched on", AppRefresh.due(null, false, facts(last = 150, doneSha = "old")))
        assertNull("same version", AppRefresh.due(null, true, facts(last = 150, doneSha = "new")))
        assertNull("first installation", AppRefresh.due(null, true, facts()))
        assertEquals("another student", AppRefresh.Reason.NEW_STUDENT, AppRefresh.due(null, false, facts(doneAt = 900).copy(otherStudentBefore = true)))
        val p = policy(listOf(exam()))
        assertTrue(AppRefresh.allowed(mode(p, t0 - hour), p, t0 - hour))
        for (at in listOf(t0 - 20 * 60_000, t0 + 1, t0 + hour)) assertFalse("exam near $at", AppRefresh.allowed(mode(p, at), p, at))
        assertFalse(AppRefresh.allowed(mode(policy(locked = true), t0), policy(locked = true), t0))
    }

    @Test fun `a false time after a restart loosens nothing`() {
        val night = Schedule("Asia/Kolkata", listOf(Period(setOf(1), 540, 960)), setOf("app.game"))
        val p = policy(listOf(exam()), schedule = night)
        val lastKnown = t0 + hour; val pretended = t0 + 12 * hour
        assertEquals("an exam goes on", Mode.EXAM, ModeEngine.decide(p, ExamMemory("e"), 0, pretended, lastKnown).mode)
        assertEquals("and cannot be skipped", Mode.EXAM_READY, ModeEngine.decide(p, ExamMemory(), 0, pretended, lastKnown).mode)
        assertEquals("no free time", Mode.CLASSROOM, ModeEngine.decide(policy(schedule = night), ExamMemory(), 0, pretended, lastKnown).mode)
        assertEquals("the server's time counts", Mode.AFTER_HOURS, ModeEngine.decide(p, ExamMemory("e"), 0, pretended).mode)
    }

    @Test fun `lock and maintenance come before an exam`() {
        val inside = ExamMemory("e")
        assertEquals(Mode.LOCKED, mode(policy(listOf(exam()), locked = true), t0 + 1, inside).mode)
        assertEquals(Mode.MAINTENANCE, mode(policy(listOf(exam())), t0 + 1, inside, t0 + 5).mode)
        assertEquals(Mode.EXAM, mode(policy(listOf(exam())), t0 + 5, inside, t0 + 5).mode)
        assertEquals(Mode.UNASSIGNED, mode(null, t0).mode)
        val nobody = policy().copy(student = null)
        assertEquals("a default policy with apps opens nothing without a student", Mode.UNASSIGNED, mode(nobody, t0).mode)
        assertEquals(emptySet<String>(), Rules.of(mode(nobody, t0), nobody).allowed)
        assertTrue(Rules.of(mode(nobody, t0), nobody).kiosk)
        assertEquals(Mode.LOCKED, mode(nobody.copy(locked = true), t0).mode)
    }

    @Test fun `class hours follow the school's time zone`() {
        val s = Schedule("Asia/Kolkata", listOf(Period(setOf(1, 2, 3, 4, 5), 480, 930)), setOf("app.game"))
        val p = policy(schedule = s)
        assertEquals(Mode.CLASSROOM, mode(p, t0).mode)
        assertEquals("15:30", t0 + 5 * hour + hour / 2, mode(p, t0).nextChangeAt)
        assertEquals(Mode.AFTER_HOURS, mode(p, t0 + 6 * hour).mode)
        assertEquals("Saturday", Mode.AFTER_HOURS, mode(p, t0 + 5 * 24 * hour).mode)
        val night = policy(schedule = s.copy(periods = listOf(Period(setOf(1), 1320, 360))))
        assertEquals("Tuesday 05:00 belongs to Monday night", Mode.CLASSROOM, mode(night, t0 + 19 * hour).mode)
        assertEquals("Monday 05:00", Mode.AFTER_HOURS, mode(night, t0 - 5 * hour).mode)
        assertEquals(setOf("app.learn", "app.game"), Rules.of(mode(p, t0 + 6 * hour), p).allowed)
    }

    @Test fun `each mode allows exactly its own apps`() {
        val p = policy(listOf(exam()))
        fun rules(now: Long, m: ExamMemory = ExamMemory(), q: Policy = p) = Rules.of(mode(q, now, m), q)
        rules(t0 + 1, ExamMemory("e")).let {
            assertEquals(setOf("app.exam", "app.calc"), it.allowed)
            assertTrue(it.kiosk && it.blockCapture && it.blockCamera)
            assertEquals(0, it.lockTaskFeatures)
            assertTrue(it.restrictions.containsAll(Rules.STUDENT))
        }
        assertEquals(emptySet<String>(), rules(t0 + 1).allowed)
        assertEquals(setOf("app.learn"), rules(t0 - hour).allowed)
        assertEquals("a browser is never available", setOf("app.learn"),
            rules(t0, q = policy().let { it.copy(classroom = it.classroom.copy(packages = setOf("app.learn") + Rules.BROWSERS)) }).allowed)
        assertEquals(emptySet<String>(), rules(t0, q = policy(locked = true)).allowed)
        Rules.of(mode(p, t0, maintenance = t0 + 1), p).let { assertFalse(it.kiosk); assertEquals(Rules.PERMANENT, it.restrictions) }
    }

    @Test fun `recovery codes fit one purpose and a short time`() {
        val secret = b64.encodeToString(ByteArray(32) { it.toByte() })
        val code = RecoveryCode.code(secret, "exam", t0)
        assertNotNull(RecoveryCode.find(secret, "exam", code.chunked(4).joinToString(" "), t0 + 14 * 60_000))
        assertNull(RecoveryCode.find(secret, "maintenance", code, t0))
        assertNull(RecoveryCode.find(secret, "exam", code, t0 + 31 * 60_000))
        assertNull(RecoveryCode.find(secret, "exam", "", t0))
    }

    @Test fun `staff can get several codes in a row, and each comes after the last`() {
        val secret = b64.encodeToString(ByteArray(32) { it.toByte() })
        // Made by the server
        assertEquals(listOf("16996299", "94909294", "65786027"), listOf(0, 1, 9).map { RecoveryCode.code(secret, "exam", 1798000000000, it) })
        val places = (0..9).map { RecoveryCode.find(secret, "exam", RecoveryCode.code(secret, "exam", t0, it), t0 + 60_000)!! } +
            RecoveryCode.find(secret, "exam", RecoveryCode.code(secret, "exam", t0 + 900_000), t0 + 900_000)!!
        assertEquals(places.sorted().distinct(), places)
        assertNull("no more than ten", RecoveryCode.find(secret, "exam", RecoveryCode.code(secret, "exam", t0, 10), t0))
    }

    @Test fun `policy text without a required part is refused`() {
        assertThrows(Exception::class.java) { Policy.parse(JSONObject("""{"version":1,"content":{}}""")) }
    }
}
