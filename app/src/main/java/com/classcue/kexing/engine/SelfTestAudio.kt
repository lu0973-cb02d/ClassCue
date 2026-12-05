package com.classcue.kexing.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns the WAV file a text-to-speech engine writes into the 16 kHz mono 16-bit PCM the
 * recognizers take. Kept free of Android types for testing.
 */
object SelfTestAudio {
    const val SAMPLE_RATE = 16_000

    class Pcm(val sampleRate: Int, val channels: Int, val samples: ShortArray)

    /** Reads a PCM WAV; throws [IllegalArgumentException] for anything else. */
    fun parseWav(bytes: ByteArray): Pcm {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") { "不是 WAV 文件" }
        var offset = 12
        var sampleRate = 0
        var channels = 0
        var bits = 0
        var format = 0
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val declared = buffer.getInt(offset + 4)
            val body = offset + 8
            // Some engines leave the data size as 0 or -1 while streaming; take the rest of the file then.
            val size = if (declared <= 0 || body + declared > bytes.size) bytes.size - body else declared
            when (id) {
                "fmt " -> {
                    format = buffer.getShort(body).toInt() and 0xffff
                    channels = buffer.getShort(body + 2).toInt()
                    sampleRate = buffer.getInt(body + 4)
                    bits = buffer.getShort(body + 14).toInt()
                }
                "data" -> {
                    // 1 = PCM; 0xFFFE = WAVE_FORMAT_EXTENSIBLE, which TTS engines use for plain PCM too.
                    require(format == 1 || format == 0xFFFE) { "不支持的 WAV 编码 $format" }
                    require(bits == 16) { "不支持 $bits 位音频" }
                    require(channels in 1..2 && sampleRate in 8_000..48_000) { "不支持的声道或采样率" }
                    val count = size / 2
                    val samples = ShortArray(count) { buffer.getShort(body + it * 2) }
                    return Pcm(sampleRate, channels, samples)
                }
            }
            offset = body + size + (size and 1)
        }
        throw IllegalArgumentException("WAV 文件里没有音频")
    }

    /** Mixes down to mono and resamples linearly to [SAMPLE_RATE]. */
    fun toMono16k(pcm: Pcm): ShortArray {
        val frames = pcm.samples.size / pcm.channels
        val mono = FloatArray(frames) { frame ->
            var sum = 0f
            for (channel in 0 until pcm.channels) sum += pcm.samples[frame * pcm.channels + channel]
            sum / pcm.channels
        }
        if (pcm.sampleRate == SAMPLE_RATE) return ShortArray(frames) { mono[it].toInt().toShort() }
        val outCount = (frames.toLong() * SAMPLE_RATE / pcm.sampleRate).toInt()
        val step = pcm.sampleRate.toDouble() / SAMPLE_RATE
        return ShortArray(outCount) { index ->
            val position = index * step
            val left = position.toInt().coerceAtMost(frames - 1)
            val right = (left + 1).coerceAtMost(frames - 1)
            val fraction = (position - left).toFloat()
            (mono[left] + (mono[right] - mono[left]) * fraction).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    /** Little-endian bytes with [beforeMs] and [afterMs] of silence around the speech. */
    fun toPcmBytes(samples: ShortArray, beforeMs: Int, afterMs: Int): ByteArray {
        val before = SAMPLE_RATE * beforeMs / 1000
        val after = SAMPLE_RATE * afterMs / 1000
        val buffer = ByteBuffer.allocate((before + samples.size + after) * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(before) { buffer.putShort(0) }
        samples.forEach { buffer.putShort(it) }
        repeat(after) { buffer.putShort(0) }
        return buffer.array()
    }
}
