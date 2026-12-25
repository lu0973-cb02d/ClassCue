package com.classcue.kexing.engine

import com.classcue.kexing.model.AiTier

/** The text saved with an alert: what the models answered, or why they did not. */
object AiAnswerText {
    data class Answer(
        val tier: AiTier,
        val model: String,
        val text: String,
        /** False while the answer is still streaming; only final answers are saved. */
        val final: Boolean = true
    )

    /** @param failures reason by model name, for the models that did not answer. */
    fun answered(answers: Collection<Answer>, question: String?, failures: Map<String, String> = emptyMap()): String {
        val texts = answers
            .sortedWith(compareByDescending<Answer> { it.tier == AiTier.STRONG }.thenBy { it.model })
            .map { "【${label(it.tier)}${if (it.final) "" else " · 生成中"} · ${it.model}】\n${it.text.trim()}" }
        return (listOfNotNull(asked(question)) + texts + failures.map { "（${it.key} 没有回答：${it.value}）" })
            .joinToString("\n\n")
    }

    /** @param previous what was saved before asking again; an answer in it is kept. */
    fun failed(failures: Map<String, String>, question: String?, previous: String?): String {
        val reasons = failures.map { "${it.key}：${it.value}" }.joinToString("\n").ifEmpty { "原因不明" }
        return withPrevious(listOfNotNull(asked(question), "AI 没有回答\n$reasons").joinToString("\n\n"), previous)
    }

    fun calling(models: List<String>, question: String, previous: String?): String =
        withPrevious("${asked(question)}\n\n正在调用 ${models.joinToString("、")}…", previous)

    /** Appends the last real answer in [previous], so asking again never loses one. */
    private fun withPrevious(text: String, previous: String?): String {
        val last = previous.orEmpty().substringAfter(PREVIOUS_HEADING, previous.orEmpty()).trim()
        return if (hasAnswer(last)) "$text\n\n$PREVIOUS_HEADING\n$last" else text
    }

    private fun asked(question: String?): String? = question?.let { "【本次发送】\n${it.trim()}" }

    /** Whether [text] holds an answer and not just the reason why there is none. */
    fun hasAnswer(text: String): Boolean = HAS_ANSWER.containsMatchIn(text)

    fun label(tier: AiTier): String = if (tier == AiTier.FAST) "极速" else "强力"

    private const val PREVIOUS_HEADING = "—— 上次的回答 ——"
    private val HAS_ANSWER = Regex("^【(?:极速|强力) · .+】$", RegexOption.MULTILINE)
}
