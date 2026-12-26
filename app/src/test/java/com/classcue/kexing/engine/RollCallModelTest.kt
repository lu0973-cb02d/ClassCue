package com.classcue.kexing.engine

import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.AutoAnswerScope
import com.classcue.kexing.model.DetectionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RollCallModelTest {
    private fun alert(text: String, settings: AppSettings = AppSettings(displayName = "陈思远")) =
        CueEngine(null).onFinal(text, 1_000_000L, CueEngine.Settings.from(settings)).alert?.result

    @Test
    fun scoresLikeTheTrainer() {
        val samples = requireNotNull(javaClass.getResourceAsStream("/roll-call-model-scores.tsv")).bufferedReader(Charsets.UTF_8).readLines()
        assertTrue(samples.size > 40)
        for (line in samples) {
            val (score, text) = line.split('\t')
            assertEquals(text, score.toFloat(), RollCallModel.score(text), 0.001f)
        }
    }

    @Test
    fun announcementsWithoutTheUsualWordsAlert() {
        for (text in ANNOUNCEMENTS) {
            assertFalse("$text is a known phrase and proves nothing here", RollCallPhrases.opensRollCall(text))
            val result = alert(text)
            assertEquals(text, CueType.ROLL_CALL, result?.type)
            assertEquals(text, "可能正在点名", CueTitles.of(result!!.type, result.reason))
        }
    }

    @Test
    fun lessonsWithTheSameWordsStayQuiet() {
        for (text in LESSONS) assertNull(text, alert(text))
    }

    /** Someone who finds even this too much can turn the sensitivity down and keep the known phrases. */
    @Test
    fun belowTheDefaultSensitivityOnlyKnownPhrasesAlert() {
        val quiet = AppSettings(displayName = "陈思远", sensitivity = 2, customKeywords = emptyList())
        assertNull(alert(ANNOUNCEMENTS[0], quiet))
        assertEquals(CueType.ROLL_CALL, alert("我们先点个名", quiet)?.type)
    }

    @Test
    fun guessingCanBeTurnedOff() {
        val off = AppSettings(displayName = "陈思远", guessRollCalls = false)
        for (text in ANNOUNCEMENTS) assertNull(text, alert(text, off))
        assertEquals(CueType.ROLL_CALL, alert("我们先点个名", off)?.type)
    }

    @Test
    fun rollCallsAreFoundInEveryMode() {
        for (mode in DetectionMode.entries) {
            assertEquals(CueType.ROLL_CALL, alert(ANNOUNCEMENTS[0], AppSettings(displayName = "陈思远", detectionMode = mode))?.type)
        }
    }

    /** A roll call goes on for minutes; what the teacher says meanwhile is not another one. */
    @Test
    fun oneRollCallAlertsOnce() {
        val engine = CueEngine(null)
        val settings = CueEngine.Settings.from(AppSettings(displayName = "陈思远"))
        fun alerts(text: String, second: Long) = engine.onFinal(text, 1_000_000L + second * 1_000L, settings).alert != null
        assertTrue(alerts("下面点名", 0))
        assertFalse(alerts(ANNOUNCEMENTS[0], 10))
        assertFalse(alerts(ANNOUNCEMENTS[1], 170))
        assertTrue(alerts(ANNOUNCEMENTS[0], 190))
        assertFalse(alerts(ANNOUNCEMENTS[2], 300))
    }

    /** The question sounds like a roll call, but right after the student's name it is one to them. */
    @Test
    fun aQuestionAfterTheNameStaysAQuestion() {
        val engine = CueEngine(null)
        val settings = CueEngine.Settings.from(AppSettings(displayName = "陈思远"))
        engine.onFinal("下面点名", 1_000_000L, settings)
        engine.onFinal("陈思远", 1_060_000L, settings)
        assertEquals(CueType.DIRECT_QUESTION, engine.onFinal("我再过一遍人有没有漏掉的呢", 1_065_000L, settings).alert?.result?.type)
    }

    /**
     * The model may be wrong, so it must never cost or change an alert that would have come without it: an
     * engine whose model finds a roll call in every sentence gives the same other alerts as one without a model.
     */
    @Test
    fun guessesChangeNoOtherAlert() {
        val guess = CueResult(CueType.ROLL_CALL, RiskLevel.MEDIUM, 0.72, CueClassifier.REASON_LIKELY_OPENING, false)
        val sounds = icuNameMatcher()
        val said = listOf("blind-b.tsv", "blind-d.tsv").flatMap { file ->
            requireNotNull(javaClass.getResourceAsStream("/cue-corpus/$file")).bufferedReader(Charsets.UTF_8).readLines()
        }.filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t')[1] } + NAMES
        val random = Random(1)
        val ai = HashSet<String>()
        var others = 0
        var guesses = 0
        repeat(120) { lesson ->
            val settings = CueEngine.Settings.from(
                AppSettings(
                    displayName = "陈思远", aliases = listOf("思远"), sensitivity = 1 + lesson % 5, detectionMode = DetectionMode.entries[lesson % 3],
                    aiEnabled = true, autoAnswerScope = AutoAnswerScope.ALL_QUESTIONS, aiAutoLimitPer10Min = 3
                )
            )
            val always = CueEngine(sounds) { _, _ -> guess }
            val never = CueEngine(sounds) { _, _ -> CueResult.none(0.0, "") }
            var now = 1_000_000L
            repeat(60) {
                val text = if (random.nextInt(3) == 0) NAMES.random(random) else said.random(random)
                now += 1_000L + random.nextInt(25_000)
                for (length in listOf(text.length / 2, text.length - 1, text.length)) {
                    now += 300L
                    val partial = text.take(length)
                    assertEquals(partial, seen(never.onPartial(partial, now, settings)?.alert), seen(always.onPartial(partial, now, settings)?.alert))
                }
                val expected = never.onFinal(text, now, settings)
                val actual = always.onFinal(text, now, settings)
                val byGuess = actual.alert?.result === guess
                assertEquals(text, seen(expected.alert), seen(actual.alert.takeUnless { byGuess }))
                assertEquals(text, seen(expected.revision), seen(actual.revision))
                if (byGuess) guesses++ else if (actual.alert != null) others++
                expected.alert?.let { ai += it.autoAi.javaClass.simpleName }
                if (random.nextInt(40) == 0) listOf(always, never).forEach { it.abandonSentence() }
            }
        }
        assertTrue("$others $guesses", others > 1_000 && guesses > 50)
        assertEquals(setOf("Off", "Send", "Limited"), ai)
    }

    private fun seen(alert: CueEngine.Alert?): String? =
        alert?.run { "${result.type} ${result.risk} ${result.confidence} ${result.reason} ${result.personal} $contextWindow $autoAi $early" }

    private companion object {
        val ANNOUNCEMENTS = listOf("趁还没下课我把人再过一遍", "没到的我可记上了现在开始念", "第二节了我再点一次看有没有溜的")
        val NAMES = listOf("陈思远", "思远", "沉思远", "陈思远你来回答一下", "思远说说看", "下面点名", "大家签到", "谁来回答一下", "你来说一下为什么", "我再过一遍人有没有漏掉的呢")
        val LESSONS = listOf("鼠标右键再点一次", "这一段我们再念一遍", "大家查一查这个字在字典里怎么解释", "数一数这个图里有几个三角形", "把实验数据记到表格里")
    }
}
