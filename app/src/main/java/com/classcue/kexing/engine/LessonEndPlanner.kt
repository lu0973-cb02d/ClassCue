package com.classcue.kexing.engine

import com.classcue.kexing.model.ScheduledClass
import com.classcue.kexing.model.Timetable
import com.classcue.kexing.model.TimetableResolver
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * When to ask whether a lesson is over, and when to end it if nobody answers. A forgotten lesson
 * otherwise keeps recording, transcribing and holding a wake lock until the battery or the disk
 * runs out.
 *
 * Ending too early is worse than ending late: after it no roll call is noticed any more. So a lesson
 * never ends by itself while the timetable says a class is on.
 */
object LessonEndPlanner {
    /** Ask this long after the timetable says the class ended. */
    const val AFTER_CLASS_MS = 5L * 60_000L

    /** Without a matching class in the timetable, ask after this long. */
    const val WITHOUT_TIMETABLE_MS = 3L * 60L * 60_000L

    /** End the lesson this long after asking, if the student neither stopped nor kept it. */
    const val AUTO_STOP_AFTER_PROMPT_MS = 25L * 60_000L

    /** "继续听课" asks again after this long. */
    const val KEEP_LISTENING_MS = 60L * 60_000L

    /** Periods of one course this close together are one lesson: 08:00–08:45 and 08:55–09:40. */
    const val SAME_LESSON_BREAK_MIN = 30L

    /** Another course starting this soon after class is offered as the next lesson. */
    const val NEXT_CLASS_WITHIN_MIN = 40L

    data class NextClass(val courseName: String, val startsAt: Long)

    data class Plan(
        val promptAt: Long,
        /** Null when automatic ending is off. */
        val autoStopAt: Long?,
        /** End of the matched timetable class, shown in the prompt; null without one. */
        val classEndsAt: Long?,
        /** The other course that follows shortly, to switch to from the prompt. */
        val next: NextClass? = null
    )

    enum class Action { NONE, PROMPT, AUTO_STOP }

    fun initial(
        startedAt: Long,
        courseName: String,
        timetable: Timetable,
        autoStop: Boolean,
        zone: ZoneId = ZoneId.systemDefault()
    ): Plan {
        val course = courseName.trim()
        val matched = TimetableResolver.suggestion(timetable, startedAt.toLocal(zone))
            ?.takeIf { course.isNotEmpty() && it.slot.courseName.trim() == course }
            ?: return plan(startedAt + WITHOUT_TIMETABLE_MS, null, null, timetable, autoStop, zone)
        val today = TimetableResolver.classesOn(timetable, matched.date)
        val end = endOfLesson(matched, today)
        val next = today
            .filter { it.slot.courseName.trim() != course }
            .firstOrNull { !it.start.isBefore(end) && !it.start.isAfter(end.plusMinutes(NEXT_CLASS_WITHIN_MIN)) }
            ?.let { NextClass(it.slot.courseName.trim(), it.start.toMillis(zone)) }
        val endsAt = end.toMillis(zone)
        // When the next course starts right away, ask at its start.
        val promptAt = minOf(endsAt + AFTER_CLASS_MS, next?.startsAt ?: Long.MAX_VALUE)
        return plan(promptAt, endsAt, next, timetable, autoStop, zone)
    }

    fun afterKeepListening(
        now: Long,
        timetable: Timetable,
        autoStop: Boolean,
        zone: ZoneId = ZoneId.systemDefault()
    ): Plan = plan(now + KEEP_LISTENING_MS, null, null, timetable, autoStop, zone)

    /** What is due at [now], given whether the prompt for [plan] was already shown. */
    fun due(plan: Plan, prompted: Boolean, now: Long): Action = when {
        plan.autoStopAt != null && now >= plan.autoStopAt -> Action.AUTO_STOP
        !prompted && now >= plan.promptAt -> Action.PROMPT
        else -> Action.NONE
    }

    private fun plan(
        promptAt: Long,
        classEndsAt: Long?,
        next: NextClass?,
        timetable: Timetable,
        autoStop: Boolean,
        zone: ZoneId
    ): Plan = Plan(
        promptAt = promptAt,
        autoStopAt = if (autoStop) outsideClass(promptAt + AUTO_STOP_AFTER_PROMPT_MS, timetable, zone) else null,
        classEndsAt = classEndsAt,
        next = next
    )

    /** Follows the periods of the same course that continue after a short break. */
    private fun endOfLesson(matched: ScheduledClass, today: List<ScheduledClass>): LocalDateTime {
        var end = matched.end
        today.filter { it.slot.courseName.trim() == matched.slot.courseName.trim() && !it.start.isBefore(matched.start) }
            .forEach { if (!it.start.isAfter(end.plusMinutes(SAME_LESSON_BREAK_MIN)) && it.end.isAfter(end)) end = it.end }
        return end
    }

    /** Moves [at] past every class it falls into or shortly before, with the usual time to answer. */
    private fun outsideClass(at: Long, timetable: Timetable, zone: ZoneId): Long {
        var result = at
        repeat(MAX_CLASSES_A_DAY) {
            val running = TimetableResolver.current(timetable, result.toLocal(zone)) ?: return result
            result = running.end.toMillis(zone) + AFTER_CLASS_MS + AUTO_STOP_AFTER_PROMPT_MS
        }
        return result
    }

    private fun Long.toLocal(zone: ZoneId): LocalDateTime = Instant.ofEpochMilli(this).atZone(zone).toLocalDateTime()

    private fun LocalDateTime.toMillis(zone: ZoneId): Long = atZone(zone).toInstant().toEpochMilli()

    private const val MAX_CLASSES_A_DAY = 12
}
