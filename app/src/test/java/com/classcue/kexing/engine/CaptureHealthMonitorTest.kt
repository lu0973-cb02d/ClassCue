package com.classcue.kexing.engine

import com.classcue.kexing.engine.CaptureHealthMonitor.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureHealthMonitorTest {
    private val zeros = ByteArray(3_200)
    private val sound = ByteArray(3_200) { if (it % 2 == 0) 40 else 0 }

    private fun feed(monitor: CaptureHealthMonitor, chunk: ByteArray, from: Long, to: Long) {
        var t = from
        while (t < to) {
            monitor.onChunk(chunk, chunk.size, t)
            t += 100L
        }
    }

    @Test
    fun normalAudioReportsNothing() {
        val monitor = CaptureHealthMonitor()
        monitor.start(0L)
        feed(monitor, sound, 0L, 30_000L)
        assertNull(monitor.check(30_000L))
    }

    @Test
    fun quietRoomIsNotSilence() {
        val monitor = CaptureHealthMonitor()
        monitor.start(0L)
        val hiss = ByteArray(3_200) { if (it == 7) 1 else 0 }
        feed(monitor, hiss, 0L, 30_000L)
        assertNull(monitor.check(30_000L))
    }

    @Test
    fun digitalSilenceIsReportedOnceAndRecoveryIsReported() {
        val monitor = CaptureHealthMonitor(silenceMs = 8_000L)
        monitor.start(0L)
        feed(monitor, sound, 0L, 5_000L)
        feed(monitor, zeros, 5_000L, 12_000L)
        assertNull(monitor.check(12_000L))
        feed(monitor, zeros, 12_000L, 14_000L)
        assertEquals(Problem.DIGITAL_SILENCE, monitor.check(14_000L)?.problem)
        feed(monitor, zeros, 14_000L, 20_000L)
        assertNull(monitor.check(20_000L))
        feed(monitor, sound, 20_000L, 20_500L)
        assertEquals(Problem.NONE, monitor.check(20_500L)?.problem)
    }

    @Test
    fun noAudioAtAllIsAStall() {
        val monitor = CaptureHealthMonitor(stallMs = 10_000L)
        monitor.start(0L)
        feed(monitor, sound, 0L, 2_000L)
        assertNull(monitor.check(9_000L))
        val change = monitor.check(12_500L)
        assertEquals(Problem.STALLED, change?.problem)
        assertEquals(10_600L, change?.sinceMs)
    }

    @Test
    fun systemSilencedWins() {
        val monitor = CaptureHealthMonitor()
        monitor.start(0L)
        feed(monitor, sound, 0L, 1_000L)
        monitor.onSystemSilenced(true)
        assertEquals(Problem.SYSTEM_SILENCED, monitor.check(1_000L)?.problem)
        monitor.onSystemSilenced(false)
        assertEquals(Problem.NONE, monitor.check(1_100L)?.problem)
    }

    @Test
    fun nothingBeforeStart() {
        assertNull(CaptureHealthMonitor().check(100_000L))
    }
}
