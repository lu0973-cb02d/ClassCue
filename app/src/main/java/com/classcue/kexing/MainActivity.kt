package com.classcue.kexing

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.net.toUri
import android.os.SystemClock
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import com.classcue.kexing.data.BackupRunner
import com.classcue.kexing.data.FeedbackCorpus
import com.classcue.kexing.data.MarkdownExporter
import com.classcue.kexing.engine.SelfTestRunner
import com.classcue.kexing.engine.ClassCueRuntime
import com.classcue.kexing.engine.ClassReminders
import com.classcue.kexing.engine.ListenService
import com.classcue.kexing.engine.ModelDownloadService
import com.classcue.kexing.engine.OfflineModelPack
import com.classcue.kexing.engine.SessionRecovery
import com.classcue.kexing.engine.StartReadiness
import com.classcue.kexing.engine.StorageGuard
import com.classcue.kexing.engine.WearEngineBridge
import com.classcue.kexing.model.TranscriptionModelSize
import com.classcue.kexing.model.ArchiveFilter
import com.classcue.kexing.model.HistoryArchiveSnapshot
import com.classcue.kexing.model.LessonSummary
import com.classcue.kexing.model.Timetable
import com.classcue.kexing.ui.ClassCueRoot
import com.classcue.kexing.ui.SEARCH_LIMIT
import com.classcue.kexing.ui.StartReadinessDialog
import com.classcue.kexing.ui.ClassCueTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private enum class PendingAction { NONE, START, TEST, FIX }

    private var pendingAction = PendingAction.NONE
    private var permissionRequestedAt = 0L
    private val permissionEpoch = mutableIntStateOf(0)
    private val apiKeysState = mutableStateOf<Map<String, String>>(emptyMap())
    private var backupIncludesRecordings = false
    private val createBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> uri?.let { BackupRunner.backup(this, it, backupIncludesRecordings) } }
    private val openBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { BackupRunner.restore(this, it) } }
    private val wearEngineStatusState = mutableStateOf("尚未测试 Wear Engine 直连")
    /** Set when a class reminder notification is tapped; the listen screen then confirms the course. */
    private val courseConfirmRequest = mutableStateOf<String?>(null)
    /** Problems found right before starting a lesson; non-null shows the readiness dialog. */
    private val readinessIssues = mutableStateOf<List<StartReadiness.Issue>?>(null)
    /** Set when the lesson summary notification is tapped; the root opens that lesson. */
    private val openLessonRequest = mutableStateOf<String?>(null)
    private val openAlertRequest = mutableStateOf<Long?>(null)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionEpoch.intValue++
        val action = pendingAction
        pendingAction = PendingAction.NONE
        when (action) {
            PendingAction.START -> if (hasAudioPermission() && hasNotificationPermission()) startAfterReadinessCheck()
            PendingAction.TEST -> if (hasNotificationPermission()) testAlertNow()
            PendingAction.FIX -> {
                // An answer this fast means Android showed no dialog: the permission was denied for good
                // and can only be granted from the app's system settings page.
                val missing = !hasAudioPermission() || !hasNotificationPermission()
                if (missing && SystemClock.elapsedRealtime() - permissionRequestedAt < 400L) openAppDetailsSettings()
            }
            PendingAction.NONE -> Unit
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleReminderIntent(intent)
        backupIncludesRecordings = savedInstanceState?.getBoolean(STATE_BACKUP_RECORDINGS) ?: false
        loadApiKeys()
        setContent {
            permissionEpoch.intValue
            val session by ClassCueRuntime.session.collectAsState()
            val appSettings by ClassCueApplication.settingsStore.settings.collectAsState()
            val events by ClassCueApplication.historyStore.events.collectAsState()
            val transcripts by ClassCueApplication.historyStore.transcripts.collectAsState()
            val lessonSummaries by ClassCueApplication.historyStore.lessonSummaries.collectAsState()
            val feedbackStats by ClassCueApplication.historyStore.feedbackStats.collectAsState()
            val backupStatus by BackupRunner.status.collectAsState()
            val selfTestSteps by SelfTestRunner.steps.collectAsState()
            val selfTestRunning by SelfTestRunner.running.collectAsState()
            LaunchedEffect(backupStatus) {
                // A restore can bring other AI profiles; show the keys this phone has for them.
                if (backupStatus is BackupRunner.Status.Done) loadApiKeys()
            }
            val recordings by ClassCueApplication.recordingRepository.recordings.collectAsState()
            val modelStates by ClassCueApplication.modelRepository.states.collectAsState()
            val interruptedSession by SessionRecovery.interrupted.collectAsState()
            val timetable by ClassCueApplication.scheduleStore.timetable.collectAsState()
            ClassCueTheme {
                ClassCueRoot(
                    session = session,
                    settings = appSettings,
                    events = events,
                    transcripts = transcripts,
                    lessonSummaries = lessonSummaries,
                    recordings = recordings,
                    modelStates = modelStates,
                    interruptedSession = interruptedSession,
                    onDismissInterrupted = { SessionRecovery.dismiss(this) },
                    apiKeys = apiKeysState.value,
                    notificationPermissionGranted = hasNotificationPermission(),
                    alertChannelReady = areAlertBannersEnabled(),
                    audioPermissionGranted = hasAudioPermission(),
                    onStart = { requestStart() },
                    onStop = { stopListening() },
                    onTestAlert = { requestTestAlert() },
                    wearEngineStatus = wearEngineStatusState.value,
                    onTestWearEngine = { testWearEngine() },
                    onUpdateSettings = { transform -> ClassCueApplication.settingsStore.update(transform) },
                    onApiKeyChange = { profileId, value ->
                        apiKeysState.value = apiKeysState.value + (profileId to value)
                        ClassCueApplication.secretStore.setApiKey(profileId, value)
                    },
                    onDeleteAiProfile = { profileId ->
                        ClassCueApplication.secretStore.deleteApiKey(profileId)
                        apiKeysState.value = apiKeysState.value - profileId
                    },
                    onDeleteHistory = {
                        lifecycleScope.launch(Dispatchers.IO) { ClassCueApplication.historyStore.deleteAll() }
                    },
                    onRetryAi = { eventId, question, profileIds ->
                        retryAi(eventId, question, profileIds)
                    },
                    onDownloadModel = { downloadModel(it) },
                    onPauseModelDownload = { pauseModelDownload() },
                    onDeleteModel = { deleteModel(it) },
                    onPlayRecording = { openRecording(it) },
                    onShareRecording = { shareRecording(it) },
                    onDeleteRecording = { deleteRecording(it) },
                    onExportAllMarkdown = { exportMarkdown(ArchiveFilter()) },
                    onExportCourseMarkdown = { courseName ->
                        exportMarkdown(ArchiveFilter(courseName = courseName.trim()))
                    },
                    onExportLessonMarkdown = { lesson -> exportLessonMarkdown(lesson) },
                    onDeleteLesson = { lesson -> deleteLesson(lesson) },
                    loadLesson = { lesson ->
                        withContext(Dispatchers.IO) {
                            ClassCueApplication.historyStore.archiveSnapshot(lesson).lessons.firstOrNull()
                        }
                    },
                    searchHistory = { query ->
                        withContext(Dispatchers.IO) { ClassCueApplication.historyStore.search(query, SEARCH_LIMIT) }
                    },
                    timetable = timetable,
                    onUpdateTimetable = { transform -> updateTimetable(transform) },
                    courseConfirmRequest = courseConfirmRequest.value,
                    onConsumeCourseConfirmRequest = { courseConfirmRequest.value = null },
                    onDeleteCompressedOriginals = { deleteCompressedOriginals() },
                    onOpenNotificationSettings = { openNotificationSettings() },
                    onOpenLiveUpdateSettings = { openLiveUpdateSettings() },
                    onOpenBatterySettings = { openBatterySettings() },
                    onRequestPermissions = { requestMissingPermissions() },
                    openLessonRequest = openLessonRequest.value,
                    onConsumeOpenLessonRequest = { openLessonRequest.value = null },
                    openAlertRequest = openAlertRequest.value,
                    onConsumeOpenAlertRequest = { openAlertRequest.value = null },
                    onSwitchCourse = { course -> switchCourse(course) },
                    onEventFeedback = { id, value ->
                        lifecycleScope.launch(Dispatchers.IO) { ClassCueApplication.historyStore.setFeedback(id, value) }
                    },
                    onMarkMissed = { id, missed ->
                        lifecycleScope.launch(Dispatchers.IO) { ClassCueApplication.historyStore.setMissedCall(id, missed) }
                    },
                    feedbackStats = feedbackStats,
                    onExportFeedback = { exportFeedback() },
                    backupStatus = backupStatus,
                    onBackup = { includeRecordings ->
                        backupIncludesRecordings = includeRecordings
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.CHINA).format(Date())
                        createBackupLauncher.launch("课醒备份_$stamp.zip")
                    },
                    onRestore = {
                        openBackupLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    },
                    onDismissBackupStatus = { BackupRunner.dismiss() },
                    selfTestSteps = selfTestSteps,
                    selfTestRunning = selfTestRunning,
                    onStartSelfTest = { SelfTestRunner.start(this) }
                )
                readinessIssues.value?.let { issues ->
                    StartReadinessDialog(
                        issues = issues,
                        onFix = { fix ->
                            readinessIssues.value = null
                            applyReadinessFix(fix)
                        },
                        onStart = { dontAskAgain ->
                            if (dontAskAgain) acknowledgeReadiness(issues)
                            readinessIssues.value = null
                            startListeningNow()
                        },
                        onDismiss = { readinessIssues.value = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleReminderIntent(intent)
    }

    private fun handleReminderIntent(intent: Intent?) {
        intent?.getLongExtra(ListenService.EXTRA_OPEN_ALERT, 0L)?.takeIf { it != 0L }?.let { eventId ->
            openAlertRequest.value = eventId
            intent.removeExtra(ListenService.EXTRA_OPEN_ALERT)
        }
        intent?.getStringExtra(ListenService.EXTRA_OPEN_RECORDING)?.let { recording ->
            openLessonRequest.value = recording
            intent.removeExtra(ListenService.EXTRA_OPEN_RECORDING)
        }
        if (intent?.getBooleanExtra(ClassReminders.EXTRA_CONFIRM_COURSE, false) != true) return
        courseConfirmRequest.value = intent.getStringExtra(ClassReminders.EXTRA_COURSE_NAME).orEmpty()
        // Consume the extra so a configuration change does not reopen the dialog.
        intent.removeExtra(ClassReminders.EXTRA_CONFIRM_COURSE)
    }

    private fun updateTimetable(transform: (Timetable) -> Timetable) {
        val before = ClassCueApplication.scheduleStore.timetable.value
        ClassCueApplication.scheduleStore.update(transform)
        val after = ClassCueApplication.scheduleStore.timetable.value
        ClassReminders.reschedule(this, after)
        if (after.reminderEnabled && !before.reminderEnabled && !hasNotificationPermission()) {
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    override fun onResume() {
        super.onResume()
        permissionEpoch.intValue++
        ClassCueApplication.recordingRepository.cleanupExpired()
        ClassCueApplication.recordingRepository.refresh()
        ClassCueApplication.modelRepository.refresh()
    }

    private fun requestStart() {
        if (SelfTestRunner.running.value) {
            // Two recognizers at once would hold two models in memory.
            Toast.makeText(this, "正在自检，完成后再开始听课", Toast.LENGTH_SHORT).show()
            return
        }
        if (hasAudioPermission() && hasNotificationPermission()) {
            startAfterReadinessCheck()
            return
        }
        pendingAction = PendingAction.START
        permissionLauncher.launch(
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        )
    }

    private fun requestMissingPermissions() {
        val missing = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return
        pendingAction = PendingAction.FIX
        permissionRequestedAt = SystemClock.elapsedRealtime()
        permissionLauncher.launch(missing.toTypedArray())
    }

    private fun openAppDetailsSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        }
    }

    private fun requestTestAlert() {
        if (hasNotificationPermission()) testAlertNow()
        else {
            pendingAction = PendingAction.TEST
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    /** Starts at once, or first lists what would make this lesson run worse than expected. */
    private fun startAfterReadinessCheck() {
        val settings = ClassCueApplication.settingsStore.settings.value
        val models = ClassCueApplication.modelRepository
        val notifications = getSystemService(NotificationManager::class.java)
        val alertChannel = notifications.getNotificationChannel(
            ClassCueApplication.alertChannelId(settings.phoneVibrationEnabled)
        )
        val filter = notifications.currentInterruptionFilter
        val dndOn = filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        val inputs = StartReadiness.Inputs(
            modelSize = settings.transcriptionModelSize,
            mediumModelReady = models.isReady(OfflineModelPack.MEDIUM),
            largeModelReady = models.isReady(OfflineModelPack.LARGE),
            ignoringBatteryOptimizations = getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(packageName) ?: true,
            doNotDisturbBlocksAlerts = dndOn && alertChannel?.canBypassDnd() != true,
            alertBannersEnabled = areAlertBannersEnabled(),
            freeStorageBytes = StorageGuard.freeBytes(this, ClassCueApplication.recordingRepository.directory)
        )
        val acknowledged = readinessPrefs().getStringSet(KEY_ACKNOWLEDGED, emptySet()).orEmpty()
        val issues = StartReadiness.issues(inputs).filter { !it.fix.canBeSilenced || it.fix.name !in acknowledged }
        if (issues.isEmpty()) startListeningNow() else readinessIssues.value = issues
    }

    private fun acknowledgeReadiness(issues: List<StartReadiness.Issue>) {
        val prefs = readinessPrefs()
        val acknowledged = prefs.getStringSet(KEY_ACKNOWLEDGED, emptySet()).orEmpty() +
            issues.filter { it.fix.canBeSilenced }.map { it.fix.name }
        prefs.edit { putStringSet(KEY_ACKNOWLEDGED, acknowledged) }
    }

    private fun readinessPrefs() = getSharedPreferences(READINESS_PREFS, MODE_PRIVATE)

    private fun applyReadinessFix(fix: StartReadiness.Fix) {
        when (fix) {
            StartReadiness.Fix.DOWNLOAD_MODEL -> {
                val models = ClassCueApplication.modelRepository
                // The large mode runs on top of the medium streaming model, so that comes first.
                val pack = if (!models.isReady(OfflineModelPack.MEDIUM)) OfflineModelPack.MEDIUM else OfflineModelPack.LARGE
                downloadModel(pack)
                Toast.makeText(this, "已开始在后台下载，可在设置里查看进度", Toast.LENGTH_SHORT).show()
            }
            StartReadiness.Fix.BATTERY_SETTINGS -> openBatterySettings()
            // The alert channel's page has the "override Do Not Disturb" switch.
            StartReadiness.Fix.DND_SETTINGS, StartReadiness.Fix.NOTIFICATION_SETTINGS -> openNotificationSettings()
            StartReadiness.Fix.STORAGE_SETTINGS -> runCatching {
                startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
            }
        }
    }

    private fun startListeningNow() {
        startForegroundService(
            Intent(this, ListenService::class.java).setAction(ListenService.ACTION_START)
        )
    }

    private fun switchCourse(course: String) {
        startService(
            Intent(this, ListenService::class.java)
                .setAction(ListenService.ACTION_SWITCH_COURSE)
                .putExtra(ListenService.EXTRA_COURSE_NAME, course)
        )
    }

    private fun stopListening() {
        startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP))
    }

    private fun testAlertNow() {
        startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_TEST_ALERT))
    }

    private fun testWearEngine() {
        WearEngineBridge.authorizeAndSendTest(
            activity = this,
            settings = ClassCueApplication.settingsStore.settings.value
        ) { status -> runOnUiThread { wearEngineStatusState.value = status } }
    }

    private fun retryAi(eventId: Long, question: String, profileIds: List<String>) {
        startService(
            Intent(this, ListenService::class.java).apply {
                action = ListenService.ACTION_RETRY_AI
                putExtra(ListenService.EXTRA_EVENT_ID, eventId)
                putExtra(ListenService.EXTRA_QUESTION, question)
                putStringArrayListExtra(ListenService.EXTRA_PROFILE_IDS, ArrayList(profileIds))
            }
        )
    }

    private fun downloadModel(pack: OfflineModelPack) {
        startForegroundService(
            Intent(this, ModelDownloadService::class.java).apply {
                action = ModelDownloadService.ACTION_DOWNLOAD
                putExtra(ModelDownloadService.EXTRA_PACK, pack.name)
            }
        )
    }

    private fun pauseModelDownload() {
        startService(
            Intent(this, ModelDownloadService::class.java).setAction(ModelDownloadService.ACTION_PAUSE)
        )
    }

    private fun deleteModel(pack: OfflineModelPack) {
        if (!ClassCueApplication.modelRepository.delete(pack)) return
        ClassCueApplication.settingsStore.update { current ->
            val replacement = when (pack) {
                OfflineModelPack.MEDIUM -> TranscriptionModelSize.SMALL
                OfflineModelPack.LARGE -> if (
                    ClassCueApplication.modelRepository.isReady(OfflineModelPack.MEDIUM)
                ) {
                    TranscriptionModelSize.MEDIUM
                } else {
                    TranscriptionModelSize.SMALL
                }
            }
            if (
                current.transcriptionModelSize == TranscriptionModelSize.LARGE ||
                current.transcriptionModelSize == TranscriptionModelSize.MEDIUM && pack == OfflineModelPack.MEDIUM
            ) current.copy(transcriptionModelSize = replacement) else current
        }
    }

    private fun hasAudioPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun hasNotificationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun areAlertBannersEnabled(): Boolean {
        if (!hasNotificationPermission()) return false
        val manager = getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(
            ClassCueApplication.alertChannelId(
                ClassCueApplication.settingsStore.settings.value.phoneVibrationEnabled
            )
        )
        return manager.areNotificationsEnabled() &&
            channel != null && channel.importance >= NotificationManager.IMPORTANCE_HIGH
    }

    private fun audioMimeType(file: File): String =
        if (file.extension.equals("m4a", ignoreCase = true)) "audio/mp4" else "audio/wav"

    private fun deleteCompressedOriginals() {
        lifecycleScope.launch {
            val freed = withContext(Dispatchers.IO) { ClassCueApplication.recordingRepository.deleteCompressedOriginals() }
            Toast.makeText(
                this@MainActivity,
                "已释放 %.1f MB".format(freed / 1024.0 / 1024.0),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun openRecording(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, audioMimeType(file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(intent, "播放课堂录音")) }
    }

    private fun shareRecording(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = audioMimeType(file)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "导出课堂录音"))
    }

    private fun deleteRecording(file: File) {
        val deleted = ClassCueApplication.recordingRepository.delete(file)
        Toast.makeText(this, if (deleted) "录音已删除" else "录音删除失败", Toast.LENGTH_SHORT).show()
    }

    private fun exportLessonMarkdown(lesson: LessonSummary) {
        exportMarkdown { ClassCueApplication.historyStore.archiveSnapshot(lesson) }
    }

    private fun exportMarkdown(filter: ArchiveFilter) {
        exportMarkdown { ClassCueApplication.historyStore.archiveSnapshot(filter) }
    }

    private fun exportMarkdown(snapshotProvider: () -> HistoryArchiveSnapshot) {
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val snapshot = snapshotProvider()
                    check(!snapshot.isEmpty) { "当前范围内没有可导出的课堂文字" }
                    val directory = File(cacheDir, "exports").apply { mkdirs() }
                    val file = File(directory, MarkdownExporter.suggestedFileName(snapshot))
                    file.outputStream().bufferedWriter(Charsets.UTF_8).use { writer ->
                        MarkdownExporter.write(snapshot, writer)
                    }
                    file
                }
            }.onSuccess { file ->
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/markdown"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "导出课堂 Markdown"))
            }.onFailure { error ->
                Toast.makeText(
                    this@MainActivity,
                    error.message ?: "Markdown 导出失败",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_BACKUP_RECORDINGS, backupIncludesRecordings)
    }

    private fun loadApiKeys() {
        apiKeysState.value = ClassCueApplication.settingsStore.settings.value.aiProfiles.associate { profile ->
            profile.id to ClassCueApplication.secretStore.getApiKey(profile.id)
        }
    }

    private fun exportFeedback() {
        lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val items = ClassCueApplication.historyStore.feedbackItems()
                    check(items.events.isNotEmpty() || items.missed.isNotEmpty()) { "还没有标记过提醒或漏报" }
                    val directory = File(cacheDir, "exports").apply { mkdirs() }
                    val file = File(directory, "课醒提醒反馈语料.tsv")
                    file.writeText(
                        FeedbackCorpus.write(items, ClassCueApplication.settingsStore.settings.value),
                        Charsets.UTF_8
                    )
                    file
                }
            }.onSuccess { file ->
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/tab-separated-values"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "导出提醒反馈语料"))
            }.onFailure { error ->
                Toast.makeText(this@MainActivity, error.message ?: "语料导出失败", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun deleteLesson(lesson: LessonSummary) {
        lifecycleScope.launch {
            val removed = withContext(Dispatchers.IO) {
                ClassCueApplication.historyStore.deleteLesson(lesson)
            }
            Toast.makeText(
                this@MainActivity,
                if (removed > 0) "本节课文字记录已删除" else "没有找到可删除的文字记录",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun openNotificationSettings() {
        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            putExtra(
                Settings.EXTRA_CHANNEL_ID,
                ClassCueApplication.alertChannelId(
                    ClassCueApplication.settingsStore.settings.value.phoneVibrationEnabled
                )
            )
        }
        runCatching { startActivity(channelIntent) }
            .onFailure { openAppNotificationSettings() }
    }

    private fun openLiveUpdateSettings() {
        val promotionIntent = Intent("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS").apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        runCatching { startActivity(promotionIntent) }
            .onFailure { openAppNotificationSettings() }
    }

    private fun openAppNotificationSettings() {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        })
    }

    private fun openBatterySettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }.onFailure {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        }
    }

    private companion object {
        const val READINESS_PREFS = "start_readiness"
        const val KEY_ACKNOWLEDGED = "acknowledged"
        const val STATE_BACKUP_RECORDINGS = "backup_includes_recordings"
    }
}
