package com.classcue.kexing.engine

import com.classcue.kexing.model.AppSettings
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Measures the alert policy on sentences whose authors had seen neither the rules nor each other's
 * work. The first four sets were later used to find gaps in the rules and to train [RollCallModel].
 * `blind-f.tsv` and `blind-lessons.tsv` never were, so their numbers are the fairest. The name is also
 * replaced by characters that sound the same, which is how a speech recognizer often spells it. The
 * bounds keep later changes from trading one for another.
 */
class BlindCorpusTest {
    private val sounds = icuNameMatcher()

    private data class Sample(val label: String, val text: String, val name: String)

    private fun corpus(file: String): List<Sample> =
        requireNotNull(javaClass.getResourceAsStream("/cue-corpus/$file")) { "$file is missing" }
            .bufferedReader(Charsets.UTF_8).readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line ->
                val parts = line.split('\t')
                require(parts[0] in LABELS && parts.size == if (parts[0] == "lookalike") 3 else 2) { "bad line: $line" }
                Sample(parts[0], parts[1], parts.getOrElse(2) { NAME })
            }

    private fun alert(text: String, alias: Boolean = true, name: String = NAME, sensitivity: Int = 3): CueResult? {
        val settings = CueEngine.Settings.from(
            AppSettings(
                displayName = name,
                aliases = if (alias) listOf(name.drop(1)) else emptyList(),
                studentId = "2023110482",
                sensitivity = sensitivity
            )
        )
        return CueEngine(sounds).onFinal(text, 1_000_000L, settings).alert?.result
    }

    private class Rate(val label: String, val wrong: List<String>, val total: Int) {
        val value get() = wrong.size.toDouble() / total
        override fun toString() = String.format(Locale.ROOT, "%-24s %3d/%3d = %4.1f%%", label, wrong.size, total, value * 100)
    }

    private fun measure(file: String): Map<String, Rate> {
        val rows = corpus(file)
        fun of(label: String) = rows.filter { it.label == label }
        val result = LinkedHashMap<String, Rate>()
        fun put(key: String, label: String, samples: List<Sample>, wrong: (Sample) -> Boolean) {
            if (samples.isNotEmpty()) result[key] = Rate(label, samples.filter(wrong).map { it.text }, samples.size)
        }
        for (alias in listOf(true, false)) {
            val with = if (alias) "有称呼" else "无称呼"
            SPELLINGS.forEach { spelling ->
                put("me:$spelling:$alias", "漏：$spelling $with", of("me")) { alert(it.text.replace(NAME, spelling), alias) == null }
            }
        }
        // Two-character names, spelled right and as something that sounds the same.
        for ((name, spelling) in SHORT_NAMES) {
            put("short:$name:$spelling", "漏：$name 写成 $spelling", of("me").filter { "思远" !in it.text.replace(NAME, "") }) {
                alert(it.text.replace(NAME, spelling), alias = false, name = name) == null
            }
        }
        put("rollcall", "漏：宣布点名", of("rollcall")) { alert(it.text) == null }
        put("someone", "漏：找人回答没念名字", of("someone")) { alert(it.text) == null }
        put("lecture", "误报：讲课", of("lecture")) { alert(it.text) != null }
        put("lecturePersonal", "误报：讲课说成叫到你", of("lecture")) { alert(it.text)?.personal == true }
        put("lookalike", "误报：像名字的普通词", of("lookalike")) { alert(it.text, alias = false, name = it.name) != null }
        put("lookalikePersonal", "  其中说成叫到你", of("lookalike")) { alert(it.text, alias = false, name = it.name)?.personal == true }
        return result
    }

    @Test
    fun missesAndFalseAlarmsStayRare() {
        for (file in FILES) {
            val rates = measure(file)
            println("== $file")
            rates.values.forEach { println(it) }
            rates.filterKeys { it != "someone" }.values.filter { it.wrong.isNotEmpty() }
                .forEach { println("  ${it.label.trim()}：${it.wrong.joinToString("｜")}") }

            fun atMost(limit: Double, key: String) {
                val rate = rates[key] ?: return
                assertTrue("$file ${rate.label} ${rate.value}: ${rate.wrong}", rate.value <= limit)
            }
            SPELLINGS.forEach { atMost(0.03, "me:$it:true") }
            SHORT_NAMES.forEach { (name, spelling) ->
                atMost(if (spelling == WORD) 0.20 else 0.05, "short:$name:$spelling")
            }
            atMost(if (file == "blind-f.tsv") 0.25 else 0.05, "rollcall")
            atMost(0.02, "lecture")
            atMost(0.0, "lecturePersonal")
            atMost(0.10, "lookalike")
        }
    }

    /**
     * A thousand sentences are one long lesson, so even one in a thousand would be a false alarm in each. Every
     * sentence is judged on its own: in a real lesson only the first of several within minutes would alert.
     */
    @Test
    fun wholeLessonsAreNotTakenForARollCall() {
        val sentences = requireNotNull(javaClass.getResourceAsStream("/cue-corpus/blind-lessons.tsv")).bufferedReader(Charsets.UTF_8).readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t')[1] }
        assertTrue("${sentences.size}", sentences.size > 1_000)
        val wrong = sentences.filter { alert(it)?.type == CueType.ROLL_CALL }
        println("误报：整节课当成点名 ${wrong.size}/${sentences.size}：${wrong.joinToString("｜")}")
        assertTrue("$wrong", wrong.size <= 1)
    }

    companion object {
        private val FILES = listOf("blind-a.tsv", "blind-b.tsv", "blind-c.tsv", "blind-d.tsv", "blind-f.tsv")
        private const val NAME = "陈思远"
        /** Sounds like 李想, but is an everyday word: it counts only when somebody is clearly being called. */
        private const val WORD = "理想"
        private val SHORT_NAMES = listOf("张伟" to "张伟", "张伟" to "章薇", "陈晨" to "沉晨", "刘洋" to "留洋", "李想" to "理想", "高峰" to "高峰")
        private val SPELLINGS = listOf(NAME, "沉思远", "陈思源", "沉四元")
        private val LABELS = setOf("rollcall", "me", "someone", "lecture", "lookalike")
    }
}
