package com.classcue.kexing.engine

import android.content.Context
import android.os.storage.StorageManager
import java.io.File

/**
 * Free space decides whether the lesson audio can still be saved. Alerts and transcription do not
 * need the disk, so running out of space only ever stops the WAV file, never the listening.
 */
object StorageGuard {
    /** 16 kHz, 16-bit mono PCM. */
    const val WAV_BYTES_PER_HOUR = 16_000L * 2L * 3_600L

    /** Below this, warn: about four hours of WAV, one long day of lessons. */
    const val LOW_BYTES = 500L * 1024L * 1024L

    /** Below this, stop saving audio so the database and the system keep working. */
    const val STOP_BYTES = 100L * 1024L * 1024L

    enum class Level { OK, LOW, CRITICAL }

    fun level(freeBytes: Long): Level = when {
        freeBytes < STOP_BYTES -> Level.CRITICAL
        freeBytes < LOW_BYTES -> Level.LOW
        else -> Level.OK
    }

    /** Minutes of WAV that still fit before audio saving stops. */
    fun minutesLeft(freeBytes: Long): Long =
        (freeBytes - STOP_BYTES).coerceAtLeast(0L) * 60L / WAV_BYTES_PER_HOUR

    /** Space the app may still use in [directory], including cache the system would clear for it. */
    fun freeBytes(context: Context, directory: File): Long = runCatching {
        val storage = context.getSystemService(StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(directory))
    }.getOrDefault(Long.MAX_VALUE)
}
