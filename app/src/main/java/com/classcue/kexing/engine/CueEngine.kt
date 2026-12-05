package com.classcue.kexing.engine

import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.AutoAnswerScope
import java.util.ArrayDeque
import java.util.Locale

/**
 * Decides, sentence by sentence, whether the student should be alerted. Pure logic with no Android
 * dependencies, so the alert policy (follow-up window, cooldown, roll-call upgrade, automatic AI
 * rate limit and the partial-result fast path) can be tested and measured on a corpus.
 *
 * Calls are expected from the recognizer thread; every public method is synchronized so the
 * manual AI retry path can read the context from another thread.
 */
class CueEngine(private val nameSounds: CueClassifier.NameSoundMatcher?) {

    data class Settings(
        val classifier: ClassifierConfig,
        val followupWindowMs: Long,
        val cooldownMs: Long,
        val contextBeforeMs: Long,
        /** Cue types whose alerts send the text to AI automatically; empty when auto answer is off. */
        val autoAnswerTypes: Set<CueType>,
        val autoAiLimitPer10Min: Int,
        /** Alert from a stable partial result when the evidence is strong (see [onPartial]). */
        val fastPartialAlerts: Boolean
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
                fastPartialAlerts = settings.fastPartialAlerts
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
        val autoAi: AutoAi,
        /** True when the alert came from a stable partial result before the sentence ended. */
        val early: Boolean
    )

    /** [result] is what the classifier concluded (shown in the UI); [alert] is non-null to notify. */
    data class Decision(val result: CueResult, val alert: Alert?)

    private data class Line(val text: String, val at: Long)

    private val history = ArrayDeque<Line>()
    private var identityArmedUntil = 0L
    private var lastAlertAt = 0L
    private var lastAlertKey = ""
    private var autoAiLimiter: Pair<Int, SlidingWindowLimiter>? = null

    /** Strong-evidence signature seen in the previous partial of the current sentence. */
    private var previousPartialSignature: String? = null
    /** The current sentence already alerted from a partial; its final result must not alert again. */
    private var earlyAlertedSentence = false

    @Synchronized
    fun reset() {
        history.clear()
        identityArmedUntil = 0L
        lastAlertAt = 0L
        lastAlertKey = ""
        previousPartialSignature = null
        earlyAlertedSentence = false
    }

    /** A finished sentence from the recognizer. */
    @Synchronized
    fun onFinal(rawText: String, now: Long, settings: Settings): Decision {
        val text = rawText.trim()
        previousPartialSignature = null
        val alreadyAlerted = earlyAlertedSentence
        earlyAlertedSentence = false
        if (text.isEmpty()) return Decision(CueResult.none(0.0, "没有可分析的文字"), null)

        history.addLast(Line(text, now))
        trimHistory(now)

        val config = settings.classifier
        if (CueClassifier.mentionsIdentity(text, config, nameSounds)) {
            identityArmedUntil = now + settings.followupWindowMs
        }
        val explicitQuestion = CueClassifier.hasExplicitQuestionSignal(text)
        if (now < identityArmedUntil && explicitQuestion) {
            identityArmedUntil = now + settings.followupWindowMs
        }
        val classified = CueClassifier.classify(text, config, nameSounds)
        val raw = if (!classified.shouldAlert() && now < identityArmedUntil && explicitQuestion) {
            CueResult(CueType.DIRECT_QUESTION, RiskLevel.MEDIUM, 0.74, "你的称呼刚刚出现，附带后续课堂问题")
        } else classified
        val contextWindow = contextWindow(now, settings)
        val result = upgradeRollCall(raw, contextWindow)
        if (!result.shouldAlert()) return Decision(result, null)
        if (alreadyAlerted) {
            // The same sentence alerted a moment ago from its partial result.
            lastAlertAt = now
            lastAlertKey = dedupeKey(text)
            return Decision(result, null)
        }
        if (isDuplicate(text, now, settings)) return Decision(result, null)
        return Decision(result, alert(result, contextWindow, now, settings, early = false))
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
        if (!settings.fastPartialAlerts || earlyAlertedSentence) return null
        val text = CueClassifier.normalize(rawText)
        val signature = strongSignature(text, settings.classifier)
        val stable = signature != null && signature == previousPartialSignature
        previousPartialSignature = signature
        if (!stable) return null

        val result = upgradeRollCall(
            CueClassifier.classify(text, settings.classifier, null),
            contextWindow(now, settings, rawText.trim())
        )
        if (!result.shouldAlert()) return null
        if (isDuplicate(text, now, settings)) return null
        earlyAlertedSentence = true
        val early = CueResult(result.type, result.risk, result.confidence, result.reason + "（句子未完即提醒）")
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
        val autoAi = if (result.type in settings.autoAnswerTypes) {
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

    private fun isDuplicate(text: String, now: Long, settings: Settings): Boolean {
        val key = dedupeKey(text)
        return now - lastAlertAt < settings.cooldownMs &&
            lastAlertKey.isNotEmpty() &&
            (key.contains(lastAlertKey) || lastAlertKey.contains(key))
    }

    /** Roll call plus a question in the recent context is the teacher asking this student. */
    private fun upgradeRollCall(result: CueResult, contextWindow: String): CueResult =
        if (result.type == CueType.ROLL_CALL && CueClassifier.looksLikeQuestion(contextWindow)) {
            CueResult(
                CueType.DIRECT_QUESTION,
                if (result.risk == RiskLevel.LOW) RiskLevel.MEDIUM else result.risk,
                maxOf(result.confidence, 0.76),
                "检测到你的称呼，附带最近的课堂问题"
            )
        } else result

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
