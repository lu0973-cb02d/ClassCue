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
    fun theWholeSentenceIsAddedToAnEarlyAlertAndOnlyThenSentToAi() {
        val engine = CueEngine(null)
        val s = settings(aiEnabled = true)
        engine.onPartial("陈思远", 0L, s)
        engine.onPartial("陈思远你来", 300L, s)
        val early = engine.onPartial("陈思远你来分", 600L, s)!!.alert!!
        assertTrue(early.early)
        assertEquals("half a question is not sent", CueEngine.AutoAi.Off, early.autoAi)

        val end = engine.onFinal("陈思远你来分析一下这个案例为什么会失败", 4_000L, s)
        assertNull("no second notification", end.alert)
        val revision = end.revision!!
        assertEquals(CueType.DIRECT_QUESTION, revision.result.type)
        assertEquals("陈思远你来分析一下这个案例为什么会失败", revision.contextWindow)
        assertTrue(revision.autoAi is CueEngine.AutoAi.Send)
        // Only the sentence that alerted early is revised.
        assertNull(engine.onFinal("我们接着往下讲", 9_000L, s).revision)
    }

    @Test
    fun anEarlyAlertKeepsItsTypeWhenTheFinalTextLosesTheName() {
        val engine = CueEngine(null)
        val s = settings()
        assertNull(engine.onPartial("陈思远同学请回", 0L, s))
        assertNotNull(engine.onPartial("陈思远同学请回答", 200L, s)?.alert)
        val end = engine.onFinal("成四员这道题", 2_000L, s)
        assertNull(end.alert)
        assertEquals("成四员这道题", end.revision?.contextWindow)
        assertTrue(end.revision!!.result.personal)
    }

    @Test
    fun aSecondCallWithTheQuestionIsNotADuplicate() {
        val engine = CueEngine(null)
        val s = settings(aiEnabled = true)
        assertEquals(CueType.ROLL_CALL, engine.onFinal("陈思远", 0L, s).alert?.result?.type)
        val second = engine.onFinal("陈思远，你来回答一下为什么选C", 8_000L, s).alert
        assertEquals(CueType.DIRECT_QUESTION, second?.result?.type)
        assertTrue(second?.autoAi is CueEngine.AutoAi.Send)
        // The same words again are.
        assertNull(engine.onFinal("陈思远你来回答一下为什么选C", 12_000L, s).alert)
    }

    @Test
    fun theSentenceAfterANameGoesToThatStudent() {
        val engine = CueEngine(null)
        val s = settings()
        engine.onFinal("陈思远", 0L, s)
        val follow = engine.onFinal("你来说一下这是为什么", 4_000L, s).alert
        assertEquals(CueType.DIRECT_QUESTION, follow?.result?.type)

        val other = CueEngine(null)
        other.onFinal("陈思远", 0L, s)
        val next = other.onFinal("李明华你来说一下这是为什么", 4_000L, s).alert
        assertEquals("another name was called", CueType.GENERAL_QUESTION, next?.result?.type)
    }

    @Test
    fun aRollCallIsNotAQuestionToTheStudent() {
        val engine = CueEngine(null)
        val s = settings(aiEnabled = true)
        engine.onFinal("这个方法的作用我们上节课讲过", 0L, s)
        val opening = engine.onFinal("下面点名", 20_000L, s).alert!!
        assertEquals(CueType.ROLL_CALL, opening.result.type)
        assertFalse(opening.result.personal)
        assertEquals("老师开始点名了", CueTitles.of(opening.result.type, opening.result.reason))
        assertEquals(CueEngine.AutoAi.Off, opening.autoAi)

        val called = engine.onFinal("陈思远", 25_000L, s).alert!!
        assertEquals(CueType.ROLL_CALL, called.result.type)
        assertEquals("老师可能叫到你了", CueTitles.of(called.result.type, called.result.reason))
        assertEquals(CueEngine.AutoAi.Off, called.autoAi)
        // About the next student on the list.
        assertNull(engine.onFinal("李明华怎么没来", 30_000L, s).alert)
        assertNull(engine.onFinal("请假了吗", 33_000L, s).alert)
    }

    @Test
    fun aQuestionSoonAfterARollCallStillCounts() {
        val engine = CueEngine(null)
        val s = settings(aiEnabled = true)
        engine.onFinal("下面点名", 0L, s)
        assertEquals(CueType.ROLL_CALL, engine.onFinal("陈思远", 100_000L, s).alert?.result?.type)
        val question = engine.onFinal("为什么这里选C", 104_000L, s).alert
        assertEquals(CueType.DIRECT_QUESTION, question?.result?.type)
        assertTrue(question?.autoAi is CueEngine.AutoAi.Send)

        // Illness and lateness may well be what the lesson is about.
        val medicine = CueEngine(null)
        medicine.onFinal("陈思远", 0L, s)
        assertEquals(CueType.DIRECT_QUESTION, medicine.onFinal("人为什么会生病", 4_000L, s).alert?.result?.type)

        // The other way round: first the question, then the name.
        val other = CueEngine(null)
        other.onFinal("下面点名", 0L, s)
        other.onFinal("这道题为什么选C", 60_000L, s)
        assertEquals(CueType.DIRECT_QUESTION, other.onFinal("陈思远", 64_000L, s).alert?.result?.type)

        // A question from before the roll call has nothing to do with the names in it.
        val before = CueEngine(null)
        before.onFinal("这道题为什么选C", 0L, s)
        before.onFinal("好先点名", 5_000L, s)
        assertEquals(CueType.ROLL_CALL, before.onFinal("陈思远", 9_000L, s).alert?.result?.type)
        before.onFinal("李明华怎么没来", 12_000L, s)
        before.onFinal("王浩然怎么不在啊", 26_000L, s)
        assertEquals(CueType.ROLL_CALL, before.onFinal("陈思远来了没有", 30_000L, s).alert?.result?.type)
    }

    @Test
    fun anUnfinishedSentenceDoesNotSwallowTheNextAlert() {
        val s = settings()
        fun engineWithEarlyAlert() = CueEngine(null).also {
            it.onPartial("陈思远你来", 0L, s)
            assertNotNull(it.onPartial("陈思远你来分", 300L, s)?.alert)
        }
        val restarted = engineWithEarlyAlert()
        restarted.abandonSentence()
        val next = restarted.onFinal("陈思远你来回答一下最后一题", 8_000L, s)
        assertNotNull(next.alert)
        assertNull(next.revision)

        // Without a restart the end of the sentence may get lost, too.
        val lost = engineWithEarlyAlert().onFinal("陈思远你来回答一下最后一题", 60_000L, s)
        assertNotNull(lost.alert)
        assertNull(lost.revision)
    }

    @Test
    fun oneRollCallIsAnnouncedOnce() {
        val engine = CueEngine(null)
        val s = settings()
        assertNotNull(engine.onFinal("我们先点个名", 0L, s).alert)
        assertNull(engine.onFinal("念到名字的同学答到", 20_000L, s).alert)
        assertNotNull("a sign-in later in the lesson", engine.onFinal("大家签个到", 60_000L, s).alert)
    }

    @Test
    fun aCallWithAMisheardNameIsNotPartOfTheAnnouncement() {
        val engine = CueEngine(null)
        val s = CueEngine.Settings.from(AppSettings(displayName = "张博文"))
        assertNotNull(engine.onFinal("我们先点个名", 0L, s).alert)
        // The recognizer wrote 将 for 张; the strong keyword still raises an alert.
        assertNotNull(engine.onFinal("将博文你来回答", 10_000L, s).alert)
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
