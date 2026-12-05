package com.classcue.kexing.engine

import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.AutoAnswerScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CueEngineTest {
    private fun settings(
        aiEnabled: Boolean = false,
        autoLimit: Int = AppSettings.DEFAULT_AI_AUTO_LIMIT,
        fastPartial: Boolean = true,
        cooldownSeconds: Int = 15,
        scope: AutoAnswerScope = AutoAnswerScope.DIRECTED_AT_ME
    ) = CueEngine.Settings.from(
        AppSettings(
            displayName = "陈思远",
            aliases = listOf("思远"),
            studentId = "2023110482",
            aiEnabled = aiEnabled,
            autoAnswer = true,
            autoAnswerScope = scope,
            aiAutoLimitPer10Min = autoLimit,
            fastPartialAlerts = fastPartial,
            eventCooldownSeconds = cooldownSeconds
        )
    )

    @Test
    fun lectureSentenceDoesNotAlert() {
        val decision = CueEngine(null).onFinal("我们今天讲第三章的内容", 0L, settings())
        assertNull(decision.alert)
        assertFalse(decision.result.shouldAlert())
    }

    @Test
    fun nameThenQuestionWithinFollowUpWindowAlertsAsDirectQuestion() {
        val engine = CueEngine(null)
        val s = settings(cooldownSeconds = 0)
        assertNotNull(engine.onFinal("陈思远", 0L, s).alert)
        val followUp = engine.onFinal("为什么这里要取绝对值", 20_000L, s)
        assertEquals(CueType.DIRECT_QUESTION, followUp.alert?.result?.type)
        assertTrue(followUp.alert!!.contextWindow.startsWith("陈思远\n"))
    }

    @Test
    fun followUpWindowExpires() {
        val engine = CueEngine(null)
        val s = settings(cooldownSeconds = 0)
        engine.onFinal("陈思远", 0L, s)
        assertNull(engine.onFinal("为什么这里要取绝对值", 61_000L, s).alert)
    }

    @Test
    fun sameSentenceWithinCooldownAlertsOnce() {
        val engine = CueEngine(null)
        val s = settings()
        assertNotNull(engine.onFinal("陈思远同学请回答", 0L, s).alert)
        assertNull(engine.onFinal("陈思远同学请回答", 5_000L, s).alert)
        assertNotNull(engine.onFinal("陈思远同学请回答", 16_000L, s).alert)
    }

    @Test
    fun rollCallBecomesDirectQuestionWhenContextHasAQuestion() {
        val engine = CueEngine(null)
        val s = settings()
        engine.onFinal("这个现象的原因是什么", 0L, s)
        val decision = engine.onFinal("陈思远", 3_000L, s)
        assertEquals(CueType.DIRECT_QUESTION, decision.alert?.result?.type)
    }

    @Test
    fun stablePartialWithFullNameAndCallCueAlertsBeforeTheSentenceEnds() {
        val engine = CueEngine(null)
        val s = settings()
        // "请回答" is still in the revisable tail.
        assertNull(engine.onPartial("陈思远同学请回答", 0L, s))
        // Name and call cue are settled, but only once so far.
        assertNull(engine.onPartial("陈思远同学请回答一下", 100L, s))
        val decision = engine.onPartial("陈思远同学请回答一下这个", 200L, s)
        assertNotNull(decision?.alert)
        assertTrue(decision!!.alert!!.early)
        // The final result of the same sentence must not alert a second time.
        assertNull(engine.onFinal("陈思远同学请回答一下这个问题", 2_000L, s).alert)
    }

    @Test
    fun partialAlertNeedsTheSameEvidenceTwice() {
        val engine = CueEngine(null)
        val s = settings()
        assertNull(engine.onPartial("下面点名陈思远同学", 0L, s))
        // A different sentence: the evidence changed, so it is not stable yet.
        engine.onFinal("下面点名陈思远同学", 100L, s)
        assertNull(engine.onPartial("请思远同学来", 200L, s))
    }

    @Test
    fun soundAlikeNamesNeverAlertFromPartials() {
        val engine = CueEngine(null)
        val s = settings()
        listOf("陈思源同学", "陈思源同学请回", "陈思源同学请回答一下").forEach { partial ->
            assertNull(engine.onPartial(partial, 0L, s))
        }
    }

    @Test
    fun partialFastPathCanBeTurnedOff() {
        val engine = CueEngine(null)
        val s = settings(fastPartial = false)
        listOf("陈思远同学请", "陈思远同学请回答", "陈思远同学请回答一下").forEach { partial ->
            assertNull(engine.onPartial(partial, 0L, s))
        }
        assertNotNull(engine.onFinal("陈思远同学请回答一下", 1_000L, s).alert)
    }

    @Test
    fun studentIdSpokenInChineseDigitsIsRecognized() {
        val decision = CueEngine(null).onFinal("学号二零二三一一零四八二", 0L, settings())
        assertNotNull(decision.alert)
    }

    @Test
    fun autoAiIsOffUnlessEnabled() {
        val decision = CueEngine(null).onFinal("陈思远你来说说这道题怎么做", 0L, settings())
        assertEquals(CueEngine.AutoAi.Off, decision.alert?.autoAi)
    }

    @Test
    fun autoAiContextDoesNotRepeatTheQuestion() {
        val engine = CueEngine(null)
        val s = settings(aiEnabled = true, cooldownSeconds = 0)
        engine.onFinal("上节课我们讲了需求曲线", 0L, s)
        val decision = engine.onFinal("陈思远你来说说为什么需求曲线向下倾斜", 70_000L, s)
        val send = decision.alert?.autoAi as CueEngine.AutoAi.Send
        assertEquals("上节课我们讲了需求曲线", send.context)
        assertFalse(send.context.contains("陈思远你来说说"))
    }

    @Test
    fun autoAiIsRateLimited() {
        val engine = CueEngine(null)
        val s = settings(aiEnabled = true, autoLimit = 2, cooldownSeconds = 0)
        val outcomes = (0 until 3).map { i ->
            engine.onFinal("陈思远你来说说第${i}题怎么做", i * 1_000L, s).alert?.autoAi
        }
        assertTrue(outcomes[0] is CueEngine.AutoAi.Send)
        assertTrue(outcomes[1] is CueEngine.AutoAi.Send)
        val limited = outcomes[2] as CueEngine.AutoAi.Limited
        assertEquals(2, limited.limit)
        assertEquals(10L, limited.waitMinutes)
    }

    @Test
    fun resetForgetsTheFollowUpWindow() {
        val engine = CueEngine(null)
        val s = settings(cooldownSeconds = 0)
        engine.onFinal("陈思远", 0L, s)
        engine.reset()
        assertNull(engine.onFinal("为什么这里要取绝对值", 1_000L, s).alert)
    }
}
