package com.classcue.kexing.data

import com.classcue.kexing.engine.CueClassifier
import com.classcue.kexing.engine.CueType
import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.CueFeedback
import com.classcue.kexing.model.HistoryEvent
import com.classcue.kexing.model.TranscriptRecord

/**
 * Turns the student's verdicts into lines in the format of the alert evaluation corpus
 * (`app/src/test/resources/cue-corpus/sentences.tsv`), so real classroom sentences can replace the
 * hand-written ones. The student's own name, aliases and student ID are swapped for the corpus's
 * placeholder student; everything else stays as recognized and must be reviewed before sharing.
 */
object FeedbackCorpus {
    data class Items(val events: List<HistoryEvent>, val missed: List<TranscriptRecord>)

    /** The placeholder student of the corpus header. */
    const val PLACEHOLDER_NAME = "陈思远"
    const val PLACEHOLDER_ALIAS = "思远"
    const val PLACEHOLDER_ID = "2023110482"

    data class Line(val label: String, val text: String)

    fun lines(items: Items, settings: AppSettings): List<Line> {
        val anonymize = anonymizer(settings)
        val fromEvents = items.events.mapNotNull { event ->
            val label = when (event.feedback) {
                CueFeedback.FALSE_ALARM -> "lecture"
                CueFeedback.USEFUL -> when {
                    event.type == CueType.GENERAL_QUESTION -> "class"
                    event.reason.startsWith(CueClassifier.REASON_ROLL_CALL_OPENING) -> "rollcall"
                    else -> "me"
                }
                CueFeedback.NONE -> return@mapNotNull null
            }
            // The alert text carries the lines before it; the last one is what raised the alert.
            val trigger = event.transcript.lines().lastOrNull { it.isNotBlank() } ?: return@mapNotNull null
            Line(label, anonymize(trigger))
        }
        val fromMissed = items.missed.map { Line("me", anonymize(it.text)) }
        return (fromEvents + fromMissed).filter { it.text.isNotBlank() }.distinct()
    }

    fun write(items: Items, settings: AppSettings): String = buildString {
        appendLine("# 课醒提醒反馈语料（由用户标记导出）")
        appendLine("# 学生设置已替换为：姓名 $PLACEHOLDER_NAME，称呼 $PLACEHOLDER_ALIAS，学号 $PLACEHOLDER_ID。")
        appendLine("# me = 应当提醒（标为“有用”的点名/问我，或标为漏报的句子）；class = 有用的全班提问；rollcall = 老师宣布点名或签到；lecture = 误报。")
        appendLine("# 课程内容和其他同学的名字没有替换，分享前请逐行检查并删改。")
        lines(items, settings).forEach { appendLine("${it.label}\t${it.text}") }
    }

    private fun anonymizer(settings: AppSettings): (String) -> String {
        // Longest first, so a full name is replaced before an alias that is part of it.
        val replacements = buildList {
            settings.displayName.trim().takeIf { it.isNotEmpty() }?.let { add(it to PLACEHOLDER_NAME) }
            settings.studentId.trim().takeIf { it.isNotEmpty() }?.let { add(it to PLACEHOLDER_ID) }
            settings.aliases.map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it to PLACEHOLDER_ALIAS) }
        }.sortedByDescending { it.first.length }
        return { text ->
            replacements.fold(text.replace('\t', ' ')) { acc, (from, to) -> acc.replace(from, to) }
        }
    }
}
