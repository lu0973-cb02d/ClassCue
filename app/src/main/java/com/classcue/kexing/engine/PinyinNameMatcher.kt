package com.classcue.kexing.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * Finds a name in a transcript by pronunciation instead of by characters, so "张薇" or "章伟" in
 * the speech-recognition output still matches the configured name "张伟".
 *
 * Syllables are compared without tones and with common Mandarin accent merges: zh/z, ch/c, sh/s,
 * n/l and the front/back nasal finals in/ing, en/eng, an/ang. The first character of a name also
 * accepts its surname reading (单 → shan, 曾 → zeng).
 *
 * @param charPinyin pinyin of one character in lower-case ASCII, or null if it is not a Han character.
 * @param surnamePinyin pinyin of a whole name using surname readings, syllables separated by spaces.
 * @param wordBounds offsets between the words of a text, both ends included, from a word list; null
 *   when there is none. It tells ordinary words from names: 理想 is one word, 章伟 is two characters.
 */
class PinyinNameMatcher(
    private val charPinyin: (Char) -> String?,
    private val surnamePinyin: (String) -> String? = { null },
    private val wordBounds: (String) -> List<Int>? = { null }
) : CueClassifier.NameSoundMatcher {
    private val charCache = ConcurrentHashMap<Char, String>()
    private val nameCache = ConcurrentHashMap<String, Readings>()

    /** Accepted readings of each character of a name, as they are and with accents merged. */
    private class Readings(val plain: List<Set<String>>) {
        val merged = plain.map { syllables -> syllables.mapTo(HashSet(), ::fuzzy) }
    }

    override fun indexOf(text: String, name: String, from: Int): Int {
        val target = readings(name)?.merged ?: return -1
        if (target.isEmpty() || text.length < target.size) return -1
        val spoken = text.map { syllable(it)?.let(::fuzzy) }
        for (start in from.coerceAtLeast(0)..spoken.size - target.size) {
            if (target.indices.all { spoken[start + it] in target[it] }) return start
        }
        return -1
    }

    /**
     * Three syllables in the order of a name hardly ever occur by chance: measured with 6,000 names on
     * 500 lecture sentences, about once in 400 lessons. Two syllables occur a hundred times as often, so
     * they must look less like speech, too.
     */
    override fun readsAsName(text: String, name: String, start: Int): Boolean {
        val end = start + name.length
        val same = readings(name)?.plain?.withIndex()?.all { (i, accepted) -> syllable(text[start + i]) in accepted } == true
        val bounds = bounds(text) ?: return same && name.length >= 3
        // 理想 is a word; 网经 in 网经常断 is cut out of another one.
        val inner = bounds.filter { it > start && it < end }
        if (inner.isEmpty() || start !in bounds || end !in bounds) return false
        if (name.length >= 3) {
            // 城市远 is 陈思远 only for someone who says chen for cheng and si for shi, and 城市 is a word.
            return same || inner.size == name.length - 1
        }
        return same && (start until end).none { text[it] in FUNCTION_WORDS } &&
            (end >= text.length || text[end] !in AFTER_ORDINARY_WORDS)
    }

    private fun bounds(text: String): List<Int>? = runCatching { wordBounds(text) }.getOrNull()

    /** Null when [name] contains characters that are not Han. */
    private fun readings(name: String): Readings? {
        nameCache[name]?.let { return it.takeIf { readings -> readings.plain.isNotEmpty() } }
        val plain = name.map { syllable(it) }
        val result = if (plain.any { it == null }) {
            Readings(emptyList())
        } else {
            val surname = runCatching { surnamePinyin(name) }.getOrNull()
                ?.trim()
                ?.split(Regex("\\s+"))
                ?.takeIf { it.size == name.length }
            Readings(plain.mapIndexed { index, reading -> setOfNotNull(reading, surname?.getOrNull(index)) })
        }
        nameCache[name] = result
        return result.takeIf { it.plain.isNotEmpty() }
    }

    private fun syllable(c: Char): String? {
        if (!isHan(c)) return null
        charCache[c]?.let { return it.ifEmpty { null } }
        val value = runCatching { charPinyin(c) }.getOrNull()
            ?.trim()
            ?.lowercase()
            ?.takeIf { SYLLABLE.matches(it) }
            .orEmpty()
        charCache[c] = value
        return value.ifEmpty { null }
    }

    companion object {
        private val SYLLABLE = Regex("[a-z]{1,6}")

        /** One-character words that are everywhere in speech and hardly ever part of a misheard name. */
        private const val FUNCTION_WORDS = "的了是为和与在有这那就也都还而则以于到从对把被向往不没会能要可上下里中" +
            "一二三四五六七八九十个我你他她它们您谁么吗呢吧啊呀哦嗯来去说看讲做用给让叫请等想先再加减乘除少带走当"

        /** What follows a word that is used as a word: 留洋的, 留洋派, 留洋成了风气. */
        private const val AFTER_ORDINARY_WORDS = "的了过着成之性型化式度率派家者们"

        fun isHan(c: Char): Boolean = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN

        /** Collapses accent-dependent distinctions so near-homophones compare equal. */
        fun fuzzy(syllable: String): String {
            var s = syllable
            s = when {
                s.startsWith("zh") -> "z" + s.drop(2)
                s.startsWith("ch") -> "c" + s.drop(2)
                s.startsWith("sh") -> "s" + s.drop(2)
                s.startsWith("n") && s != "n" && s != "ng" -> "l" + s.drop(1)
                else -> s
            }
            if (s.endsWith("ing") || s.endsWith("eng") || s.endsWith("ang")) s = s.dropLast(1)
            return s
        }
    }
}
