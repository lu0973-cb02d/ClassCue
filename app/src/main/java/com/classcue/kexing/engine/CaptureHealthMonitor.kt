package com.classcue.kexing.engine

/**
 * Notices when the microphone stops delivering usable audio while a lesson is being recorded, so
 * the student is told right away instead of finding an empty recording after class.
 *
 * Three failure modes are tracked:
 *  - **Digital silence**: every sample is exactly zero. Real rooms never sound like that; Android
 *    delivers zeros when another app or a call takes the microphone, or when the privacy toggle
 *    blocks it.
 *  - **Silenced by the system**: AudioManager's recording callback reports the client as
 *    silenced (reported by the platform, passed in through [onSystemSilenced]).
 *  - **Stalled**: no audio at all arrives for [stallMs], e.g. a driver hang.
 *
 * Pure logic with an injected clock reading per call; the caller polls [check] periodically and
 * feeds every captured chunk to [onChunk].
 */
class CaptureHealthMonitor(
    private val silenceMs: Long = DEFAULT_SILENCE_MS,
    private val stallMs: Long = DEFAULT_STALL_MS
) {
    enum class Problem { NONE, DIGITAL_SILENCE, SYSTEM_SILENCED, STALLED }

    /** A change of state that should be reported; [problem] NONE means the audio came back. */
    data class Change(val problem: Problem, val sinceMs: Long)

    private var startedAt = -1L
    private var lastChunkAt = -1L
    private var zeroSince = -1L
    private var systemSilenced = false
    private var reported = Problem.NONE

    @Synchronized
    fun start(now: Long) {
        startedAt = now
        lastChunkAt = -1L
        zeroSince = -1L
        systemSilenced = false
        reported = Problem.NONE
    }

    /** Feeds one captured chunk of 16-bit little-endian PCM. */
    @Synchronized
    fun onChunk(pcm: ByteArray, count: Int, now: Long) {
        lastChunkAt = now
        if (isAllZero(pcm, count)) {
            if (zeroSince < 0L) zeroSince = now
        } else {
            zeroSince = -1L
        }
    }

    @Synchronized
    fun onSystemSilenced(silenced: Boolean) {
        systemSilenced = silenced
    }

    /** Current problem, or a change to report since the last call (null when nothing changed). */
    @Synchronized
    fun check(now: Long): Change? {
        if (startedAt < 0L) return null
        val current = current(now)
        if (current == reported) return null
        reported = current
        val since = when (current) {
            Problem.DIGITAL_SILENCE -> zeroSince
            Problem.STALLED -> if (lastChunkAt < 0L) startedAt else lastChunkAt
            else -> now
        }
        return Change(current, (now - since).coerceAtLeast(0L))
    }

    private fun current(now: Long): Problem {
        val lastAudio = if (lastChunkAt < 0L) startedAt else lastChunkAt
        return when {
            systemSilenced -> Problem.SYSTEM_SILENCED
            // The recognizer and recorder need a moment to open the microphone at start.
            now - lastAudio >= stallMs -> Problem.STALLED
            zeroSince >= 0L && now - zeroSince >= silenceMs -> Problem.DIGITAL_SILENCE
            else -> Problem.NONE
        }
    }

    companion object {
        const val DEFAULT_SILENCE_MS = 8_000L
        const val DEFAULT_STALL_MS = 10_000L

        fun isAllZero(pcm: ByteArray, count: Int): Boolean {
            val end = count.coerceAtMost(pcm.size)
            for (i in 0 until end) if (pcm[i].toInt() != 0) return false
            return end > 0
        }
    }
}
