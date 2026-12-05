package com.classcue.kexing.ui

import com.classcue.kexing.model.CourseSlot
import com.classcue.kexing.model.WeekParity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunsInWeekTest {
    private val slot = CourseSlot(id = "a", courseName = "线性代数", weekday = 1, startMinute = 600, endMinute = 700, firstWeek = 3, lastWeek = 16, parity = WeekParity.ODD)

    @Test
    fun withoutSemesterStartEveryWeekCounts() = assertTrue(runsInWeek(slot, null))

    @Test
    fun respectsWeekRangeAndParity() {
        assertFalse(runsInWeek(slot, 1))
        assertTrue(runsInWeek(slot, 3))
        assertFalse(runsInWeek(slot, 4))
        assertTrue(runsInWeek(slot, 15))
        assertFalse(runsInWeek(slot, 17))
        assertTrue(runsInWeek(slot.copy(parity = WeekParity.ALL), 4))
        assertTrue(runsInWeek(slot.copy(parity = WeekParity.EVEN), 4))
    }
}
