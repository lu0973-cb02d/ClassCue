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
        val plan = LessonEndPlanner.afterKeepListening(now, timetable, autoStop = true, zone = zone)
        assertEquals(now + 60 * minute, plan.promptAt)
        assertEquals(now + 85 * minute, plan.autoStopAt)
        assertNull(LessonEndPlanner.afterKeepListening(now, timetable, autoStop = false, zone = zone).autoStopAt)
    }

    private fun slot(id: String, course: String, from: Int, to: Int) =
        CourseSlot(id = id, courseName = course, weekday = 1, startMinute = from, endMinute = to)

    @Test
    fun periodsOfOneCourseWithAShortBreakAreOneLesson() {
        val split = Timetable(slots = listOf(slot("a", "高等数学", 480, 525), slot("b", "高等数学", 535, 580)))
        val plan = LessonEndPlanner.initial(at(8, 0), "高等数学", split, autoStop = true, zone = zone)
        assertEquals(at(9, 40), plan.classEndsAt)
        assertEquals(at(9, 45), plan.promptAt)
        assertEquals(at(10, 10), plan.autoStopAt)
        assertNull(plan.next)
        // Started in the second period: the first one does not matter any more.
        assertEquals(at(9, 40), LessonEndPlanner.initial(at(8, 56), "高等数学", split, true, zone).classEndsAt)
    }

    @Test
    fun theSameCourseAfterALongBreakIsAnotherLesson() {
        val twice = Timetable(slots = listOf(slot("a", "高等数学", 480, 580), slot("b", "高等数学", 840, 940)))
        assertEquals(at(9, 40), LessonEndPlanner.initial(at(8, 0), "高等数学", twice, true, zone).classEndsAt)
    }

    @Test
    fun aFollowingCourseIsOfferedAndNotCutOff() {
        val day = Timetable(slots = listOf(slot("a", "高等数学", 480, 580), slot("b", "大学英语", 600, 700)))
        val plan = LessonEndPlanner.initial(at(8, 0), "高等数学", day, autoStop = true, zone = zone)
        assertEquals(at(9, 45), plan.promptAt)
        assertEquals(LessonEndPlanner.NextClass("大学英语", at(10, 0)), plan.next)
        // 10:10 is in the middle of the next class, so it ends half an hour after that one instead.
        assertEquals(at(12, 10), plan.autoStopAt)
    }

    @Test
    fun aCourseThatStartsRightAwayIsOfferedAtItsStart() {
        val day = Timetable(slots = listOf(slot("a", "高等数学", 480, 580), slot("b", "大学英语", 582, 680)))
        val plan = LessonEndPlanner.initial(at(8, 0), "高等数学", day, autoStop = true, zone = zone)
        assertEquals(at(9, 42), plan.promptAt)
        assertEquals(at(11, 50), plan.autoStopAt)
    }

    @Test
    fun aCourseLaterInTheDayIsNotOffered() {
        val day = Timetable(slots = listOf(slot("a", "高等数学", 480, 580), slot("b", "大学英语", 840, 940)))
        val plan = LessonEndPlanner.initial(at(8, 0), "高等数学", day, autoStop = true, zone = zone)
        assertNull(plan.next)
        assertEquals(at(10, 10), plan.autoStopAt)
    }

    @Test
    fun aLessonWithoutATimetableEntryDoesNotEndDuringAClassEither() {
        val day = Timetable(slots = listOf(slot("a", "高等数学", 480, 580), slot("b", "大学英语", 600, 700)))
        // Started without a course name at 8:00: three hours and 25 minutes later English is still on.
        val plan = LessonEndPlanner.initial(at(8, 0), "", day, autoStop = true, zone = zone)
        assertEquals(at(11, 0), plan.promptAt)
        assertEquals(at(12, 10), plan.autoStopAt)
        val kept = LessonEndPlanner.afterKeepListening(at(9, 0), day, autoStop = true, zone = zone)
        assertEquals(at(12, 10), kept.autoStopAt)
    }
}
