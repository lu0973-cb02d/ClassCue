package com.classcue.kexing.engine

import java.util.concurrent.ConcurrentHashMap

/**
 * Finds a name in a transcript by pronunciation instead of by characters, so "张薇" or "章伟" in
 * the speech-recognition output still matches the configured name "张伟".
 *
 * Syllables are compared without tones and with common Mandarin accent merges: zh/z, ch/c, sh/s,
 * n/l and the front/back nasal finals in/ing, en/eng, an/ang. Characters with several readings match
 * with any of them (博 written as 薄, which is bao or bo), and the first character of a name also with
 * its surname reading (单 → shan, 曾 → zeng).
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
    private val charCache = ConcurrentHashMap<Char, Set<String>>()
    private val nameCache = ConcurrentHashMap<String, Readings>()

    /** Accepted readings of each character of a name, as they are and with accents merged. */
    private class Readings(val plain: List<Set<String>>) {
        val merged = plain.map { syllables -> syllables.mapTo(HashSet(), ::fuzzy) }
    }

    override fun indexOf(text: String, name: String, from: Int): Int {
        val target = readings(name)?.merged ?: return -1
        if (target.isEmpty() || text.length < target.size) return -1
        val spoken = text.map { c -> syllables(c).map(::fuzzy) }
        for (start in from.coerceAtLeast(0)..spoken.size - target.size) {
            if (target.indices.all { i -> spoken[start + i].any { it in target[i] } }) return start
        }
        return -1
    }

    override fun indexOfMisheardSurname(text: String, name: String, from: Int): Int {
        // One or two characters of surname and two of the given name: 周梓轩, 欧阳思远.
        val surname = name.length - GIVEN_NAME_LENGTH
        if (surname !in 1..2) return -1
        val expected = readings(name)?.merged?.take(surname) ?: return -1
        val given = name.drop(surname)
        var at = indexOf(text, given, from.coerceAtLeast(0) + surname)
        while (at >= 0) {
            val start = at - surname
            // 是移民 is not 孙一鸣: the rest must not be a word of its own.
            val word = !text.startsWith(given, at) && isWord(text, at, at + given.length)
            val near = expected.withIndex().all { (i, wanted) ->
                syllables(text[start + i]).map(::fuzzy).any { heard -> wanted.any { nearlySame(heard, it) } }
            }
            if (near && !word) return start
            at = indexOf(text, given, at + 1)
        }
        return -1
    }

    /** Whether the characters from [start] to [end] are, or belong to, one everyday word: 移民, 寺院. */
    private fun isWord(text: String, start: Int, end: Int): Boolean =
        bounds(text)?.none { it > start && it < end } ?: false

    override fun withoutRepeats(text: String): String = text.filterIndexed { i, c ->
        i == 0 || syllables(c).none { it in syllables(text[i - 1]) }
    }

    /**
     * Three syllables in the order of a name hardly ever occur by chance: measured with 6,000 names on
     * 500 lecture sentences, about once in 400 lessons. Two syllables occur a hundred times as often, so
     * they must look less like speech, too.
     */
    override fun readsAsName(text: String, name: String, start: Int): Boolean {
        val end = start + name.length
        val same = readings(name)?.plain?.withIndex()
            ?.all { (i, accepted) -> syllables(text[start + i]).any { it in accepted } } == true
        val bounds = bounds(text) ?: return same && name.length >= 3
        // 理想 is a word; 网经 in 网经常断 is cut out of another one.
        val inner = bounds.filter { it > start && it < end }
        val apart = start in bounds && end in bounds
        if (name.length >= 3) {
            // The same three syllables count wherever the words are cut: 陈思原 in 陈思原有没有问题. But
            // 城市远 is 陈思远 only for someone who says chen for cheng and si for shi, and 城市 is a word.
            return if (same) inner.isNotEmpty() else apart && inner.size == name.length - 1
        }
        if (inner.isEmpty() || !apart) return false
        // A character that the name itself has is no sign against it: 可心 for 可欣, but not 加起 for 佳琪.
        return same && name.indices.none { text[start + it] in FUNCTION_WORDS && text[start + it] != name[it] } &&
            (end >= text.length || text[end] !in AFTER_ORDINARY_WORDS || text.startsWith("过来", end))
    }

    private fun bounds(text: String): List<Int>? = runCatching { wordBounds(text) }.getOrNull()

    /** Null when [name] contains characters that are not Han. */
    private fun readings(name: String): Readings? {
        nameCache[name]?.let { return it.takeIf { readings -> readings.plain.isNotEmpty() } }
        val plain = name.map { syllables(it) }
        val result = if (plain.any { it.isEmpty() }) {
            Readings(emptyList())
        } else {
            val surname = runCatching { surnamePinyin(name) }.getOrNull()
                ?.trim()
                ?.split(Regex("\\s+"))
                ?.takeIf { it.size == name.length }
            Readings(plain.mapIndexed { index, reading -> reading + setOfNotNull(surname?.getOrNull(index)) })
        }
        nameCache[name] = result
        return result.takeIf { it.plain.isNotEmpty() }
    }

    /** Every reading of [c]; empty when it is not a Han character. */
    private fun syllables(c: Char): Set<String> {
        if (!isHan(c)) return emptySet()
        charCache[c]?.let { return it }
        val main = runCatching { charPinyin(c) }.getOrNull()?.trim()?.lowercase()?.takeIf { SYLLABLE.matches(it) }
        val value = if (main == null) emptySet() else OTHER_READINGS[c].orEmpty() + main
        charCache[c] = value
        return value
    }

    companion object {
        private val SYLLABLE = Regex("[a-z]{1,6}")
        private const val GIVEN_NAME_LENGTH = 2

        /**
         * Characters that recognizers write for names and that have more than one common reading; the
         * transliteration only knows one of them. Particles such as 的 and 了 are left out on purpose.
         */
        private val OTHER_READINGS: Map<Char, Set<String>> =
            ("薄bo,bao 还huan,hai 没mo,mei 行xing,hang 长chang,zhang 重zhong,chong 种zhong,chong 乐le,yue 朝chao,zhao " +
                "曾zeng,ceng 单shan,dan 解xie,jie 查zha,cha 盛sheng,cheng 晟sheng,cheng 参can,shen,cen 传chuan,zhuan " +
                "弹dan,tan 降jiang,xiang 角jiao,jue 觉jue,jiao 校xiao,jiao 藏cang,zang 调diao,tiao 仔zi,zai 仇qiu,chou " +
                "区qu,ou 似si,shi 柏bai,bo 伯bo,bai 泊bo,po 莘xin,shen 茜qian,xi 宿su,xiu").split(' ')
                .associate { it[0] to it.drop(1).split(',').toSet() }

        /** One-character words that are everywhere in speech and hardly ever part of a misheard name. */
        private const val FUNCTION_WORDS = "的了是为和与在有这那就也都还而则以于到从对把被向往不没会能要可上下里中" +
            "一二三四五六七八九十个我你他她它们您谁么吗呢吧啊呀哦嗯来去说看讲做用给让叫请等想先再加减乘除少带走当"

        /** What follows a word that is used as a word: 留洋的, 留洋派, 留洋成了风气. */
        private const val AFTER_ORDINARY_WORDS = "的了过着成之性型化式度率派家者们"

        fun isHan(c: Char): Boolean = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN

        /** Whether two syllables start or end alike, as a misheard surname does: 周 and 张, 马 and 那. */
        fun nearlySame(a: String, b: String): Boolean {
            if (a == b) return true
            val (startA, endA) = split(a)
            val (startB, endB) = split(b)
            return (startA.isNotEmpty() && startA == startB) || endA == endB
        }

        private fun split(syllable: String): Pair<String, String> {
            val end = syllable.indexOfFirst { it in "aeiouv" }.coerceAtLeast(0)
            return syllable.take(end) to syllable.drop(end)
        }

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
