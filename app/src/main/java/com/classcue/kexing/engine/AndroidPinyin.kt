package com.classcue.kexing.engine

import android.icu.text.BreakIterator
import android.icu.text.Transliterator
import java.util.Locale

/**
 * Pinyin and Chinese word boundaries from the ICU data that ships with Android. If a device build
 * lacks the Han-Latin rules, sound-alike name matching is simply turned off and exact matching still
 * works. Without the word list, two-character names need clearer signs of being called.
 */
object AndroidPinyin {
    @Volatile private var cached: PinyinNameMatcher? = null
    @Volatile private var unavailable = false

    fun matcher(): PinyinNameMatcher? {
        cached?.let { return it }
        if (unavailable) return null
        return synchronized(this) {
            cached ?: runCatching {
                val plain = Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower")
                val names = runCatching {
                    Transliterator.getInstance("Han-Latin/Names; Latin-ASCII; Lower")
                }.getOrNull()
                PinyinNameMatcher(
                    charPinyin = { c -> synchronized(plain) { plain.transliterate(c.toString()) } },
                    surnamePinyin = { name -> names?.let { synchronized(it) { it.transliterate(name) } } },
                    wordBounds = ::wordBounds
                )
            }.onFailure { unavailable = true }.getOrNull()?.also { cached = it }
        }
    }

    private fun wordBounds(text: String): List<Int> {
        val words = BreakIterator.getWordInstance(Locale.CHINESE)
        words.setText(text)
        return generateSequence(words.first()) { words.next().takeIf { it != BreakIterator.DONE } }.toList()
    }
}
