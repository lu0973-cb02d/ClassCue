package com.classcue.kexing.engine

/**
 * What the alert rules say to many sentences, as text that can be kept, compared and reviewed.
 *
 * A row is a sentence with a blank, [BLANK], and the result that most fillers of the blank lead to. Fillers
 * with another result are named after it:
 *
 *     ～点名的同学	-----	点点点点点强=下面、现在
 *
 * A result has one character per situation, [SILENT] for no alert, and then how strongly the phone
 * vibrates: once if it is always the same, otherwise for each alert (`--班叫叫中强强`). `/` separates
 * different settings. A sentence that is not listed stays silent, and one without a result has not been
 * judged yet.
 */
internal class AlertBaseline(
    private val fillers: List<String>,
    private val rows: Map<String, List<String?>>
) {
    /**
     * [sentence], which is [row] with the blank filled in, was [was] and is [now]: null when there is no
     * result yet, and when the sentence is not judged any more.
     */
    class Change(val row: String, val sentence: String, val was: String?, val now: String?) {
        private val pairs = if (was == null || now == null) emptyList() else sideBySide(was, now)
        val lost = pairs.any { (a, b) -> a != NO_ALERT && b == NO_ALERT }
        val weaker = !lost && pairs.any { (a, b) -> b != NO_ALERT && STRENGTHS.indexOf(b[1]) < STRENGTHS.indexOf(a.getOrElse(1) { ' ' }) }
        val gained = !lost && !weaker && pairs.any { (a, b) -> a == NO_ALERT && b != NO_ALERT }
        val same = was != null && now != null && pairs.all { (a, b) -> a == b }
    }

    val sentences: Set<String> get() = rows.keys

    fun changesSince(old: AlertBaseline): List<Change> {
        val judged = rows.flatMap { (row, results) ->
            val before = old.rows[row]
            fillers.mapIndexed { i, filler ->
                val at = old.fillers.indexOf(filler)
                Change(row, fill(row, filler), if (before != null && at >= 0) before[at] else SILENT.toString(), results[i])
            }
        }.filterNot { it.same }
        // Otherwise a sentence could leave the lists together with the rule that it checks.
        val gone = old.rows.flatMap { (row, results) ->
            old.fillers.mapIndexedNotNull { i, filler ->
                val was = results[i]
                if (was == null || silent(was) || (row in rows && filler in fillers)) null else Change(row, fill(row, filler), was, null)
            }
        }
        return judged + gone
    }

    /** @param all also list the sentences that never alert. */
    fun toText(head: String, all: Boolean): String = buildString {
        head.lines().forEach { append("# ").append(it).append('\n') }
        if (fillers.size > 1) append(FILLERS).append('\t').append(fillers.joinToString(LIST) { it.ifEmpty { NOTHING } }).append('\n')
        for ((row, results) in rows) {
            if (!all && results.all { it == null || silent(it) }) continue
            val groups = fillers.indices.groupBy { results[it] }.entries.sortedByDescending { it.value.size }
            append(row).append('\t').append(groups.first().key)
            for ((result, at) in groups.drop(1)) {
                append('\t').append(result).append('=').append(at.joinToString(LIST) { fillers[it].ifEmpty { NOTHING } })
            }
            append('\n')
        }
    }

    companion object {
        const val BLANK = "～"
        const val SILENT = '-'
        private const val NO_ALERT = "$SILENT"
        /** By [RiskLevel]: two short pulses, two longer ones, three. */
        private const val STRENGTHS = "弱中强"
        /** Starts the line that lists the fillers. Not [BLANK] alone: that is a sentence, the bare name. */
        private const val FILLERS = "$BLANK 换成"
        private const val NOTHING = "（无）"
        private const val LIST = "、"
        /** Rows shown per kind of change; the report file has them all. */
        private const val SHOWN_ROWS = 12
        private const val SHOWN_SENTENCES = 6

        /** A filler may say in brackets whose phone is listening: 理想(李想). */
        fun spoken(filler: String): String = filler.substringBefore('(')

        private fun fill(row: String, filler: String) = row.replace(BLANK, spoken(filler)) + filler.removePrefix(spoken(filler))

        private fun silent(result: String) = result.all { it == SILENT || it == '/' }

        /** What the phone does in each situation. */
        fun write(results: List<CueResult?>): String {
            val strengths = results.filterNotNull().map { STRENGTHS[it.risk.ordinal] }
            return results.joinToString("") { kind(it) } + if (strengths.distinct().size > 1) strengths.joinToString("") else strengths.take(1).joinToString("")
        }

        private fun kind(result: CueResult?): String = when (result?.type) {
            null -> NO_ALERT
            CueType.ROLL_CALL -> when {
                result.personal -> "叫"
                // Kept apart, or the model could hide that a rule has stopped working.
                result.reason == CueClassifier.REASON_LIKELY_OPENING -> "猜"
                else -> "点"
            }
            CueType.DIRECT_QUESTION -> "问"
            else -> "班"
        }

        /** The reverse of [write] for each of the settings: 叫强 or [NO_ALERT] for every situation. */
        private fun read(result: String): List<List<String>> = result.split('/').map { part ->
            val kinds = part.takeWhile { it !in STRENGTHS }
            val strengths = part.drop(kinds.length)
            val alerts = kinds.count { it != SILENT }
            require(kinds.isNotEmpty() && strengths.all { it in STRENGTHS } && strengths.length in setOf(minOf(1, alerts), alerts)) { "看不懂的结果：$result" }
            var next = 0
            kinds.map { if (it == SILENT) NO_ALERT else "$it${strengths[if (strengths.length == 1) 0 else next++]}" }
        }

        /** The two results in every situation. Settings with the same result are written once, silence everywhere as [SILENT]. */
        private fun sideBySide(a: String, b: String): List<Pair<String, String>> {
            val both = listOf(a, b).map(::read)
            val settings = both.maxOf { it.size }
            val situations = both.maxOf { it[0].size }
            require(both.all { it.size == 1 || it.size == settings }) { "结果的段数不同：$a 和 $b" }
            fun all(result: List<List<String>>) = (0 until settings).flatMap { i ->
                val part = if (result.size == 1) result[0] else result[i]
                if (part == listOf(NO_ALERT)) List(situations) { NO_ALERT } else part
            }
            val (before, after) = both.map(::all)
            require(before.size == after.size) { "结果的长度不同：$a 和 $b" }
            return before.zip(after)
        }

        fun parse(text: String): AlertBaseline {
            val lines = text.removePrefix("\uFEFF").lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.trimEnd().split('\t') }
            val fillers = lines.firstOrNull { it[0] == FILLERS }?.get(1)?.split(LIST)?.map { if (it == NOTHING) "" else it } ?: listOf("")
            val rows = lines.filter { it[0] != FILLERS }
            val twice = rows.groupingBy { it[0] }.eachCount().filterValues { it > 1 }.keys
            require(twice.isEmpty()) { "基线里有重复的句子：${twice.joinToString(LIST)}" }
            return AlertBaseline(fillers, rows.associate { cells ->
                val results = Array(fillers.size) { cells.getOrNull(1) }
                for (group in cells.drop(2)) {
                    val (result, names) = group.split('=', limit = 2)
                    names.split(LIST).forEach { results[fillers.indexOf(if (it == NOTHING) "" else it)] = result }
                }
                cells[0] to results.asList()
            })
        }

        fun report(changes: List<Change>, everything: Boolean = false): String = buildString {
            fun section(title: String, list: List<Change>) {
                if (list.isEmpty()) return
                append("\n$title ${list.size} 句\n")
                val groups = list.groupBy { Triple(it.row, it.was, it.now) }.entries.sortedByDescending { it.value.size }
                for ((key, same) in if (everything) groups else groups.take(SHOWN_ROWS)) {
                    val shown = if (everything) same else same.take(SHOWN_SENTENCES)
                    append("  ${key.second ?: "没有记录"} → ${key.third ?: "不再检查"}  ${shown.joinToString(LIST) { it.sentence }}")
                    append(if (shown.size < same.size) " 等 ${same.size} 句\n" else "\n")
                }
                if (!everything && groups.size > SHOWN_ROWS) append("  …还有 ${groups.size - SHOWN_ROWS} 类\n")
            }
            val (known, rest) = changes.partition { it.was != null && it.now != null }
            section("不再提醒（原来会震动，现在不会；漏掉点名比多震一次严重）", known.filter { it.lost })
            section("不再检查（原来会提醒，句子却从清单里消失了）", rest.filter { it.now == null })
            section("震动变弱了", known.filter { it.weaker })
            section("新增提醒（原来不震动，或者是清单里新加的句子）", known.filter { it.gained })
            section("提醒的类型或强弱变了", known.filter { !it.lost && !it.weaker && !it.gained })
            section("还没有记录结果（先看现在的结果对不对，不对就改规则）", rest.filter { it.was == null })
        }
    }
}
