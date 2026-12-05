package com.classcue.kexing.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageGuardTest {
    private val mb = 1024L * 1024L

    @Test
    fun levelsFollowTheThresholds() {
        assertEquals(StorageGuard.Level.OK, StorageGuard.level(2_000L * mb))
        assertEquals(StorageGuard.Level.OK, StorageGuard.level(500L * mb))
        assertEquals(StorageGuard.Level.LOW, StorageGuard.level(499L * mb))
        assertEquals(StorageGuard.Level.LOW, StorageGuard.level(100L * mb))
        assertEquals(StorageGuard.Level.CRITICAL, StorageGuard.level(99L * mb))
        assertEquals(StorageGuard.Level.CRITICAL, StorageGuard.level(0L))
    }

    @Test
    fun minutesLeftCountsOnlySpaceAboveTheStopLine() {
        // One hour of WAV above the stop line.
        assertEquals(60L, StorageGuard.minutesLeft(StorageGuard.STOP_BYTES + StorageGuard.WAV_BYTES_PER_HOUR))
        assertEquals(0L, StorageGuard.minutesLeft(StorageGuard.STOP_BYTES))
        assertEquals(0L, StorageGuard.minutesLeft(10L * mb))
    }
}
