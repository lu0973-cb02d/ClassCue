package com.classcue.kexing.data

import android.content.Context
import android.net.Uri
import com.classcue.kexing.BuildConfig
import com.classcue.kexing.ClassCueApplication
import com.classcue.kexing.engine.ClassCueRuntime
import com.classcue.kexing.engine.ClassReminders
import com.classcue.kexing.engine.SessionPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/** Runs backups and restores in the app process, so turning the screen does not cut one short. */
object BackupRunner {
    sealed interface Status {
        data object Idle : Status
        data class Running(val message: String) : Status
        data class Done(val message: String) : Status
        data class Failed(val message: String) : Status
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status

    /** Where the history replaced by the last restore is kept. */
    fun previousHistoryFile(context: Context): File = File(context.noBackupFilesDir, "history-before-restore.db")

    fun backup(context: Context, target: Uri, includeRecordings: Boolean) {
        if (_status.value is Status.Running) return
        _status.value = Status.Running(if (includeRecordings) "正在备份课堂记录和录音…" else "正在备份课堂记录…")
        val app = context.applicationContext
        scope.launch {
            _status.value = runCatching {
                val output = app.contentResolver.openOutputStream(target, "wt") ?: error("无法写入所选文件")
                val manifest = output.use {
                    BackupArchive.write(
                        app, ClassCueApplication.historyStore, ClassCueApplication.recordingRepository, it,
                        includeRecordings, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE
                    )
                }
                Status.Done(
                    if (manifest.recordingCount > 0) {
                        "已备份课堂记录、设置和课表，以及 ${manifest.recordingCount} 个录音（${megabytes(manifest.recordingBytes)}）。"
                    } else {
                        "已备份课堂记录、设置和课表（不含录音）。"
                    }
                )
            }.getOrElse { Status.Failed("备份失败：${it.message ?: "未知错误"}") }
        }
    }

    fun restore(context: Context, source: Uri) {
        if (_status.value is Status.Running) return
        if (ClassCueRuntime.session.value.phase != SessionPhase.STOPPED) {
            _status.value = Status.Failed("正在听课，结束本节课后再恢复。")
            return
        }
        _status.value = Status.Running("正在恢复…")
        val app = context.applicationContext
        scope.launch {
            _status.value = runCatching {
                val input = app.contentResolver.openInputStream(source) ?: error("无法读取所选文件")
                val result = input.use {
                    BackupArchive.restore(
                        app, ClassCueApplication.historyStore, ClassCueApplication.settingsStore,
                        ClassCueApplication.scheduleStore, ClassCueApplication.recordingRepository, it,
                        previousHistoryFile(app)
                    )
                }
                ClassReminders.reschedule(app, ClassCueApplication.scheduleStore.timetable.value)
                val recordings = when {
                    result.recordingsAdded == 0 && result.recordingsKept == 0 -> ""
                    result.recordingsKept == 0 -> "新增录音 ${result.recordingsAdded} 个。"
                    else -> "新增录音 ${result.recordingsAdded} 个，${result.recordingsKept} 个手机上已有、未覆盖。"
                }
                val restored = ClassCueApplication.settingsStore.settings.value
                val missingKey = restored.aiEnabled &&
                    restored.aiProfiles.any { !ClassCueApplication.secretStore.hasApiKey(it.id) }
                val keys = if (missingKey) "AI 的 API Key 不在备份里，需要重新填写。" else ""
                Status.Done("已恢复课堂记录、设置和课表。$recordings$keys")
            }.getOrElse { error ->
                val unchanged = if (error is BackupArchive.PartlyRestored) "" else "原有的课堂记录和设置没有改动。"
                Status.Failed("恢复失败：${error.message ?: "未知错误"}。$unchanged")
            }
        }
    }

    fun dismiss() {
        if (_status.value !is Status.Running) _status.value = Status.Idle
    }

    private fun megabytes(bytes: Long): String = String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)
}
