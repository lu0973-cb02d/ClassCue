package com.classcue.kexing.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import com.classcue.kexing.engine.CueResult
import com.classcue.kexing.engine.CueType
import com.classcue.kexing.engine.RiskLevel
import com.classcue.kexing.model.ArchiveAssembler
import com.classcue.kexing.model.ArchiveFilter
import com.classcue.kexing.model.CueFeedback
import com.classcue.kexing.model.FeedbackStats
import com.classcue.kexing.model.HistoryArchiveSnapshot
import com.classcue.kexing.model.HistoryEvent
import com.classcue.kexing.model.LessonSummary
import com.classcue.kexing.model.SearchHit
import com.classcue.kexing.model.TranscriptRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal const val LEGACY_DAY_MS = 86_400_000L

internal fun buildLessonSummarySql(
    whereSelection: String?,
    limit: Int?,
    offset: Int
): String = buildString {
    append(
        """SELECT course_name, recording_name,
            MIN(created_at) AS started_at, MAX(created_at) AS ended_at,
            SUM(transcript_count) AS transcript_count, SUM(event_count) AS event_count
            FROM (
                SELECT course_name, recording_name, created_at, 1 AS transcript_count, 0 AS event_count FROM transcripts
                UNION ALL
                SELECT course_name, recording_name, created_at, 0 AS transcript_count, 1 AS event_count FROM events
            ) archive_rows""".trimIndent()
    )
    if (whereSelection != null) append(" WHERE $whereSelection")
    appendLine()
    append(
        """GROUP BY course_name,
            CASE WHEN recording_name IS NULL OR TRIM(recording_name) = ''
            THEN '__legacy_day_' || CAST(created_at / $LEGACY_DAY_MS AS INTEGER)
            ELSE recording_name END
            ORDER BY started_at DESC""".trimIndent()
    )
    if (limit != null) append(" LIMIT $limit OFFSET $offset")
}

class HistoryStore(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {
    companion object {
        private const val DATABASE_NAME = "classcue_history.db"
        private const val DATABASE_VERSION = HistorySchema.DATABASE_VERSION
        private const val EVENT_PREVIEW_LIMIT = "300"
        private const val TRANSCRIPT_PREVIEW_LIMIT = "2000"

        /** Throws with a message for the student unless [file] is a history this version can open. */
        fun checkRestorable(file: File) {
            val opened = runCatching {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
            }.getOrElse { error("备份里的课堂记录已损坏") }
            opened.use { db ->
                check(db.version in 1..DATABASE_VERSION) { "备份里的课堂记录来自更新版本的课醒，请先升级" }
                val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
                    buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
                }
                check("events" in tables && "transcripts" in tables) { "备份里的课堂记录已损坏" }
                val integrity = db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
                check(integrity == "ok") { "备份里的课堂记录已损坏" }
            }
        }
    }

    private val databaseFile: File = context.getDatabasePath(DATABASE_NAME)

    private val _events = MutableStateFlow<List<HistoryEvent>>(emptyList())
    val events: StateFlow<List<HistoryEvent>> = _events
    private val _transcripts = MutableStateFlow<List<TranscriptRecord>>(emptyList())
    val transcripts: StateFlow<List<TranscriptRecord>> = _transcripts
    private val _feedbackStats = MutableStateFlow(FeedbackStats())
    val feedbackStats: StateFlow<FeedbackStats> = _feedbackStats
    private val _lessonSummaries = MutableStateFlow<List<LessonSummary>>(emptyList())
    val lessonSummaries: StateFlow<List<LessonSummary>> = _lessonSummaries

    init {
        // Write-ahead logging lets the history screen read while a lesson is being saved, so
        // neither waits for the other. The -wal/-shm files are excluded from backups like the db.
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at INTEGER NOT NULL,
                type TEXT NOT NULL,
                risk TEXT NOT NULL,
                transcript TEXT NOT NULL,
                confidence REAL NOT NULL,
                reason TEXT NOT NULL,
                answer TEXT,
                recording_name TEXT,
                recording_offset_ms INTEGER,
                course_name TEXT NOT NULL DEFAULT '',
                feedback INTEGER NOT NULL DEFAULT 0
            )""".trimIndent()
        )
        createTranscriptTable(db)
        createArchiveIndexes(db)
        createLessonTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createTranscriptTable(db)
        if (oldVersion < 3) {
            addColumnIfMissing(db, "events", "course_name", "TEXT NOT NULL DEFAULT ''")
            addColumnIfMissing(db, "transcripts", "course_name", "TEXT NOT NULL DEFAULT ''")
            createArchiveIndexes(db)
        }
        if (oldVersion < 4) {
            createLessonTable(db)
            db.execSQL(HistorySchema.REBUILD_ALL_LESSONS)
        }
        if (oldVersion < 5) addColumnIfMissing(db, "transcripts", "audio_offset_ms", "INTEGER")
        if (oldVersion < 6) {
            addColumnIfMissing(db, "events", "feedback", "INTEGER NOT NULL DEFAULT 0")
            addColumnIfMissing(db, "transcripts", "missed_call", "INTEGER NOT NULL DEFAULT 0")
        }
    }

    private fun createLessonTable(db: SQLiteDatabase) {
        db.execSQL(HistorySchema.CREATE_LESSONS)
        db.execSQL(HistorySchema.CREATE_LESSONS_INDEX)
    }

    private fun SQLiteDatabase.addToLesson(
        courseName: String,
        recordingName: String?,
        createdAt: Long,
        transcriptDelta: Int,
        eventDelta: Int
    ) {
        execSQL(
            HistorySchema.UPSERT_LESSON,
            arrayOf<Any?>(
                courseName,
                HistorySchema.lessonKey(recordingName, createdAt),
                recordingName,
                createdAt,
                createdAt,
                transcriptDelta,
                eventDelta
            )
        )
    }

    private fun createTranscriptTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS transcripts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at INTEGER NOT NULL,
                text TEXT NOT NULL,
                recording_name TEXT,
                course_name TEXT NOT NULL DEFAULT '',
                audio_offset_ms INTEGER,
                missed_call INTEGER NOT NULL DEFAULT 0
            )""".trimIndent()
        )
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, declaration: String) {
        val exists = db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            generateSequence { if (cursor.moveToNext()) cursor.getString(nameIndex) else null }
                .any { it == column }
        }
        if (!exists) db.execSQL("ALTER TABLE $table ADD COLUMN $column $declaration")
    }

    private fun createArchiveIndexes(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_events_archive ON events(course_name, recording_name, created_at)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_transcripts_archive ON transcripts(course_name, recording_name, created_at)"
        )
    }

    @Synchronized
    fun insert(event: HistoryEvent): Long {
        val normalized = event.copy(
            recordingName = event.recordingName?.trim()?.takeIf { it.isNotEmpty() },
            courseName = event.courseName.trim()
        )
        val values = ContentValues().apply {
            put("created_at", normalized.createdAt)
            put("type", normalized.type.name)
            put("risk", normalized.risk.name)
            put("transcript", normalized.transcript)
            put("confidence", normalized.confidence)
            put("reason", normalized.reason)
            put("answer", normalized.answer)
            put("recording_name", normalized.recordingName)
            put("recording_offset_ms", normalized.recordingOffsetMs)
            put("course_name", normalized.courseName)
        }
        val db = writableDatabase
        db.beginTransaction()
        val id = try {
            db.insertOrThrow("events", null, values).also {
                db.addToLesson(normalized.courseName, normalized.recordingName, normalized.createdAt, 0, 1)
                db.setTransactionSuccessful()
            }
        } finally {
            db.endTransaction()
        }
        _events.value = (listOf(normalized.copy(id = id)) + _events.value).take(EVENT_PREVIEW_LIMIT.toInt())
        updateLessonSummary(normalized.courseName, normalized.recordingName, normalized.createdAt, eventDelta = 1)
        return id
    }

    @Synchronized
    fun updateAnswer(id: Long, answer: String) {
        writableDatabase.update(
            "events", ContentValues().apply { put("answer", answer) }, "id = ?", arrayOf(id.toString())
        )
        _events.value = _events.value.map { if (it.id == id) it.copy(answer = answer) else it }
    }

    /** Replaces what an alert says, once the sentence that raised it is complete. */
    @Synchronized
    fun reviseEvent(id: Long, result: CueResult, transcript: String) {
        writableDatabase.update(
            "events",
            ContentValues().apply {
                put("type", result.type.name)
                put("risk", result.risk.name)
                put("transcript", transcript)
                put("confidence", result.confidence)
                put("reason", result.reason)
            },
            "id = ?",
            arrayOf(id.toString())
        )
        _events.value = _events.value.map {
            if (it.id != id) it else it.copy(
                type = result.type, risk = result.risk, transcript = transcript,
                confidence = result.confidence, reason = result.reason
            )
        }
    }

    @Synchronized
    fun setFeedback(id: Long, feedback: CueFeedback) {
        writableDatabase.update(
            "events", ContentValues().apply { put("feedback", feedback.code) }, "id = ?", arrayOf(id.toString())
        )
        _events.value = _events.value.map { if (it.id == id) it.copy(feedback = feedback) else it }
        refreshFeedbackStats()
    }

    @Synchronized
    fun setMissedCall(id: Long, missed: Boolean) {
        writableDatabase.update(
            "transcripts", ContentValues().apply { put("missed_call", if (missed) 1 else 0) }, "id = ?",
            arrayOf(id.toString())
        )
        _transcripts.value = _transcripts.value.map { if (it.id == id) it.copy(missedCall = missed) else it }
        refreshFeedbackStats()
    }

    /** Alerts the student judged, and lines they marked as missed, for the feedback export. */
    fun feedbackItems(): FeedbackCorpus.Items {
        val events = readableDatabase.query(
            "events", null, "feedback != 0", null, null, null, "created_at"
        ).use { cursor -> generateSequence { if (cursor.moveToNext()) cursor.toHistoryEvent() else null }.toList() }
        val missed = readableDatabase.query(
            "transcripts", null, "missed_call = 1", null, null, null, "created_at"
        ).use { cursor -> generateSequence { if (cursor.moveToNext()) cursor.toTranscriptRecord() else null }.toList() }
        return FeedbackCorpus.Items(events, missed)
    }

    private fun refreshFeedbackStats() {
        _feedbackStats.value = readableDatabase.rawQuery(HistorySchema.FEEDBACK_STATS, null).use { cursor ->
            if (cursor.moveToFirst()) FeedbackStats(cursor.getInt(0), cursor.getInt(1), cursor.getInt(2)) else FeedbackStats()
        }
    }

    // Reads take no lock: SQLiteDatabase is thread-safe, and with write-ahead logging a read
    // never waits for a write in progress. Writes stay serialized by @Synchronized so the
    // in-memory previews are updated in the same order as the database.

    fun getEvent(id: Long): HistoryEvent? = readableDatabase.query(
        "events", null, "id = ?", arrayOf(id.toString()), null, null, null, "1"
    ).use { cursor -> if (cursor.moveToFirst()) cursor.toHistoryEvent() else null }

    @Synchronized
    fun insertTranscript(record: TranscriptRecord): Long {
        val normalized = record.copy(
            recordingName = record.recordingName?.trim()?.takeIf { it.isNotEmpty() },
            courseName = record.courseName.trim()
        )
        val db = writableDatabase
        db.beginTransaction()
        val id = try {
            db.insertOrThrow(
                "transcripts",
                null,
                ContentValues().apply {
                    put("created_at", normalized.createdAt)
                    put("text", normalized.text)
                    put("recording_name", normalized.recordingName)
                    put("course_name", normalized.courseName)
                    put("audio_offset_ms", normalized.audioOffsetMs)
                }
            ).also {
                db.addToLesson(normalized.courseName, normalized.recordingName, normalized.createdAt, 1, 0)
                db.setTransactionSuccessful()
            }
        } finally {
            db.endTransaction()
        }
        _transcripts.value = (listOf(normalized.copy(id = id)) + _transcripts.value)
            .take(TRANSCRIPT_PREVIEW_LIMIT.toInt())
        updateLessonSummary(normalized.courseName, normalized.recordingName, normalized.createdAt, transcriptDelta = 1)
        return id
    }

    /** Loads all matching persisted text only when a lesson/course export or detail view requests it. */
    fun archiveSnapshot(filter: ArchiveFilter = ArchiveFilter()): HistoryArchiveSnapshot =
        ArchiveAssembler.assemble(queryTranscripts(filter), queryEvents(filter))

    fun archiveSnapshot(summary: LessonSummary): HistoryArchiveSnapshot = archiveSnapshot(summary.archiveFilter())

    fun queryLessonSummaries(
        filter: ArchiveFilter = ArchiveFilter(),
        limit: Int = 100,
        offset: Int = 0
    ): List<LessonSummary> = queryLessonSummariesInternal(
        filter = filter,
        limit = limit.coerceIn(1, 1000),
        offset = offset.coerceAtLeast(0)
    )

    @Synchronized
    fun deleteLesson(
        courseName: String,
        recordingName: String?,
        fromInclusive: Long? = null,
        toExclusive: Long? = null
    ): Int {
        val where = archiveWhere(
            ArchiveFilter(
                courseName = courseName,
                recordingName = recordingName ?: "",
                fromInclusive = fromInclusive,
                toExclusive = toExclusive
            )
        )
        var removed = 0
        val lessonArgs = arrayOf<Any?>(
            courseName.trim(),
            HistorySchema.lessonKey(recordingName, fromInclusive ?: 0L)
        )
        writableDatabase.transaction {
            removed += delete("events", where.selection, where.args)
            removed += delete("transcripts", where.selection, where.args)
            // Recompute the lesson row from whatever rows remain (normally none).
            execSQL(HistorySchema.DELETE_ONE_LESSON, lessonArgs)
            execSQL(HistorySchema.REBUILD_ONE_LESSON, lessonArgs)
        }
        reload()
        return removed
    }

    @Synchronized
    fun deleteLesson(summary: LessonSummary): Int = deleteLesson(
        courseName = summary.courseName,
        recordingName = summary.recordingName,
        fromInclusive = summary.startedAt,
        toExclusive = summary.endedAt.plusOneOrNull()
    )

    @Synchronized
    fun deleteAll() {
        writableDatabase.transaction {
            delete("events", null, null)
            delete("transcripts", null, null)
            delete("lessons", null, null)
        }
        reload()
    }

    /** Writes a consistent copy of the whole history to [target]; readers are not blocked. */
    fun snapshotTo(target: File) {
        target.delete()
        writableDatabase.execSQL("VACUUM INTO ?", arrayOf(target.absolutePath))
    }

    /**
     * Replaces the whole history with [staged], a file that passed [checkRestorable]. The current
     * history is first copied to [previous], so a mistaken restore can be undone by hand.
     */
    @Synchronized
    fun replaceWith(staged: File, previous: File) {
        previous.parentFile?.mkdirs()
        snapshotTo(previous)
        val incoming = File(databaseFile.path + ".restoring")
        staged.copyTo(incoming, overwrite = true)
        close()
        listOf("-wal", "-shm", "-journal").forEach { File(databaseFile.path + it).delete() }
        try {
            Files.move(
                incoming.toPath(), databaseFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING
            )
        } catch (error: Exception) {
            incoming.delete()
            reload()
            throw IllegalStateException("无法替换课堂记录", error)
        }
        // A read on another thread may have reopened the old file in the meantime.
        close()
        reload()
    }

    /** Fills the in-memory previews from disk; call once off the main thread at startup. */
    @Synchronized
    fun reload() {
        val recentEvents = mutableListOf<HistoryEvent>()
        readableDatabase.query(
            "events", null, null, null, null, null, "created_at DESC", EVENT_PREVIEW_LIMIT
        ).use { cursor ->
            while (cursor.moveToNext()) recentEvents += cursor.toHistoryEvent()
        }
        _events.value = recentEvents
        reloadTranscripts()
        reloadLessonSummaries()
        refreshFeedbackStats()
    }

    private fun reloadTranscripts() {
        val recentTranscripts = mutableListOf<TranscriptRecord>()
        readableDatabase.query(
            "transcripts", null, null, null, null, null, "created_at DESC", TRANSCRIPT_PREVIEW_LIMIT
        ).use { cursor ->
            while (cursor.moveToNext()) recentTranscripts += cursor.toTranscriptRecord()
        }
        _transcripts.value = recentTranscripts
    }

    private fun reloadLessonSummaries() {
        val result = mutableListOf<LessonSummary>()
        readableDatabase.rawQuery(HistorySchema.SELECT_LESSONS, null).use { cursor ->
            while (cursor.moveToNext()) {
                result += LessonSummary(
                    courseName = cursor.getString(0).orEmpty(),
                    recordingName = if (cursor.isNull(1)) null else cursor.getString(1),
                    startedAt = cursor.getLong(2),
                    endedAt = cursor.getLong(3),
                    transcriptCount = cursor.getInt(4),
                    eventCount = cursor.getInt(5)
                )
            }
        }
        _lessonSummaries.value = result
    }

    /** Searches transcripts, alerts and AI answers; newest first. */
    fun search(query: String, limit: Int = 200): List<SearchHit> {
        if (query.isBlank()) return emptyList()
        val pattern = HistorySchema.likePattern(query)
        val hits = mutableListOf<SearchHit>()
        readableDatabase.rawQuery(
            HistorySchema.SEARCH,
            arrayOf(pattern, pattern, pattern, limit.coerceIn(1, 1000).toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                hits += SearchHit(
                    kind = if (cursor.getString(0) == "E") SearchHit.Kind.EVENT else SearchHit.Kind.TRANSCRIPT,
                    id = cursor.getLong(1),
                    createdAt = cursor.getLong(2),
                    text = cursor.getString(3).orEmpty(),
                    answer = if (cursor.isNull(4)) null else cursor.getString(4),
                    courseName = cursor.getString(5).orEmpty(),
                    recordingName = if (cursor.isNull(6)) null else cursor.getString(6)
                )
            }
        }
        return hits
    }

    private fun updateLessonSummary(
        courseName: String,
        recordingName: String?,
        createdAt: Long,
        transcriptDelta: Int = 0,
        eventDelta: Int = 0
    ) {
        val existing = _lessonSummaries.value
        val index = existing.indexOfFirst { summary ->
            summary.courseName == courseName &&
                if (recordingName.isNullOrBlank()) {
                    summary.recordingName.isNullOrBlank() &&
                        Math.floorDiv(summary.startedAt, LEGACY_DAY_MS) == Math.floorDiv(createdAt, LEGACY_DAY_MS)
                } else {
                    summary.recordingName == recordingName
                }
        }
        val updated = if (index >= 0) {
            existing.toMutableList().apply {
                val current = get(index)
                set(
                    index,
                    current.copy(
                        startedAt = minOf(current.startedAt, createdAt),
                        endedAt = maxOf(current.endedAt, createdAt),
                        transcriptCount = current.transcriptCount + transcriptDelta,
                        eventCount = current.eventCount + eventDelta
                    )
                )
            }
        } else {
            existing + LessonSummary(
                courseName = courseName,
                recordingName = recordingName,
                startedAt = createdAt,
                endedAt = createdAt,
                transcriptCount = transcriptDelta,
                eventCount = eventDelta
            )
        }
        _lessonSummaries.value = updated.sortedByDescending { it.startedAt }
    }

    private fun queryTranscripts(filter: ArchiveFilter): List<TranscriptRecord> {
        val where = archiveWhere(filter)
        val result = mutableListOf<TranscriptRecord>()
        readableDatabase.query(
            "transcripts", null, where.selection, where.args, null, null, "created_at ASC, id ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) result += cursor.toTranscriptRecord()
        }
        return result
    }

    private fun queryEvents(filter: ArchiveFilter): List<HistoryEvent> {
        val where = archiveWhere(filter)
        val result = mutableListOf<HistoryEvent>()
        readableDatabase.query(
            "events", null, where.selection, where.args, null, null, "created_at ASC, id ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) result += cursor.toHistoryEvent()
        }
        return result
    }

    private fun queryLessonSummariesInternal(
        filter: ArchiveFilter,
        limit: Int?,
        offset: Int
    ): List<LessonSummary> {
        val where = archiveWhere(filter)
        val sql = buildLessonSummarySql(where.selection, limit, offset)
        val result = mutableListOf<LessonSummary>()
        readableDatabase.rawQuery(sql, where.args).use { cursor ->
            val courseName = cursor.getColumnIndexOrThrow("course_name")
            val recordingName = cursor.getColumnIndexOrThrow("recording_name")
            val startedAt = cursor.getColumnIndexOrThrow("started_at")
            val endedAt = cursor.getColumnIndexOrThrow("ended_at")
            val transcriptCount = cursor.getColumnIndexOrThrow("transcript_count")
            val eventCount = cursor.getColumnIndexOrThrow("event_count")
            while (cursor.moveToNext()) {
                result += LessonSummary(
                    courseName = cursor.getString(courseName).orEmpty(),
                    recordingName = if (cursor.isNull(recordingName)) null else cursor.getString(recordingName),
                    startedAt = cursor.getLong(startedAt),
                    endedAt = cursor.getLong(endedAt),
                    transcriptCount = cursor.getInt(transcriptCount),
                    eventCount = cursor.getInt(eventCount)
                )
            }
        }
        return result
    }

    private data class ArchiveWhere(val selection: String?, val args: Array<String>)

    private fun LessonSummary.archiveFilter(): ArchiveFilter = ArchiveFilter(
        courseName = courseName,
        recordingName = recordingName ?: "",
        fromInclusive = startedAt,
        toExclusive = endedAt.plusOneOrNull()
    )

    private fun Long.plusOneOrNull(): Long? = if (this == Long.MAX_VALUE) null else this + 1L

    private fun archiveWhere(filter: ArchiveFilter): ArchiveWhere {
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        filter.courseName?.let {
            clauses += "course_name = ?"
            args += it.trim()
        }
        filter.recordingName?.let {
            if (it.isBlank()) {
                clauses += "(recording_name IS NULL OR TRIM(recording_name) = '')"
            } else {
                clauses += "recording_name = ?"
                args += it
            }
        }
        filter.fromInclusive?.let {
            clauses += "created_at >= ?"
            args += it.toString()
        }
        filter.toExclusive?.let {
            clauses += "created_at < ?"
            args += it.toString()
        }
        return ArchiveWhere(clauses.takeIf { it.isNotEmpty() }?.joinToString(" AND "), args.toTypedArray())
    }

    private fun Cursor.toTranscriptRecord(): TranscriptRecord = TranscriptRecord(
        id = getLong(getColumnIndexOrThrow("id")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        text = getString(getColumnIndexOrThrow("text")),
        recordingName = nullableString("recording_name"),
        courseName = nullableString("course_name").orEmpty(),
        audioOffsetMs = nullableLong("audio_offset_ms"),
        missedCall = getInt(getColumnIndexOrThrow("missed_call")) == 1
    )

    private fun Cursor.toHistoryEvent(): HistoryEvent = HistoryEvent(
        id = getLong(getColumnIndexOrThrow("id")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        type = runCatching { CueType.valueOf(getString(getColumnIndexOrThrow("type"))) }
            .getOrDefault(CueType.NONE),
        risk = runCatching { RiskLevel.valueOf(getString(getColumnIndexOrThrow("risk"))) }
            .getOrDefault(RiskLevel.LOW),
        transcript = getString(getColumnIndexOrThrow("transcript")),
        confidence = getDouble(getColumnIndexOrThrow("confidence")),
        reason = getString(getColumnIndexOrThrow("reason")),
        answer = nullableString("answer"),
        recordingName = nullableString("recording_name"),
        recordingOffsetMs = nullableLong("recording_offset_ms"),
        courseName = nullableString("course_name").orEmpty(),
        feedback = CueFeedback.fromCode(getInt(getColumnIndexOrThrow("feedback")))
    )

    private fun Cursor.nullableString(column: String): String? {
        val index = getColumnIndexOrThrow(column)
        return if (isNull(index)) null else getString(index)
    }

    private fun Cursor.nullableLong(column: String): Long? {
        val index = getColumnIndexOrThrow(column)
        return if (isNull(index)) null else getLong(index)
    }
}
