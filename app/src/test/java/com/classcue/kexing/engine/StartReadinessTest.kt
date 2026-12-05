package com.classcue.kexing.engine

import com.classcue.kexing.model.TranscriptionModelSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StartReadinessTest {
    private fun inputs(
        size: TranscriptionModelSize = TranscriptionModelSize.MEDIUM,
        medium: Boolean = true,
        large: Boolean = true,
        battery: Boolean = true,
        dnd: Boolean = false,
        banners: Boolean = true,
        free: Long = Long.MAX_VALUE
    ) = StartReadiness.Inputs(size, medium, large, battery, dnd, banners, free)

    @Test
    fun everythingReadyMeansNoIssues() {
        assertTrue(StartReadiness.issues(inputs()).isEmpty())
    }

    @Test
    fun smallModelNeverNeedsADownload() {
        assertTrue(StartReadiness.issues(inputs(size = TranscriptionModelSize.SMALL, medium = false, large = false)).isEmpty())
    }

    @Test
    fun missingModelIsNamed() {
        val medium = StartReadiness.issues(inputs(medium = false)).single()
        assertEquals(StartReadiness.Fix.DOWNLOAD_MODEL, medium.fix)
        assertTrue(medium.title.startsWith("中档"))
        val large = StartReadiness.issues(inputs(size = TranscriptionModelSize.LARGE, large = false)).single()
        assertTrue(large.title.startsWith("大档"))
        val both = StartReadiness.issues(inputs(size = TranscriptionModelSize.LARGE, medium = false, large = false)).single()
        assertTrue(both.title.startsWith("中档和大档"))
    }

    @Test
    fun alertDeliveryProblemsAreListedInOrder() {
        val fixes = StartReadiness.issues(inputs(medium = false, battery = false, dnd = true, banners = false)).map { it.fix }
        assertEquals(
            listOf(
                StartReadiness.Fix.DOWNLOAD_MODEL,
                StartReadiness.Fix.NOTIFICATION_SETTINGS,
                StartReadiness.Fix.DND_SETTINGS,
                StartReadiness.Fix.BATTERY_SETTINGS
            ),
            fixes
        )
    }

    @Test
    fun lowStorageIsReportedAndCannotBeSilenced() {
        val mb = 1024L * 1024L
        assertTrue(StartReadiness.issues(inputs(free = 600L * mb)).isEmpty())
        val low = StartReadiness.issues(inputs(free = 300L * mb)).single()
        assertEquals(StartReadiness.Fix.STORAGE_SETTINGS, low.fix)
        assertTrue(low.detail.contains("分钟"))
        val full = StartReadiness.issues(inputs(free = 50L * mb)).single()
        assertEquals("本节课不会保存录音，提醒和转写照常进行。", full.detail)
        assertTrue(!StartReadiness.Fix.STORAGE_SETTINGS.canBeSilenced)
        assertTrue(StartReadiness.Fix.BATTERY_SETTINGS.canBeSilenced)
    }
}
