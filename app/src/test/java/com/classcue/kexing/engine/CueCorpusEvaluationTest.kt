package com.classcue.kexing.engine

import com.classcue.kexing.model.AppSettings
import com.ibm.icu.text.Transliterator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Measures the alert policy on the desensitized corpus in `test/resources/cue-corpus`. The report
 * is printed (run with `--info` to see it) and the asserted bounds keep future changes from
 * quietly trading misses for false alarms or the other way round. When a change moves a number on
 * purpose, update the bound and say why in the commit message.
 */
class CueCorpusEvaluationTest {
    private val plain = Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower")
    private val names = Transliterator.getInstance("Han-Latin/Names; Latin-ASCII; Lower")
    private val sounds = PinyinNameMatcher(
        charPinyin = { plain.transliterate(it.toString()) },
        surnamePinyin = { names.transliterate(it) }
    )

    private data class Sample(val label: String, val text: String)

    private val corpus: List<Sample> by lazy {
        val stream = requireNotNull(javaClass.getResourceAsStream("/cue-corpus/sentences.tsv")) {
            "cue-corpus/sentences.tsv is missing from the test resources"
        }
        stream.bufferedReader(Charsets.UTF_8).readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line ->
                val parts = line.split('\t')
                require(parts.size == 2 && parts[0] in LABELS) { "bad corpus line: $line" }
                Sample(parts[0], parts[1].trim())
            }
    }

    private fun settings(sensitivity: Int, fastPartial: Boolean = false) = CueEngine.Settings.from(
        AppSettings(
            displayName = "陈思远",
            aliases = listOf("思远"),
            studentId = "2023110482",
            sensitivity = sensitivity,
            fastPartialAlerts = fastPartial
        )
    )

    private fun alertOnFinal(text: String, settings: CueEngine.Settings): CueEngine.Alert? =
        CueEngine(sounds).onFinal(text, 1_000_000L, settings).alert

    private fun alertsOnFinal(text: String, settings: CueEngine.Settings): Boolean =
        alertOnFinal(text, settings) != null

    /** An alert that tells the student they personally were called or asked. */
    private fun personalAlert(text: String, settings: CueEngine.Settings): Boolean =
        alertOnFinal(text, settings)?.result?.type.let { it == CueType.ROLL_CALL || it == CueType.DIRECT_QUESTION }

    private data class Rates(
        val missRate: Double,
        /** Lecture sentences with any alert (mostly taken for a question to the whole class). */
        val falseAlarmRate: Double,
        /** Lecture sentences that claimed the student was called or asked personally. */
        val personalFalseAlarmRate: Double,
        val classRate: Double
    )

    private fun rates(sensitivity: Int): Rates {
        val settings = settings(sensitivity)
        fun rate(label: String, alertWanted: Boolean): Double {
            val samples = corpus.filter { it.label == label }
            val hits = samples.count { alertsOnFinal(it.text, settings) == alertWanted }
            return hits.toDouble() / samples.size
        }
        val lecture = corpus.filter { it.label == "lecture" }
        return Rates(
            missRate = rate("me", alertWanted = false),
            falseAlarmRate = rate("lecture", alertWanted = true),
            personalFalseAlarmRate = lecture.count { personalAlert(it.text, settings) }.toDouble() / lecture.size,
            classRate = rate("class", alertWanted = true)
        )
    }

    @Test
    fun corpusIsLargeEnoughToMeanSomething() {
        assertTrue(corpus.count { it.label == "me" } >= 30)
        assertTrue(corpus.count { it.label == "lecture" } >= 100)
        assertTrue(corpus.count { it.label == "class" } >= 20)
    }

    @Test
    fun reportAndBoundErrorRatesPerSensitivity() {
        val report = StringBuilder("灵敏度  漏报率  误报率（其中说成叫到你）  全班提问提醒率\n")
        val all = (1..5).associateWith { rates(it) }
        all.forEach { (level, r) ->
            report.append(String.format(Locale.ROOT, "  %d     %5.1f%%  %5.1f%%（%4.1f%%）            %5.1f%%\n",
                level, r.missRate * 100, r.falseAlarmRate * 100, r.personalFalseAlarmRate * 100, r.classRate * 100))
        }
        println(report)
        println(missedAt(3))
        println(falseAlarmsAt(3))
        println(falseAlarmsAt(5))

        // Default sensitivity (3): a lecture sentence never claims the student was called, only a
        // few tricky ones are taken for a question to the class, and few calls are missed.
        assertEquals("personal false alarms at default sensitivity", 0.0, all.getValue(3).personalFalseAlarmRate, 1e-9)
        assertTrue("false alarms at default sensitivity: ${all.getValue(3).falseAlarmRate}", all.getValue(3).falseAlarmRate <= MAX_FALSE_ALARM_RATE_DEFAULT)
        assertTrue("miss rate at default sensitivity: ${all.getValue(3).missRate}", all.getValue(3).missRate <= MAX_MISS_RATE_DEFAULT)
        // Most sensitive setting: still under one false alarm in ten lecture sentences.
        assertTrue("false alarms at sensitivity 5: ${all.getValue(5).falseAlarmRate}", all.getValue(5).falseAlarmRate <= MAX_FALSE_ALARM_RATE_MOST_SENSITIVE)
        // Raising the sensitivity never makes the app miss more calls.
        (2..5).forEach { level ->
            assertTrue(all.getValue(level).missRate <= all.getValue(level - 1).missRate)
            assertTrue(all.getValue(level).falseAlarmRate >= all.getValue(level - 1).falseAlarmRate)
        }
    }

    /**
     * Replays every sentence as the recognizer would deliver it: growing partial results, then the
     * final text. Early alerts must never add a false alarm, and the report shows how many
     * characters before the end of the sentence the alert came (each one is roughly 0.2 s of
     * speech, on top of the 1.8 s of silence the recognizer waits for before ending a sentence).
     */
    @Test
    fun partialFastPathAlertsEarlyWithoutNewFalseAlarms() {
        val fast = settings(sensitivity = 3, fastPartial = true)
        val finalOnly = settings(sensitivity = 3)
        var early = 0
        var charsSaved = 0
        corpus.forEach { sample ->
            val engine = CueEngine(sounds)
            var earlyAt = -1
            for (end in 1..sample.text.length) {
                val decision = engine.onPartial(sample.text.take(end), 1_000_000L, fast)
                if (decision?.alert != null && earlyAt < 0) earlyAt = end
            }
            val finalAlert = engine.onFinal(sample.text, 1_000_000L, fast).alert
            if (sample.label == "lecture") {
                assertEquals("lecture sentence alerted early: ${sample.text}", -1, earlyAt)
            }
            if (earlyAt >= 0) {
                // Never more alerts than the final-only policy would give for the same sentence.
                assertTrue("early alert without a final alert: ${sample.text}", alertsOnFinal(sample.text, finalOnly))
                assertEquals("final result repeated the early alert: ${sample.text}", null, finalAlert)
                if (sample.label == "me") {
                    early++
                    charsSaved += sample.text.length - earlyAt
                }
            }
        }
        val me = corpus.count { it.label == "me" }
        val avgChars = if (early == 0) 0.0 else charsSaved.toDouble() / early
        println(String.format(Locale.ROOT,
            "句子未完即提醒：%d/%d 句叫到本人的话，平均提前 %.1f 个字（约 %.1f 秒，含省下的 1.8 秒停顿等待）",
            early, me, avgChars, ENDPOINT_SILENCE_S + avgChars * SECONDS_PER_CHAR))
        assertTrue("early alerts: $early of $me", early >= MIN_EARLY_ALERTS)
    }

    private fun missedAt(sensitivity: Int): String {
        val settings = settings(sensitivity)
        val missed = corpus.filter { it.label == "me" && !alertsOnFinal(it.text, settings) }
        return "灵敏度 $sensitivity 漏报：" + missed.joinToString("；") { it.text }
    }

    private fun falseAlarmsAt(sensitivity: Int): String {
        val settings = settings(sensitivity)
        val wrong = corpus.filter { it.label == "lecture" && alertsOnFinal(it.text, settings) }
        return "灵敏度 $sensitivity 误报：" + wrong.joinToString("；") { it.text }
    }

    companion object {
        private val LABELS = setOf("me", "class", "lecture")
        private const val MAX_MISS_RATE_DEFAULT = 0.15
        private const val MAX_FALSE_ALARM_RATE_DEFAULT = 0.03
        private const val MAX_FALSE_ALARM_RATE_MOST_SENSITIVE = 0.10
        private const val MIN_EARLY_ALERTS = 15
        private const val ENDPOINT_SILENCE_S = 1.8
        private const val SECONDS_PER_CHAR = 0.22
    }
}
