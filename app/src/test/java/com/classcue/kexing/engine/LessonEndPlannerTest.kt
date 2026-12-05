package com.classcue.kexing.engine

import com.classcue.kexing.model.CourseSlot
import com.classcue.kexing.model.Timetable
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LessonEndPlannerTest {
    private val zone = ZoneOffset.UTC
    // 2026-09-07 is a Monday.
    private val monday = LocalDate.of(2026, 9, 7)
    private val timetable = Timetable(
        slots = listOf(CourseSlot(id = "a", courseName = "微观经济学", weekday = 1, startMinute = 8 * 60, endMinute = 9 * 60 + 40))
    )
    private fun at(hour: Int, minute: Int): Long = monday.atTime(hour, minute).toInstant(zone).toEpochMilli()
    private val minute = 60_000L

    @Test
    fun matchedClassAsksFiveMinutesAfterTheBellAndStops25MinutesLater() {
        val plan = LessonEndPlanner.initial(at(7, 55), "微观经济学", timetable, autoStop = true, zone = zone)
        assertEquals(at(9, 40), plan.classEndsAt)
        assertEquals(at(9, 45), plan.promptAt)
        assertEquals(at(10, 10), plan.autoStopAt)
    }

    @Test
    fun anotherCourseOrNoTimetableFallsBackToThreeHours() {
        val other = LessonEndPlanner.initial(at(8, 0), "线性代数", timetable, autoStop = true, zone = zone)
        assertNull(other.classEndsAt)
        assertEquals(at(11, 0), other.promptAt)
        val none = LessonEndPlanner.initial(at(8, 0), "微观经济学", Timetable(), autoStop = false, zone = zone)
        assertEquals(at(11, 0), none.promptAt)
        assertNull(none.autoStopAt)
    }

    @Test
    fun dueActionsFollowThePlan() {
        val plan = LessonEndPlanner.initial(at(8, 0), "微观经济学", timetable, autoStop = true, zone = zone)
        assertEquals(LessonEndPlanner.Action.NONE, LessonEndPlanner.due(plan, false, at(9, 44)))
        assertEquals(LessonEndPlanner.Action.PROMPT, LessonEndPlanner.due(plan, false, at(9, 45)))
        assertEquals(LessonEndPlanner.Action.NONE, LessonEndPlanner.due(plan, true, at(10, 0)))
        assertEquals(LessonEndPlanner.Action.AUTO_STOP, LessonEndPlanner.due(plan, true, at(10, 10)))
    }

    @Test
    fun keepListeningAsksAgainInAnHour() {
        val now = at(9, 50)
        val plan = LessonEndPlanner.afterKeepListening(now, autoStop = true)
        assertEquals(now + 60 * minute, plan.promptAt)
        assertEquals(now + 85 * minute, plan.autoStopAt)
        assertNull(LessonEndPlanner.afterKeepListening(now, autoStop = false).autoStopAt)
    }
}
