package com.classcue.kexing.engine

import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.AutoAnswerScope
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.abs

/**
 * Decides, sentence by sentence, whether the student should be alerted. Pure logic with no Android
 * dependencies, so the alert policy (follow-up window, cooldown, roll-call upgrade, automatic AI
 * rate limit and the partial-result fast path) can be tested and measured on a corpus.
 *
 * Calls are expected from the recognizer thread; every public method is synchronized so the
 * manual AI retry path can read the context from another thread.
 */
class CueEngine(
    private val nameSounds: CueClassifier.NameSoundMatcher?,
    private val guessOpening: (String, ClassifierConfig) -> CueResult = CueClassifier::guessOpening
) {

    data class Settings(
        val classifier: ClassifierConfig,
        val followupWindowMs: Long,
        val cooldownMs: Long,
        val contextBeforeMs: Long,
        /** Cue types whose alerts send the text to AI automatically; empty when auto answer is off. */
        val autoAnswerTypes: Set<CueType>,
        val autoAiLimitPer10Min: Int,
        /** Alert from a stable partial result when the evidence is strong (see [onPartial]). */
        val fastPartialAlerts: Boolean,
        /** Whether a sentence may alert because it sounds like a roll call as a whole (see [guess]). */
        val guessRollCalls: Boolean
    ) {
        companion object {
            fun from(settings: AppSettings): Settings = Settings(
                classifier = settings.classifierConfig(),
                followupWindowMs = settings.followupWindowSeconds * 1_000L,
                cooldownMs = settings.eventCooldownSeconds * 1_000L,
                contextBeforeMs = settings.contextBeforeSeconds * 1_000L,
                autoAnswerTypes = if (settings.aiEnabled && settings.autoAnswer) {
                    when (settings.autoAnswerScope) {
                        AutoAnswerScope.DIRECTED_AT_ME -> setOf(CueType.DIRECT_QUESTION)
                        AutoAnswerScope.ALL_QUESTIONS -> setOf(CueType.DIRECT_QUESTION, CueType.GENERAL_QUESTION)
                    }
                } else emptySet(),
                autoAiLimitPer10Min = settings.aiAutoLimitPer10Min,
                fastPartialAlerts = settings.fastPartialAlerts,
                guessRollCalls = settings.guessRollCalls
            )
        }
    }

    /** What to do about the automatic AI answer of an alert. */
    sealed interface AutoAi {
        data object Off : AutoAi
        /** Send [question] with the earlier lesson text [context] (never a repeat of the question). */
        data class Send(val context: String) : AutoAi
        data class Limited(val limit: Int, val waitMinutes: Long) : AutoAi
    }

    data class Alert(
        val result: CueResult,
        /** The teacher's recent words that triggered the alert, oldest first, one line each. */
        val contextWindow: String,
        /** Always [AutoAi.Off] for an [early] alert: half a question is not worth sending. */
        val autoAi: AutoAi,
        /** True when the alert came from a stable partial result before the sentence ended. */
        val early: Boolean
    )

    /**
     * [result] is what the classifier concluded (shown in the UI); [alert] is non-null to notify.
     *
     * [revision] is non-null when the sentence that raised the last early alert has ended: it is the
     * same alert with the whole sentence, its final type and the AI request. It replaces the early
     * one quietly; the student was already notified.
     */
    data class Decision(val result: CueResult, val alert: Alert?, val revision: Alert? = null)

    private data class Line(val text: String, val at: Long)

    private val history = ArrayDeque<Line>()
    private var identityArmedUntil = 0L
    /** When the student was last named. */
    private var identityAt = NEVER
    private var lastAlertAt = 0L
    private var lastAlertKey = ""
    private var lastAlertType = CueType.NONE
    private var openingAlertAt = NEVER
    /** The last alert about any roll call, and the last one that was only a guess. */
    private var rollCallAlertAt = NEVER
    private var guessAlertAt = NEVER
    private var autoAiLimiter: Pair<Int, SlidingWindowLimiter>? = null

    /** Strong-evidence signature seen in the previous partial of the current sentence. */
    private var previousPartialSignature: String? = null
    /** What the current sentence already alerted as from a partial; its final result only revises it. */
    private var earlyResult: CueResult? = null
    private var earlyAt = NEVER

    /** The recognizer was restarted: the sentence it was working on will never be finished. */
    @Synchronized
    fun abandonSentence() {
        previousPartialSignature = null
        earlyResult = null
    }

    @Synchronized
    fun reset() {
        history.clear()
        identityArmedUntil = 0L
        identityAt = NEVER
        lastAlertAt = 0L
        lastAlertKey = ""
        lastAlertType = CueType.NONE
        openingAlertAt = NEVER
        rollCallAlertAt = NEVER
        guessAlertAt = NEVER
        previousPartialSignature = null
        earlyResult = null
    }

    /** A finished sentence from the recognizer. */
    @Synchronized
    fun onFinal(rawText: String, now: Long, settings: Settings): Decision {
        val text = rawText.trim()
        previousPartialSignature = null
        // A sentence does not last that long, so this is another one and the end of the first was lost.
        val early = earlyResult?.takeIf { now - earlyAt <= SENTENCE_MAX_MS }
        earlyResult = null
        if (text.isEmpty()) return Decision(CueResult.none(0.0, "没有可分析的文字"), null)

        val config = settings.classifier
        val named = CueClassifier.mentionsIdentity(text, config, nameSounds)
        // "李明华怎么没来" after this student's name is about the next one on the list.
        val explicitQuestion = CueClassifier.hasExplicitQuestionSignal(text) && !CueClassifier.aboutAttendance(text)
        val sinceNamed = now - identityAt
        if (named || (now < identityArmedUntil && explicitQuestion)) {
            identityArmedUntil = now + settings.followupWindowMs
        }

        val classified = CueClassifier.classify(text, config, nameSounds)
        val followsName = !named && now < identityArmedUntil
        val raw = when {
            !classified.shouldAlert() && now < identityArmedUntil && explicitQuestion ->
                CueResult(CueType.DIRECT_QUESTION, RiskLevel.MEDIUM, 0.74, "你的称呼刚刚出现，附带后续课堂问题", true)
            // "陈思远。""你来说一下为什么": the second sentence goes to the student just named. One
            // that starts with somebody else's name does not.
            classified.type == CueType.GENERAL_QUESTION && followsName &&
                sinceNamed <= SAME_PERSON_MS && STARTS_WITH_YOU.containsMatchIn(CueClassifier.normalize(text)) &&
                settings.classifier.detectQuestions ->
                CueResult(CueType.DIRECT_QUESTION, RiskLevel.MEDIUM, 0.80, "刚叫到你，接着向你提问", true)
            else -> classified
        }
        // Before this sentence joins the history: it is judged by what was said before it.
        val result = upgradeRollCall(raw, text, now)
        if (named) identityAt = now
        history.addLast(Line(text, now))
        trimHistory(now)
        val contextWindow = contextWindow(now, settings)
        if (early != null) {
            // The same sentence alerted a moment ago from its partial result. Its last words often
            // hold the question, so the alert now gets all of it.
            val whole = if (result.shouldAlert()) result else early
            return Decision(result, null, alert(whole, contextWindow, now, settings, early = false))
        }
        if (!result.shouldAlert()) return guess(result, text, contextWindow, now, settings)
        if (isDuplicate(text, result, now, settings)) return Decision(result, null)
        return Decision(result, alert(result, contextWindow, now, settings, early = false))
    }

    /**
     * Nothing known was said, but it may sound like the start of a roll call. Such an alert leaves no trace in
     * what the other alerts depend on, so they come exactly as they would without it.
     */
    private fun guess(result: CueResult, text: String, contextWindow: String, now: Long, settings: Settings): Decision {
        if (!settings.guessRollCalls) return Decision(result, null)
        // A roll call goes on for minutes with "谁没来", "我记一下"; the student knows by then.
        if (now - maxOf(rollCallAlertAt, guessAlertAt) < GUESS_REPEAT_MS) return Decision(result, null)
        val guess = guessOpening(text, settings.classifier)
        if (!guess.shouldAlert()) return Decision(result, null)
        guessAlertAt = now
        return Decision(guess, Alert(guess, contextWindow, AutoAi.Off, early = false))
    }

    /**
     * A partial (still changing) result of the sentence being spoken. Partial text is noisy, so
     * this only alerts on strong evidence that has stayed put:
     *  - the full name (two or more characters) or the student ID; a two-character-or-longer alias
     *    together with a roll-call or explicit question cue; or a user-defined strong keyword;
     *  - the classifier alerts on the partial text at the configured sensitivity;
     *  - the same evidence was already present in the previous partial of this sentence;
     *  - the matched words are not among the last [PARTIAL_TAIL_GUARD] characters, which the
     *    recognizer is still revising.
     * Sound-alike name matches and the follow-up window are left to the final result.
     */
    @Synchronized
    fun onPartial(rawText: String, now: Long, settings: Settings): Decision? {
        if (!settings.fastPartialAlerts || (earlyResult != null && now - earlyAt <= SENTENCE_MAX_MS)) return null
        val text = CueClassifier.normalize(rawText)
        val signature = strongSignature(text, settings.classifier)
        val stable = signature != null && signature == previousPartialSignature
        previousPartialSignature = signature
        if (!stable) return null

        val result = upgradeRollCall(CueClassifier.classify(text, settings.classifier, null), rawText.trim(), now)
        if (!result.shouldAlert()) return null
        if (isDuplicate(text, result, now, settings)) return null
        earlyResult = result
        earlyAt = now
        val early = CueResult(result.type, result.risk, result.confidence, result.reason + "（句子未完即提醒）", result.personal)
        return Decision(early, alert(early, contextWindow(now, settings, rawText.trim()), now, settings, early = true))
    }

    /** Earlier lesson text for an AI request, without the lines already in [question]. */
    @Synchronized
    fun aiContext(question: String, limit: Int = AI_CONTEXT_LINES): String {
        val asked = question.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        return history.map { it.text }
            .filter { it !in asked }
            .takeLast(limit)
            .joinToString("\n")
    }

    private fun alert(result: CueResult, contextWindow: String, now: Long, settings: Settings, early: Boolean): Alert {
        lastAlertAt = now
        lastAlertKey = dedupeKey(contextWindow.lineSequence().lastOrNull().orEmpty())
        lastAlertType = result.type
        if (opensRollCall(result)) openingAlertAt = now
        if (result.type == CueType.ROLL_CALL) rollCallAlertAt = now
        val autoAi = if (!early && result.type in settings.autoAnswerTypes) {
            val limiter = limiter(settings.autoAiLimitPer10Min)
            if (limiter.tryAcquire(now)) {
                AutoAi.Send(aiContext(contextWindow))
            } else {
                val waitMinutes = ((limiter.waitMs(now) + 59_999L) / 60_000L).coerceAtLeast(1L)
                AutoAi.Limited(settings.autoAiLimitPer10Min.coerceIn(1, 30), waitMinutes)
            }
        } else AutoAi.Off
        return Alert(result, contextWindow, autoAi, early)
    }

    /**
     * The same words heard twice (re-segmented by the recognizer, or simply repeated) alert once per
     * cooldown. A sentence that says more does not count as the same: "陈思远" followed by "陈思远，你来
     * 回答为什么选 C" is the question itself.
     */
    private fun isDuplicate(text: String, result: CueResult, now: Long, settings: Settings): Boolean {
        // "下面点名", "念到名字的答到", "花名册呢": one roll call, one alert that it has started.
        if (opensRollCall(result) && now - openingAlertAt < OPENING_REPEAT_MS) return true
        if (now - lastAlertAt >= settings.cooldownMs || lastAlertKey.isEmpty()) return false
        if (result.type == CueType.DIRECT_QUESTION && lastAlertType != CueType.DIRECT_QUESTION) return false
        val key = dedupeKey(text)
        return (key.contains(lastAlertKey) || lastAlertKey.contains(key)) &&
            abs(key.length - lastAlertKey.length) <= SAME_WORDS_SLACK
    }

    /** Not any roll call without the student's name: "将博文你来回答" may be the student, badly misheard. */
    private fun opensRollCall(result: CueResult): Boolean =
        result.type == CueType.ROLL_CALL && result.reason.startsWith(CueClassifier.REASON_ROLL_CALL_OPENING)

    /** A name right after a question to the class is the teacher asking this student. */
    private fun upgradeRollCall(result: CueResult, text: String, now: Long): CueResult {
        if (result.type != CueType.ROLL_CALL || !result.personal) return result
        if (!CueClassifier.asksForAnAnswer(text) && !justAsked(now)) return result
        return CueResult(
            CueType.DIRECT_QUESTION,
            if (result.risk == RiskLevel.LOW) RiskLevel.MEDIUM else result.risk,
            maxOf(result.confidence, 0.76),
            "检测到你的称呼，附带最近的课堂问题",
            true
        )
    }

    /** Only what was just said counts, and nothing from before a roll call: there a name is one of many. */
    private fun justAsked(now: Long): Boolean = history.toList().takeLast(QUESTION_LOOKBACK_LINES)
        .takeLastWhile { now - it.at <= QUESTION_LOOKBACK_MS && !CueClassifier.opensRollCall(it.text) }
        .any { CueClassifier.asksForAnAnswer(it.text) }

    /**
     * Recent final sentences within the context window, plus [pending] (a partial result) when
     * given; consecutive duplicates are dropped.
     */
    private fun contextWindow(now: Long, settings: Settings, pending: String? = null): String {
        val cutoff = now - settings.contextBeforeMs
        val lines = history.filter { it.at >= cutoff }.map { it.text } + listOfNotNull(pending)
        return lines.map { it.trim() }
            .filter { it.isNotEmpty() }
            .fold(mutableListOf<String>()) { acc, line ->
                if (acc.lastOrNull() != line) acc += line
                acc
            }
            .joinToString("\n")
    }

    private fun trimHistory(now: Long) {
        while (history.size > HISTORY_MAX_LINES ||
            (history.isNotEmpty() && history.first.at < now - HISTORY_MAX_MS)
        ) {
            history.removeFirst()
        }
    }

    private fun limiter(limitSetting: Int): SlidingWindowLimiter {
        val limit = limitSetting.coerceIn(1, 30)
        autoAiLimiter?.let { (current, limiter) -> if (current == limit) return limiter }
        return SlidingWindowLimiter(limit, AUTO_AI_WINDOW_MS).also { autoAiLimiter = limit to it }
    }

    companion object {
        /** Characters at the end of a partial result that are still likely to be revised. */
        const val PARTIAL_TAIL_GUARD = 2
        /** Two alerts within the cooldown are the same words when their lengths differ by at most this. */
        private const val SAME_WORDS_SLACK = 3
        /** How far back a question still belongs to the name that follows it. */
        private const val QUESTION_LOOKBACK_LINES = 2
        private const val QUESTION_LOOKBACK_MS = 20_000L
        /** "你来说一下" within this long after a name goes to the student who was named. */
        private const val SAME_PERSON_MS = 20_000L
        /** Longer than the recognizer lets a sentence get. */
        private const val SENTENCE_MAX_MS = 40_000L
        /** Phrases of one roll call alert once within this time. */
        private const val OPENING_REPEAT_MS = 45_000L
        /** After an alert about a roll call, nothing that only sounds like one alerts for this long. */
        private const val GUESS_REPEAT_MS = 180_000L
        private const val NEVER = Long.MIN_VALUE / 2
        private val STARTS_WITH_YOU = Regex("^(?:好|来|那|嗯|对|就|请|行|啊|哎|那个)*你(?!们)")
        const val AI_CONTEXT_LINES = 20
        private const val HISTORY_MAX_LINES = 80
        private const val HISTORY_MAX_MS = 10L * 60L * 1_000L
        private const val AUTO_AI_WINDOW_MS = 10L * 60L * 1_000L

        fun dedupeKey(text: String): String =
            text.lowercase(Locale.ROOT).replace(Regex("[\\s，。！？、,.!?]"), "")

        /**
         * The strong evidence in a normalized partial, or null. The signature names what matched
         * so a change of evidence between partials does not count as stable.
         */
        internal fun strongSignature(text: String, config: ClassifierConfig): String? {
            val settled = text.dropLast(PARTIAL_TAIL_GUARD)
            if (settled.isEmpty()) return null
            config.customKeywords
                .map { CueClassifier.normalize(it) }
                .firstOrNull { it.isNotEmpty() && settled.contains(it) }
                ?.let { return "keyword:$it" }
            // The full name or the student ID is rare enough in a lecture to count on its own.
            val studentId = CueClassifier.normalize(config.studentId)
            if (studentId.length >= 4 && CueClassifier.mentionsStudentId(settled, studentId)) return "id:$studentId"
            val name = CueClassifier.normalize(config.displayName)
            if (name.length >= 2 && settled.contains(name)) return "name:$name"
            // An alias is often an ordinary word, so it also needs the teacher to be calling or asking.
            val alias = config.aliases
                .map { CueClassifier.normalize(it) }
                .firstOrNull { it.length >= 2 && settled.contains(it) }
                ?: return null
            val addressed = CueClassifier.containsCallCue(settled) || CueClassifier.hasExplicitQuestionSignal(settled)
            return if (addressed) "alias:$alias" else null
        }
    }
}
