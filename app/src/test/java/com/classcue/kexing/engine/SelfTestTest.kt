package com.classcue.kexing.engine

import com.classcue.kexing.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SelfTestTest {
    private fun wav(
        sampleRate: Int,
        channels: Int,
        samples: ShortArray,
        format: Int = 1,
        extraChunk: Boolean = false,
        dataSize: Int? = null
    ): ByteArray {
        val extra = if (extraChunk) 8 + 3 + 1 else 0 // odd-sized LIST chunk plus its pad byte
        val buffer = ByteBuffer.allocate(44 + extra + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + extra + samples.size * 2).put("WAVE".toByteArray())
        buffer.put("fmt ".toByteArray()).putInt(16).putShort(format.toShort()).putShort(channels.toShort())
            .putInt(sampleRate).putInt(sampleRate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
        if (extraChunk) buffer.put("LIST".toByteArray()).putInt(3).put(byteArrayOf(1, 2, 3, 0))
        buffer.put("data".toByteArray()).putInt(dataSize ?: (samples.size * 2))
        samples.forEach { buffer.putShort(it) }
        return buffer.array()
    }

    @Test
    fun readsTheWavATtsEngineWrites() {
        val samples = ShortArray(2_400) { (it % 100 * 50).toShort() }

        val pcm = SelfTestAudio.parseWav(wav(24_000, 1, samples, extraChunk = true))

        assertEquals(24_000, pcm.sampleRate)
        assertEquals(1, pcm.channels)
        assertTrue(samples.contentEquals(pcm.samples))
    }

    @Test
    fun acceptsExtensibleFormatAndAStreamingDataSize() {
        val samples = ShortArray(100) { 7 }

        val pcm = SelfTestAudio.parseWav(wav(16_000, 1, samples, format = 0xFFFE, dataSize = -1))

        assertEquals(100, pcm.samples.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsSomethingElse() {
        SelfTestAudio.parseWav("not a wav file at all".toByteArray())
    }

    @Test
    fun resamplesTo16kMono() {
        val stereo = ShortArray(22_050 * 2) { if (it % 2 == 0) 1_000 else 3_000 }

        val mono = SelfTestAudio.toMono16k(SelfTestAudio.Pcm(22_050, 2, stereo))

        assertEquals(16_000, mono.size)
        assertTrue(mono.all { it.toInt() == 2_000 })
    }

    @Test
    fun padsSilenceAroundTheSpeech() {
        val bytes = SelfTestAudio.toPcmBytes(ShortArray(10) { 1 }, beforeMs = 500, afterMs = 1_000)

        assertEquals((8_000 + 10 + 16_000) * 2, bytes.size)
        assertEquals(0, bytes[0].toInt())
        assertEquals(1, bytes[16_000].toInt())
    }

    private val settings = AppSettings(displayName = "李明华", aliases = listOf("明华"))

    @Test
    fun theSpokenSentenceAlertsWhenHeardCorrectly() {
        val sentence = SelfTestJudge.sentence(settings)
        val heard = listOf(
            SelfTestJudge.Heard("李明华", isFinal = false),
            SelfTestJudge.Heard("李明华请你来回答", isFinal = false),
            SelfTestJudge.Heard(sentence.trimEnd('。'), isFinal = true)
        )

        val verdict = SelfTestJudge.evaluate(heard, settings, null, startAt = 1_000_000L)

        assertNotNull(verdict.alert)
        assertTrue(verdict.nameHeard)
        assertTrue(verdict.passed)
        assertEquals("李明华，请你来回答一下这个问题", verdict.heardText)
    }

    @Test
    fun aMisheardNameExplainsWhatToChange() {
        val heard = listOf(SelfTestJudge.Heard("你明天请你来回答一下这个问题", isFinal = true))

        val verdict = SelfTestJudge.evaluate(heard, settings, null, startAt = 1_000_000L)

        // "请你来回答" alerts on its own, but without the name the self-test must not pass.
        assertNotNull(verdict.alert)
        assertFalse(verdict.nameHeard)
        assertFalse(verdict.passed)
        assertTrue(SelfTestJudge.noAlertAdvice(verdict, settings).contains("我可能被叫到的称呼"))
    }

    @Test
    fun anAliasCountsAsTheName() {
        val heard = listOf(SelfTestJudge.Heard("明华请你来回答一下这个问题", isFinal = true))

        assertTrue(SelfTestJudge.evaluate(heard, settings, null, startAt = 1_000_000L).passed)
    }

    @Test
    fun lectureWithoutAnyCueDoesNotPass() {
        val heard = listOf(SelfTestJudge.Heard("今天我们讲机会成本", isFinal = true))

        val verdict = SelfTestJudge.evaluate(heard, settings, null, startAt = 1_000_000L)

        assertNull(verdict.alert)
        assertTrue(SelfTestJudge.noAlertAdvice(verdict, settings).contains("没有触发提醒"))
    }

    @Test
    fun nothingHeardSaysSo() {
        val verdict = SelfTestJudge.evaluate(emptyList(), settings, null, startAt = 0L)

        assertEquals("", verdict.heardText)
        assertEquals("识别器没有输出文字。", SelfTestJudge.noAlertAdvice(verdict, settings))
    }
}
