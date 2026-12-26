package com.classcue.kexing.ui

import com.classcue.kexing.engine.CueClassifier
import com.classcue.kexing.engine.CueType
import com.classcue.kexing.engine.RiskLevel
import com.classcue.kexing.model.HistoryEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListenPageAlertTest {
    private fun question(id: Long, second: Long) =
        HistoryEvent(id, second * 1_000, CueType.DIRECT_QUESTION, RiskLevel.HIGH, "陈思远你来回答一下", 0.9, "检测到称呼和提问语气")

    private fun guess(id: Long, second: Long) =
        HistoryEvent(id, second * 1_000, CueType.ROLL_CALL, RiskLevel.MEDIUM, "我把人再过一遍", 0.72, CueClassifier.REASON_LIKELY_OPENING)

    private fun shown(newestFirst: List<HistoryEvent>, tapped: Long? = null, lessonStart: Long? = 0) =
        alertOnListenPage(newestFirst, lessonStart, tapped)

    @Test
    fun onlyThisLessonCounts() {
        val events = listOf(guess(2, 30), question(1, 0))
        assertEquals(2L, shown(events, lessonStart = 10_000)?.id)
        assertNull(shown(events, lessonStart = 60_000))
        assertNull(shown(events, lessonStart = null))
    }

    @Test
    fun aGuessDoesNotPushAwayAQuestionJustAsked() {
        assertEquals(1L, shown(listOf(guess(2, 30), question(1, 0)))?.id)
        assertEquals(1L, shown(listOf(guess(3, 200), guess(2, 150), question(1, 100)))?.id)
    }

    @Test
    fun aGuessIsShownWhenNothingElseIsRecent() {
        assertNull(shown(emptyList()))
        assertEquals(1L, shown(listOf(guess(1, 0)))?.id)
        assertEquals(2L, shown(listOf(guess(2, 180), question(1, 0)))?.id)
    }

    @Test
    fun theTappedNotificationIsShownUntilANewerAlert() {
        assertEquals(2L, shown(listOf(guess(2, 30), question(1, 0)), tapped = 2)?.id)
        assertEquals(3L, shown(listOf(question(3, 60), guess(2, 30), question(1, 0)), tapped = 2)?.id)
        assertEquals(3L, shown(listOf(question(3, 60), question(1, 0)), tapped = 1)?.id)
    }
}
