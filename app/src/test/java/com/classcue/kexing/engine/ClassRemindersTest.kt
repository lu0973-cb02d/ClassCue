package com.classcue.kexing.engine

import com.classcue.kexing.model.CourseSlot
import com.classcue.kexing.model.Timetable
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class ClassRemindersTest {
    // 2026-09-07 is a Monday.
    private val monday = LocalDate.of(2026, 9, 7)
    private val timetable = Timetable(
        slots = listOf(
            CourseSlot(id = "a", courseName = "高等数学", weekday = 1, startMinute = 10 * 60, endMinute = 11 * 60 + 40),
            CourseSlot(id = "b", courseName = "大学英语", weekday = 1, startMinute = 14 * 60, endMinute = 15 * 60 + 40)
        ),
        reminderEnabled = true,
        reminderLeadMinutes = 10
    )
    private fun at(hour: Int, minute: Int): LocalDateTime = monday.atTime(hour, minute)
    private fun next(now: LocalDateTime, announced: LocalDateTime?, table: Timetable = timetable) =
        ClassReminders.nextToAnnounce(table, now, announced)?.start

    @Test
    fun aClassAnnouncedBeforeItsTimeIsNotScheduledAgain() {
        assertEquals(at(10, 0), next(at(9, 0), announced = null))
        // The window for 9:50 opens at 9:45, and the phone happened to be awake.
        assertEquals(at(14, 0), next(at(9, 45), announced = at(10, 0)))
        assertEquals(at(14, 0), next(at(9, 49), announced = at(10, 0)))
        assertEquals(at(14, 0), next(at(9, 55), announced = at(10, 0)))
    }

    @Test
    fun theSameClassIsAnnouncedAgainNextWeek() {
        assertEquals(at(10, 0).plusWeeks(1), next(at(14, 0), announced = at(14, 0)))
        assertEquals(at(10, 0).plusWeeks(1), next(at(9, 0).plusWeeks(1), announced = at(14, 0)))
    }

    @Test
    fun aClassMovedToALaterTimeIsAnnouncedAgain() {
        val moved = timetable.copy(slots = timetable.slots.map { if (it.id == "a") it.copy(startMinute = 10 * 60 + 30) else it })
        assertEquals(at(10, 30), next(at(9, 52), announced = at(10, 0), table = moved))
    }

    @Test
    fun aWrongClockDoesNotSilenceTheReminders() {
        assertEquals(at(10, 0), next(at(9, 0), announced = at(10, 0).plusYears(1)))
    }
}
