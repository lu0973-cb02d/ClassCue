package com.classcue.kexing.engine

import com.classcue.kexing.model.Timetable
import com.classcue.kexing.model.TimetableResolver
import java.time.Instant
import java.time.ZoneId

/**
 * When to ask whether a lesson is over, and when to end it if nobody answers. A forgotten lesson
 * otherwise keeps recording, transcribing and holding a wake lock until the battery or the disk
 * runs out.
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

    data class Plan(
        val promptAt: Long,
        /** Null when automatic ending is off. */
        val autoStopAt: Long?,
        /** End of the matched timetable class, shown in the prompt; null without one. */
        val classEndsAt: Long?
    )

    enum class Action { NONE, PROMPT, AUTO_STOP }

    fun initial(
        startedAt: Long,
        courseName: String,
        timetable: Timetable,
        autoStop: Boolean,
        zone: ZoneId = ZoneId.systemDefault()
    ): Plan {
        val start = Instant.ofEpochMilli(startedAt).atZone(zone).toLocalDateTime()
        val matched = TimetableResolver.suggestion(timetable, start)
            ?.takeIf { it.slot.courseName.trim() == courseName.trim() && courseName.isNotBlank() }
        val classEnd = matched?.end?.atZone(zone)?.toInstant()?.toEpochMilli()
        val promptAt = classEnd?.plus(AFTER_CLASS_MS) ?: (startedAt + WITHOUT_TIMETABLE_MS)
        return Plan(promptAt, if (autoStop) promptAt + AUTO_STOP_AFTER_PROMPT_MS else null, classEnd)
    }

    fun afterKeepListening(now: Long, autoStop: Boolean): Plan {
        val promptAt = now + KEEP_LISTENING_MS
        return Plan(promptAt, if (autoStop) promptAt + AUTO_STOP_AFTER_PROMPT_MS else null, null)
    }

    /** What is due at [now], given whether the prompt for [plan] was already shown. */
    fun due(plan: Plan, prompted: Boolean, now: Long): Action = when {
        plan.autoStopAt != null && now >= plan.autoStopAt -> Action.AUTO_STOP
        !prompted && now >= plan.promptAt -> Action.PROMPT
        else -> Action.NONE
    }
}
