package com.classcue.kexing.data

import android.content.Context
import androidx.core.content.edit
import com.classcue.kexing.engine.StorageGuard
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * A full local backup: one zip file the student keeps wherever they like and restores from later,
 * on this phone or a new one. It holds the lesson history database, the settings and timetable,
 * and optionally the recordings. API keys are left out: they are encrypted with a key that never
 * leaves this phone, so they would be unreadable anywhere else.
 */
object BackupArchive {
    const val FORMAT = 1
    const val MANIFEST = "manifest.json"
    const val PREFERENCES = "preferences.json"
    const val DATABASE = "history.db"
    const val RECORDINGS = "recordings/"
    const val RECORDING_META = "recording_meta"

    /** Preference files in a backup. Settings and timetable are replaced on restore, the rest merged. */
    val PREFERENCE_FILES = listOf("classcue_settings", "classcue_timetable", RECORDING_META)
    private val REPLACED_ON_RESTORE = setOf("classcue_settings", "classcue_timetable")

    private val RECORDING_NAME = Regex("""class_[0-9A-Za-z_-]+\.(wav|m4a)""")

    data class Manifest(
        val format: Int,
        val createdAt: Long,
        val appVersionName: String,
        val appVersionCode: Int,
        val databaseVersion: Int,
        val recordingCount: Int,
        val recordingBytes: Long
    )

    /** The history was already replaced when a later step of the restore failed. */
    class PartlyRestored(message: String) : Exception(message)

    data class RestoreResult(val manifest: Manifest, val recordingsAdded: Int, val recordingsKept: Int)

    fun encodeManifest(manifest: Manifest): String = JSONObject()
        .put("app", "ClassCue")
        .put("format", manifest.format)
        .put("createdAt", manifest.createdAt)
        .put("appVersionName", manifest.appVersionName)
        .put("appVersionCode", manifest.appVersionCode)
        .put("databaseVersion", manifest.databaseVersion)
        .put("recordingCount", manifest.recordingCount)
        .put("recordingBytes", manifest.recordingBytes)
        .toString(2)

    fun decodeManifest(text: String): Manifest {
        val json = JSONObject(text)
        require(json.optString("app") == "ClassCue")
        return Manifest(
            format = json.getInt("format"),
            createdAt = json.getLong("createdAt"),
            appVersionName = json.optString("appVersionName"),
            appVersionCode = json.optInt("appVersionCode"),
            databaseVersion = json.getInt("databaseVersion"),
            recordingCount = json.optInt("recordingCount"),
            recordingBytes = json.optLong("recordingBytes")
        )
    }

    /** Why this app cannot restore [manifest], or null when it can. */
    fun incompatibility(manifest: Manifest, currentDatabaseVersion: Int): String? = when {
        manifest.format > FORMAT || manifest.databaseVersion > currentDatabaseVersion ->
            "这份备份来自更新版本的课醒（${manifest.appVersionName}），请先把课醒升级到相同或更新的版本再恢复"
        manifest.databaseVersion < 1 -> "备份文件已损坏"
        else -> null
    }

    /** Only plain recording names are restored, so an entry can never write outside the recordings folder. */
    fun isRecordingName(name: String): Boolean = RECORDING_NAME.matches(name)

    /** SharedPreferences values with their types, so restore writes back exactly what was there. */
    fun encodePreferences(files: Map<String, Map<String, *>>): String {
        val root = JSONObject()
        files.forEach { (file, values) ->
            val entries = JSONObject()
            values.forEach { (key, value) ->
                val typed = when (value) {
                    is String -> JSONObject().put("t", "s").put("v", value)
                    is Boolean -> JSONObject().put("t", "b").put("v", value)
                    is Int -> JSONObject().put("t", "i").put("v", value)
                    is Long -> JSONObject().put("t", "l").put("v", value.toString())
                    is Float -> JSONObject().put("t", "f").put("v", value.toString())
                    is Set<*> -> JSONObject().put("t", "S").put("v", JSONArray(value.map { it.toString() }))
                    else -> null
                }
                if (typed != null) entries.put(key, typed)
            }
            root.put(file, entries)
        }
        return root.toString()
    }

    fun decodePreferences(text: String): Map<String, Map<String, Any>> {
        val root = JSONObject(text)
        return root.keys().asSequence().associateWith { file ->
            val entries = root.getJSONObject(file)
            entries.keys().asSequence().mapNotNull { key ->
                val typed = entries.getJSONObject(key)
                val value: Any? = when (typed.getString("t")) {
                    "s" -> typed.getString("v")
                    "b" -> typed.getBoolean("v")
                    "i" -> typed.getInt("v")
                    "l" -> typed.getString("v").toLong()
                    "f" -> typed.getString("v").toFloat()
                    "S" -> typed.getJSONArray("v").let { array -> (0 until array.length()).map { array.getString(it) }.toSet() }
                    else -> null
                }
                value?.let { key to it }
            }.toMap()
        }
    }

    fun write(
        context: Context,
        history: HistoryStore,
        recordings: RecordingRepository,
        out: OutputStream,
        includeRecordings: Boolean,
        appVersionName: String,
        appVersionCode: Int,
        now: Long = System.currentTimeMillis()
    ): Manifest {
        val workDir = File(context.cacheDir, "backup").apply { deleteRecursively(); mkdirs() }
        try {
            val snapshot = File(workDir, DATABASE)
            history.snapshotTo(snapshot)
            val files = if (includeRecordings) recordings.backupFiles() else emptyList()
            val manifest = Manifest(
                FORMAT, now, appVersionName, appVersionCode, HistorySchema.DATABASE_VERSION,
                files.size, files.sumOf { it.length() }
            )
            val preferences = PREFERENCE_FILES.associateWith { context.getSharedPreferences(it, Context.MODE_PRIVATE).all }
            ZipOutputStream(BufferedOutputStream(out)).use { zip ->
                zip.putBytes(MANIFEST, encodeManifest(manifest).toByteArray())
                zip.putBytes(PREFERENCES, encodePreferences(preferences).toByteArray())
                snapshot.inputStream().use { zip.putStream(DATABASE, it) }
                // Audio barely compresses; storing it as is keeps a long backup fast.
                zip.setLevel(Deflater.NO_COMPRESSION)
                files.forEach { file ->
                    // A recording can be compressed or deleted while the backup runs.
                    val input = try { file.inputStream() } catch (_: FileNotFoundException) { null }
                    input?.use { zip.putStream(RECORDINGS + file.name, it) }
                }
            }
            return manifest
        } finally {
            workDir.deleteRecursively()
        }
    }

    /**
     * Restores a backup made by [write]. Everything is read and checked before anything is
     * replaced; recordings are only added, never overwritten. The history it replaces is kept
     * at [previousHistory].
     */
    fun restore(
        context: Context,
        history: HistoryStore,
        settings: SettingsStore,
        schedule: ScheduleStore,
        recordings: RecordingRepository,
        input: InputStream,
        previousHistory: File
    ): RestoreResult {
        val workDir = File(context.cacheDir, "restore").apply { deleteRecursively(); mkdirs() }
        try {
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                val first = zip.nextEntry
                if (first?.name != MANIFEST) error("这不是课醒的备份文件")
                val manifest = runCatching { decodeManifest(String(zip.readBytes())) }
                    .getOrElse { error("这不是课醒的备份文件") }
                incompatibility(manifest, HistorySchema.DATABASE_VERSION)?.let { error(it) }
                if (manifest.recordingBytes > 0 &&
                    StorageGuard.freeBytes(context, recordings.directory) < manifest.recordingBytes + StorageGuard.LOW_BYTES
                ) {
                    error("手机剩余空间不足，放不下备份里 ${manifest.recordingCount} 个录音；请先清理空间")
                }
                var preferences: Map<String, Map<String, Any>>? = null
                var staged: File? = null
                var added = 0
                var kept = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    when {
                        entry.isDirectory -> Unit
                        entry.name == PREFERENCES -> preferences = decodePreferences(String(zip.readBytes()))
                        entry.name == DATABASE -> {
                            val file = File(workDir, DATABASE)
                            file.outputStream().use { zip.copyTo(it) }
                            HistoryStore.checkRestorable(file)
                            staged = file
                        }
                        entry.name.startsWith(RECORDINGS) -> {
                            val name = entry.name.removePrefix(RECORDINGS)
                            if (isRecordingName(name)) {
                                if (recordings.restore(name, zip)) added++ else kept++
                            }
                        }
                        // Entries added by a newer backup format are skipped.
                        else -> Unit
                    }
                }
                val database = staged ?: error("备份文件不完整：缺少课堂记录")
                val values = preferences ?: error("备份文件不完整：缺少设置")
                history.replaceWith(database, previousHistory)
                try {
                    applyPreferences(context, values)
                    settings.reloadFromDisk()
                    schedule.reloadFromDisk()
                    recordings.refresh()
                } catch (error: Exception) {
                    throw PartlyRestored("课堂记录已恢复，但设置和课表没有完全恢复（${error.message}）")
                }
                return RestoreResult(manifest, added, kept)
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun applyPreferences(context: Context, values: Map<String, Map<String, Any>>) {
        PREFERENCE_FILES.forEach { file ->
            val restored = values[file] ?: return@forEach
            context.getSharedPreferences(file, Context.MODE_PRIVATE).edit(commit = true) {
                if (file in REPLACED_ON_RESTORE) clear()
                restored.forEach { (key, value) ->
                    when (value) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is Set<*> -> putStringSet(key, value.map { it.toString() }.toSet())
                    }
                }
            }
        }
    }

    private fun ZipOutputStream.putBytes(name: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(bytes)
        closeEntry()
    }

    private fun ZipOutputStream.putStream(name: String, input: InputStream) {
        putNextEntry(ZipEntry(name))
        input.copyTo(this)
        closeEntry()
    }
}
