package com.classcue.kexing.data

import com.classcue.kexing.engine.CueType
import com.classcue.kexing.engine.RiskLevel
import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.CueFeedback
import com.classcue.kexing.model.HistoryEvent
import com.classcue.kexing.model.TranscriptRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackCorpusTest {
    private val settings = AppSettings(displayName = "李明华", studentId = "20240001", aliases = listOf("明华", "班长"))

    private fun event(type: CueType, transcript: String, feedback: CueFeedback) = HistoryEvent(
        createdAt = 1L, type = type, risk = RiskLevel.HIGH, transcript = transcript,
        confidence = 0.9, reason = "", feedback = feedback
    )

    @Test
    fun labelsFollowTheVerdict() {
        val items = FeedbackCorpus.Items(
            events = listOf(
                event(CueType.ROLL_CALL, "上一句\n李明华来回答一下", CueFeedback.USEFUL),
                event(CueType.GENERAL_QUESTION, "大家想一想为什么", CueFeedback.USEFUL),
                event(CueType.DIRECT_QUESTION, "明天交作业", CueFeedback.FALSE_ALARM),
                event(CueType.ROLL_CALL, "没有标记的提醒", CueFeedback.NONE)
            ),
            missed = listOf(TranscriptRecord(createdAt = 2L, text = "班长说说看", recordingName = null, missedCall = true))
        )

        val lines = FeedbackCorpus.lines(items, settings)

        assertEquals(
            listOf(
                FeedbackCorpus.Line("me", "陈思远来回答一下"),
                FeedbackCorpus.Line("class", "大家想一想为什么"),
                FeedbackCorpus.Line("lecture", "明天交作业"),
                FeedbackCorpus.Line("me", "思远说说看")
            ),
            lines
        )
    }

    @Test
    fun fullNameIsReplacedBeforeTheAliasInsideIt() {
        val items = FeedbackCorpus.Items(
            events = listOf(event(CueType.ROLL_CALL, "学号20240001的李明华，明华你来", CueFeedback.USEFUL)),
            missed = emptyList()
        )

        val text = FeedbackCorpus.lines(items, settings).single().text

        assertEquals("学号2023110482的陈思远，思远你来", text)
        assertFalse(text.contains("李"))
    }

    @Test
    fun tabsInTextCannotBreakTheColumns() {
        val items = FeedbackCorpus.Items(
            events = listOf(event(CueType.ROLL_CALL, "李明华\t回答", CueFeedback.USEFUL)),
            missed = emptyList()
        )

        val body = FeedbackCorpus.write(items, settings).lines().filter { it.isNotEmpty() && !it.startsWith("#") }

        assertEquals(listOf("me\t陈思远 回答"), body)
        assertTrue(FeedbackCorpus.write(items, settings).startsWith("# "))
    }
}
