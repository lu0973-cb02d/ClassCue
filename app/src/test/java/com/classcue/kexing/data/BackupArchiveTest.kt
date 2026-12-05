package com.classcue.kexing.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupArchiveTest {
    private val manifest = BackupArchive.Manifest(
        format = 1, createdAt = 1_733_380_000_000L, appVersionName = "0.3.2", appVersionCode = 21,
        databaseVersion = 6, recordingCount = 2, recordingBytes = 5_000_000_000L
    )

    @Test
    fun manifestRoundTrips() {
        assertEquals(manifest, BackupArchive.decodeManifest(BackupArchive.encodeManifest(manifest)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun manifestFromAnotherAppIsRejected() {
        BackupArchive.decodeManifest("""{"format":1,"createdAt":1,"databaseVersion":1}""")
    }

    @Test
    fun newerBackupsAreRefused() {
        assertNull(BackupArchive.incompatibility(manifest, currentDatabaseVersion = 6))
        assertNull(BackupArchive.incompatibility(manifest.copy(databaseVersion = 3), currentDatabaseVersion = 6))
        assertNotNull(BackupArchive.incompatibility(manifest.copy(databaseVersion = 7), currentDatabaseVersion = 6))
        assertNotNull(BackupArchive.incompatibility(manifest.copy(format = 2), currentDatabaseVersion = 6))
    }

    @Test
    fun preferencesKeepTheirTypes() {
        val values = mapOf(
            "classcue_settings" to mapOf(
                "display_name" to "李明华",
                "sensitivity" to 3,
                "ai_enabled" to true,
                "started_at" to 1_733_380_000_123L,
                "gain" to 1.25f,
                "keywords" to setOf("点名", "回答")
            ),
            "classcue_timetable" to emptyMap<String, Any>()
        )

        val decoded = BackupArchive.decodePreferences(BackupArchive.encodePreferences(values))

        assertEquals(values, decoded)
        assertTrue(decoded.getValue("classcue_settings")["started_at"] is Long)
        assertTrue(decoded.getValue("classcue_settings")["gain"] is Float)
    }

    @Test
    fun onlyPlainRecordingNamesAreAccepted() {
        assertTrue(BackupArchive.isRecordingName("class_1733380000000.wav"))
        assertTrue(BackupArchive.isRecordingName("class_1733380000000.m4a"))
        assertFalse(BackupArchive.isRecordingName("../class_1.wav"))
        assertFalse(BackupArchive.isRecordingName("sub/class_1.wav"))
        assertFalse(BackupArchive.isRecordingName("class_1.wav.partial"))
        assertFalse(BackupArchive.isRecordingName("notes.txt"))
    }
}
