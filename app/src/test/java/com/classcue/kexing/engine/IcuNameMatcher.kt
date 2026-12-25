package com.classcue.kexing.engine

import com.ibm.icu.text.BreakIterator
import com.ibm.icu.text.Transliterator
import java.util.Locale

/** The same pinyin and word data as [AndroidPinyin], from the ICU library instead of the phone. */
internal fun icuNameMatcher(): PinyinNameMatcher {
    val plain = Transliterator.getInstance("Han-Latin; Latin-ASCII; Lower")
    val names = Transliterator.getInstance("Han-Latin/Names; Latin-ASCII; Lower")
    return PinyinNameMatcher(
        charPinyin = { plain.transliterate(it.toString()) },
        surnamePinyin = { names.transliterate(it) },
        wordBounds = { text ->
            val words = BreakIterator.getWordInstance(Locale.CHINESE)
            words.setText(text)
            generateSequence(words.first()) { words.next().takeIf { it != BreakIterator.DONE } }.toList()
        }
    )
}
