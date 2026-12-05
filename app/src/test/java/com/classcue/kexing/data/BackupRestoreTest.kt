package com.classcue.kexing.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.classcue.kexing.engine.CueType
import com.classcue.kexing.engine.RiskLevel
import com.classcue.kexing.model.HistoryEvent
import com.classcue.kexing.model.TranscriptRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupRestoreTest {
    private lateinit var context: Application
    private lateinit var history: HistoryStore
    private lateinit var settings: SettingsStore
    private lateinit var schedule: ScheduleStore
    private lateinit var recordings: RecordingRepository
    private lateinit var previous: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        history = HistoryStore(context)
        settings = SettingsStore(context)
        schedule = ScheduleStore(context)
        recordings = RecordingRepository(context)
        previous = File(context.noBackupFilesDir, "history-before-restore.db")
        history.reload()
    }

    @After
    fun tearDown() = history.close()

    private fun transcript(text: String, at: Long) =
        TranscriptRecord(createdAt = at, text = text, recordingName = "class_1000.wav", courseName = "高数")

    private fun backup(includeRecordings: Boolean = true): ByteArray = ByteArrayOutputStream().also {
        BackupArchive.write(context, history, recordings, it, includeRecordings, "0.3.2", 21, now = 5L)
    }.toByteArray()

    private fun restore(bytes: ByteArray) = BackupArchive.restore(
        context, history, settings, schedule, recordings, ByteArrayInputStream(bytes), previous
    )

    @Test
    fun restoreBringsBackHistoryAndSettingsAndOnlyAddsRecordings() {
        history.insertTranscript(transcript("原来的第一句", 1_000L))
        history.insert(
            HistoryEvent(
                createdAt = 1_500L, type = CueType.ROLL_CALL, risk = RiskLevel.HIGH, transcript = "李明华来回答",
                confidence = 0.9, reason = "", recordingName = "class_1000.wav", courseName = "高数"
            )
        )
        settings.update { it.copy(displayName = "李明华", studentId = "20240001") }
        schedule.update { it.copy(semesterStart = LocalDate.of(2026, 9, 1), reminderLeadMinutes = 15) }
        val kept = File(recordings.directory, "class_1000.wav").apply { writeBytes(ByteArray(100) { 1 }) }
        val added = File(recordings.directory, "class_2000.m4a").apply { writeBytes(ByteArray(50) { 2 }) }
        recordings.refresh()

        val bytes = backup()
        val names = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            generateSequence { zip.nextEntry?.name }.toList()
        }
        assertEquals(BackupArchive.MANIFEST, names.first())
        assertTrue(names.containsAll(listOf("recordings/class_1000.wav", "recordings/class_2000.m4a")))

        // Things change after the backup was made.
        history.insertTranscript(transcript("备份之后才说的", 3_000L))
        settings.update { it.copy(displayName = "别人", studentId = "") }
        schedule.update { it.copy(semesterStart = null) }
        kept.writeBytes(ByteArray(10) { 3 })
        added.delete()

        val result = restore(bytes)

        assertEquals(1, result.recordingsAdded)
        assertEquals(1, result.recordingsKept)
        assertEquals(listOf("原来的第一句"), history.transcripts.value.map { it.text })
        assertEquals(listOf("李明华来回答"), history.events.value.map { it.transcript })
        assertEquals("李明华", settings.settings.value.displayName)
        assertEquals("20240001", settings.settings.value.studentId)
        assertEquals(LocalDate.of(2026, 9, 1), schedule.timetable.value.semesterStart)
        assertEquals(15, schedule.timetable.value.reminderLeadMinutes)
        assertEquals("a recording already on the phone is not overwritten", 10L, kept.length())
        assertEquals(50L, added.length())
        // The history that was replaced is kept and still holds the later sentence.
        assertTrue(previous.exists())
        HistoryStore.checkRestorable(previous)
        // The restored database keeps working.
        history.insertTranscript(transcript("恢复之后又说的", 4_000L))
        assertEquals(2, history.transcripts.value.size)
    }

    @Test
    fun backupWithoutRecordingsHasNoAudio() {
        File(recordings.directory, "class_1000.wav").writeBytes(ByteArray(100))
        recordings.refresh()

        val names = ZipInputStream(ByteArrayInputStream(backup(includeRecordings = false))).use { zip ->
            generateSequence { zip.nextEntry?.name }.toList()
        }

        assertEquals(listOf(BackupArchive.MANIFEST, BackupArchive.PREFERENCES, BackupArchive.DATABASE), names)
    }

    @Test
    fun aFileThatIsNotABackupChangesNothing() {
        history.insertTranscript(transcript("不能丢的一句", 1_000L))
        val notBackup = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("photo.jpg"))
                zip.write(ByteArray(10))
                zip.closeEntry()
            }
        }.toByteArray()

        assertThrows(IllegalStateException::class.java) { restore(notBackup) }
        assertThrows(IllegalStateException::class.java) { restore("not a zip".toByteArray()) }
        assertEquals(listOf("不能丢的一句"), history.transcripts.value.map { it.text })
        assertFalse(previous.exists())
    }

    @Test
    fun aBackupFromANewerVersionIsRefusedBeforeAnythingChanges() {
        history.insertTranscript(transcript("不能丢的一句", 1_000L))
        val newer = rewrite(backup()) { name, data ->
            if (name == BackupArchive.MANIFEST) String(data).replace("\"databaseVersion\": 6", "\"databaseVersion\": 99").toByteArray() else data
        }

        val error = assertThrows(IllegalStateException::class.java) { restore(newer) }

        assertTrue(error.message.orEmpty().contains("升级"))
        assertEquals(listOf("不能丢的一句"), history.transcripts.value.map { it.text })
    }

    @Test
    fun entriesOutsideTheRecordingsFolderAreIgnored() {
        val bytes = backup()
        val withEscape = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                ZipInputStream(ByteArrayInputStream(bytes)).use { source ->
                    generateSequence { source.nextEntry }.forEach { entry ->
                        zip.putNextEntry(ZipEntry(entry.name)); zip.write(source.readBytes()); zip.closeEntry()
                    }
                }
                zip.putNextEntry(ZipEntry("recordings/../../escaped.wav")); zip.write(ByteArray(5)); zip.closeEntry()
            }
        }.toByteArray()

        val result = restore(withEscape)

        assertEquals(0, result.recordingsAdded)
        assertFalse(File(recordings.directory.parentFile?.parentFile, "escaped.wav").exists())
        assertFalse(File(recordings.directory.parentFile, "escaped.wav").exists())
    }

    @Test
    fun deletingALessonRemovesItsRowsAndKeepsTheOthers() {
        history.insertTranscript(transcript("这节课的一句", 1_000L))
        history.insertTranscript(TranscriptRecord(createdAt = 9_000L, text = "另一节课", recordingName = "class_9000.wav", courseName = "英语"))
        history.reload()
        val lesson = history.lessonSummaries.value.single { it.recordingName == "class_1000.wav" }

        val removed = history.deleteLesson(lesson)

        assertEquals(1, removed)
        assertEquals(listOf("另一节课"), history.transcripts.value.map { it.text })
        assertEquals(listOf("class_9000.wav"), history.lessonSummaries.value.map { it.recordingName })
    }

    private fun rewrite(bytes: ByteArray, change: (String, ByteArray) -> ByteArray): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                ZipInputStream(ByteArrayInputStream(bytes)).use { source ->
                    generateSequence { source.nextEntry }.forEach { entry ->
                        zip.putNextEntry(ZipEntry(entry.name))
                        zip.write(change(entry.name, source.readBytes()))
                        zip.closeEntry()
                    }
                }
            }
        }.toByteArray()
}
