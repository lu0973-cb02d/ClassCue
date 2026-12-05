package com.classcue.kexing.engine

/**
 * A piece of the lesson audio and where it starts in the recording, counted in samples at the
 * microphone side. Chunks the recognizer has to skip when it falls behind still advance the
 * count, so positions keep matching the WAV file.
 */
class AudioChunk(val pcm: ByteArray, val startSample: Long) {
    companion object {
        /** Queue marker that ends recognition. Compared by identity. */
        val END = AudioChunk(ByteArray(0), -1L)

        fun samplesToMs(samples: Long, sampleRate: Int = PcmRecordingEngine.SAMPLE_RATE): Long =
            samples * 1_000L / sampleRate
    }
}

/**
 * Hands out recording positions for the chunks offered to a recognizer, and remembers where the
 * sentence being recognized started: at the chunk whose decoding first produced text for it.
 */
class UtteranceClock {
    private var offeredSamples = 0L
    private var sentenceStart = -1L

    /** Wraps [pcm] with its position; call from the single thread that offers audio. */
    fun stamp(pcm: ByteArray): AudioChunk =
        AudioChunk(pcm, offeredSamples).also { offeredSamples += pcm.size / 2 }

    /** Call after decoding [chunk] produced text for the current sentence. */
    fun onText(chunk: AudioChunk) {
        if (sentenceStart < 0L && chunk.startSample >= 0L) sentenceStart = chunk.startSample
    }

    /** Start of the sentence that just ended, in milliseconds into the recording, and resets. */
    fun finishSentence(fallback: AudioChunk?): Long? {
        val start = sentenceStart.takeIf { it >= 0L } ?: fallback?.startSample?.takeIf { it >= 0L }
        sentenceStart = -1L
        return start?.let { AudioChunk.samplesToMs(it) }
    }
}
