package com.classcue.kexing.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UtteranceClockTest {
    /** 0.1 s of 16 kHz 16-bit mono audio. */
    private fun chunk() = ByteArray(3_200)

    @Test
    fun positionsCountEveryOfferedChunk() {
        val clock = UtteranceClock()
        assertEquals(0L, clock.stamp(chunk()).startSample)
        assertEquals(1_600L, clock.stamp(chunk()).startSample)
        assertEquals(3_200L, clock.stamp(chunk()).startSample)
    }

    @Test
    fun sentenceStartsAtTheFirstChunkThatProducedText() {
        val offers = UtteranceClock()
        val chunks = List(30) { offers.stamp(chunk()) }
        val sentence = UtteranceClock()
        sentence.onText(chunks[12])
        sentence.onText(chunks[13])
        assertEquals(1_200L, sentence.finishSentence(fallback = chunks[29]))
        // The next sentence starts fresh.
        sentence.onText(chunks[25])
        assertEquals(2_500L, sentence.finishSentence(fallback = chunks[29]))
    }

    @Test
    fun withoutTextTheEndingChunkIsUsedOrNothing() {
        val offers = UtteranceClock()
        val chunks = List(5) { offers.stamp(chunk()) }
        val sentence = UtteranceClock()
        assertEquals(400L, sentence.finishSentence(fallback = chunks[4]))
        assertNull(sentence.finishSentence(fallback = null))
        assertNull(sentence.finishSentence(fallback = AudioChunk.END))
    }
}
