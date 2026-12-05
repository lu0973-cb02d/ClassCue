package com.classcue.kexing.engine

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.classcue.kexing.ClassCueApplication
import com.classcue.kexing.MainActivity
import com.classcue.kexing.R
import com.classcue.kexing.data.RecordingCompressionJob
import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.AiTier
import com.classcue.kexing.model.HistoryEvent
import com.classcue.kexing.model.TranscriptRecord
import com.classcue.kexing.model.TranscriptionModelSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class ListenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    /** Set while the lesson is being closed on a background thread; new alerts are suppressed. */
    private val stopping = AtomicBoolean(false)
    /** Alert policy; called from the recognizer thread. */
    private val cueEngine by lazy { CueEngine(AndroidPinyin.matcher()) }
    /** Saves finished sentences off the recognizer thread so a busy database never delays an alert. */
    private val historyWriter = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "classcue-history-writer")
    }
    @Volatile private var transcriber: TranscriberEngine? = null
    @Volatile private var recordingEngine: PcmRecordingEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var sessionStartedAt = 0L
    private var sessionCourseName = ""
    @Volatile private var lastLevelUpdateAt = 0L
    @Volatile private var lastDiagnosticsUpdateAt = 0L
    @Volatile private var latestCueEventId = 0L
    private val captureHealth = CaptureHealthMonitor()
    private var captureHealthJob: Job? = null
    @Volatile private var storageLevel = StorageGuard.Level.OK
    @Volatile private var endPlan: LessonEndPlanner.Plan? = null
    @Volatile private var endPrompted = false
    @Volatile private var autoStopped = false
    @Volatile private var sessionRecordingName: String? = null
    private val sessionTranscripts = AtomicInteger(0)
    private val sessionAlerts = AtomicInteger(0)
    private val answeredEvents: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val aiAnswers = ConcurrentHashMap<Long, ConcurrentHashMap<String, ModelAnswer>>()
    private val aiGenerations = ConcurrentHashMap<Long, AtomicInteger>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_STOP -> {
                requestStop()
                START_NOT_STICKY
            }
            ACTION_TEST_ALERT -> {
                showTestAlert(intent)
                START_NOT_STICKY
            }
            ACTION_RETRY_AI -> {
                retryAi(intent)
                START_NOT_STICKY
            }
            ACTION_KEEP_LISTENING -> {
                keepListening()
                START_NOT_STICKY
            }
            ACTION_START -> {
                startSession()
                // Not sticky: Android 12+ cannot reopen the microphone from the background, so a
                // system restart would only produce an empty recording. An interrupted lesson is
                // recovered and reported by SessionRecovery the next time the app starts.
                START_NOT_STICKY
            }
            else -> {
                if (!running.get()) stopSelf()
                START_NOT_STICKY
            }
        }
    }

    private fun startSession() {
        if (!running.compareAndSet(false, true)) return
        cueEngine.reset()
        lastLevelUpdateAt = 0L
        lastDiagnosticsUpdateAt = 0L
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            running.set(false)
            ClassCueRuntime.update { it.copy(phase = SessionPhase.ERROR, statusText = "没有麦克风权限") }
            stopSelf()
            return
        }
        startForeground(NOTIFICATION_LISTENING, listeningNotification("正在启动录音和识别…"))
        sessionStartedAt = System.currentTimeMillis()
        sessionCourseName = ClassCueApplication.settingsStore.settings.value.courseName.trim()
        endPlan = LessonEndPlanner.initial(
            startedAt = sessionStartedAt,
            courseName = sessionCourseName,
            timetable = ClassCueApplication.scheduleStore.timetable.value,
            autoStop = ClassCueApplication.settingsStore.settings.value.autoStopAfterClass
        )
        endPrompted = false
        autoStopped = false
        sessionRecordingName = null
        sessionTranscripts.set(0)
        sessionAlerts.set(0)
        answeredEvents.clear()
        ClassCueRuntime.update {
            SessionState(
                phase = SessionPhase.STARTING,
                startedAt = sessionStartedAt,
                statusText = "正在启动录音和识别…"
            )
        }
        acquireWakeLock()

        val startSettings = ClassCueApplication.settingsStore.settings.value
        val modelSize = startSettings.transcriptionModelSize
        val recognizerLabel = AtomicReference(when (modelSize) {
            TranscriptionModelSize.SMALL -> "小档 · 离线快速"
            TranscriptionModelSize.MEDIUM -> "中档 · Zipformer 流式"
            TranscriptionModelSize.LARGE -> "大档 · Zipformer 两遍识别"
        })
        val inputRouteLabel = AtomicReference("手机麦克风")
        val onStatus: (String) -> Unit = { message ->
            if (running.get() && !stopping.get()) {
                ClassCueRuntime.update { it.copy(statusText = "$message · 原始录音已开启") }
                updateListeningNotification("录音中 · $message")
            }
        }
        val onReady: () -> Unit = {
            if (running.get() && !stopping.get()) {
                ClassCueRuntime.update {
                    it.copy(
                        phase = SessionPhase.LISTENING,
                        statusText = "正在听课 · 离线转写已就绪",
                        recognizerMode = "${recognizerLabel.get()} · ${inputRouteLabel.get()}"
                    )
                }
                updateListeningNotification("正在听课、录音并离线转写")
            }
        }
        val onError: (String) -> Unit = { message ->
            if (running.get() && !stopping.get()) {
                ClassCueRuntime.update {
                    it.copy(
                        phase = SessionPhase.ERROR,
                        statusText = "离线转写异常：$message；原始录音仍在继续"
                    )
                }
                updateListeningNotification("录音中 · 离线转写需要恢复")
            }
        }
        transcriber = when (modelSize) {
            TranscriptionModelSize.SMALL -> OfflineTranscriber(
                context = applicationContext,
                onStatus = onStatus,
                onReady = onReady,
                onPartial = { text -> if (running.get()) processTranscript(text, isFinal = false) },
                onFinal = { text, startMs -> if (running.get()) processTranscript(text, isFinal = true, audioOffsetMs = startMs) },
                onError = onError
            )
            TranscriptionModelSize.MEDIUM, TranscriptionModelSize.LARGE -> SherpaTranscriber(
                context = applicationContext,
                secondPass = modelSize == TranscriptionModelSize.LARGE,
                nameHotwords = startSettings.takeIf { it.nameHotwordsEnabled }
                    ?.let { listOf(it.displayName) + it.aliases }
                    .orEmpty(),
                numThreads = if (startSettings.powerSavingRecognition) 2 else 4,
                onStatus = onStatus,
                onReady = onReady,
                onPartial = { text -> if (running.get()) processTranscript(text, isFinal = false) },
                onFinal = { text, startMs -> if (running.get()) processTranscript(text, isFinal = true, audioOffsetMs = startMs) },
                onFallback = {
                    recognizerLabel.set("小档 · 自动兼容")
                    ClassCueRuntime.update { it.copy(recognizerMode = "小档 · 自动兼容 · ${inputRouteLabel.get()}") }
                },
                onError = onError
            )
        }.also { it.start() }

        recordingEngine = PcmRecordingEngine(
            context = applicationContext,
            repository = ClassCueApplication.recordingRepository,
            inputStrategy = ClassCueApplication.settingsStore.settings.value.audioInputStrategy,
            farFieldEnhancementEnabled = ClassCueApplication.settingsStore.settings.value.farFieldEnhancementEnabled,
            onBytesWritten = { bytes ->
                if (bytes % 64_000L < 8_192L) {
                    ClassCueRuntime.update { it.copy(recordingBytes = bytes) }
                }
            },
            onAudioChunk = { pcm -> transcriber?.offer(pcm) },
            onRawChunk = { pcm, count -> captureHealth.onChunk(pcm, count, System.currentTimeMillis()) },
            onSilenced = { silenced -> captureHealth.onSystemSilenced(silenced) },
            onSavingStopped = { reason -> reportSavingStopped(reason) },
            onAudioLevel = { level ->
                val now = System.currentTimeMillis()
                if (now - lastLevelUpdateAt >= 250L) {
                    lastLevelUpdateAt = now
                    ClassCueRuntime.update { it.copy(inputLevel = level) }
                }
            },
            onAudioDiagnostics = { diagnostics ->
                val now = System.currentTimeMillis()
                if (now - lastDiagnosticsUpdateAt >= 500L) {
                    lastDiagnosticsUpdateAt = now
                    ClassCueRuntime.update {
                        it.copy(
                            enhancedInputLevel = diagnostics.enhancedLevelPercent,
                            inputRmsDbfs = diagnostics.rawRmsDbfs,
                            appliedInputGainDb = diagnostics.appliedGainDb
                        )
                    }
                }
            },
            onInputRoute = { route ->
                inputRouteLabel.set(route)
                ClassCueRuntime.update { it.copy(recognizerMode = "${recognizerLabel.get()} · $route") }
            },
            onFinalized = { file ->
                sessionRecordingName = file.name
                ClassCueApplication.recordingRepository.refresh()
                ClassCueRuntime.update { it.copy(recordingName = file.name) }
            },
            onError = { message ->
                ClassCueRuntime.update { it.copy(phase = SessionPhase.ERROR, statusText = message) }
                updateListeningNotification("录音异常：$message")
            }
        )

        try {
            captureHealth.start(System.currentTimeMillis())
            recordingEngine?.start()
            SessionRecovery.markActive(
                context = this,
                recordingName = recordingEngine?.recordingFileName,
                courseName = sessionCourseName,
                startedAt = sessionStartedAt
            )
            SessionWatchdog.start(this)
            startCaptureHealthChecks()
            ClassCueRuntime.update {
                it.copy(
                    recordingName = recordingEngine?.recordingFileName,
                    statusText = if (it.phase == SessionPhase.STARTING) {
                        "原始录音已开启 · 正在准备离线转写"
                    } else it.statusText,
                    recognizerMode = "${recognizerLabel.get()} · ${inputRouteLabel.get()}"
                )
            }
        } catch (error: Throwable) {
            running.set(false)
            ClassCueRuntime.update {
                it.copy(phase = SessionPhase.ERROR, statusText = error.message ?: "启动失败")
            }
            stopSessionNow()
        }
    }

    /**
     * Ends the lesson without blocking the main thread. Closing waits for the recorder to
     * finalize the WAV and for the recognizer to drain queued audio and emit the last sentence,
     * which can take several seconds on a busy phone.
     */
    private fun requestStop() {
        if (!running.get()) {
            if (!stopping.get()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }
        if (!stopping.compareAndSet(false, true)) return
        endPlan = null
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_LESSON_END)
        ClassCueRuntime.update {
            it.copy(
                phase = SessionPhase.STOPPING,
                statusText = "正在收尾：保存录音并识别最后一句…",
                inputLevel = 0
            )
        }
        updateListeningNotification("正在收尾 · 保存录音和最后一句")
        Thread({
            try {
                releaseCapture()
            } finally {
                completeStop(wasRunning = true)
            }
        }, "classcue-session-stop").start()
    }

    /** Synchronous variant for start failures and service destruction. */
    private fun stopSessionNow() {
        val wasRunning = running.get()
        releaseCapture()
        completeStop(wasRunning)
    }

    private fun releaseCapture() {
        runCatching { recordingEngine?.stop() }
        // Drains the recognizer queue; final sentences are still saved while `running` is true.
        runCatching { transcriber?.stop() }
        transcriber = null
        recordingEngine = null
    }

    private fun completeStop(wasRunning: Boolean) {
        running.set(false)
        stopping.set(false)
        captureHealthJob?.cancel()
        captureHealthJob = null
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_CAPTURE_PROBLEM)
        releaseWakeLock()
        SessionWatchdog.stop(this)
        SessionRecovery.markStopped(this)
        ClassCueApplication.recordingRepository.cleanupExpired()
        if (ClassCueApplication.settingsStore.settings.value.compressRecordings) {
            RecordingCompressionJob.schedule(this)
        }
        if (wasRunning && sessionStartedAt > 0L) postLessonSummary()
        if (wasRunning) {
            ClassCueRuntime.update {
                it.copy(
                    phase = SessionPhase.STOPPED,
                    statusText = "本节课已结束，录音已保存",
                    partialText = "",
                    inputLevel = 0
                )
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startCaptureHealthChecks() {
        captureHealthJob?.cancel()
        storageLevel = StorageGuard.Level.OK
        captureHealthJob = scope.launch {
            var checks = 0
            while (isActive && running.get()) {
                delay(CAPTURE_CHECK_INTERVAL_MS)
                if (stopping.get()) continue
                captureHealth.check(System.currentTimeMillis())?.let(::reportCaptureHealth)
                if (checks++ % STORAGE_CHECK_EVERY == 0) checkStorage()
                checkLessonEnd(System.currentTimeMillis())
            }
        }
    }

    private fun checkLessonEnd(now: Long) {
        val plan = endPlan ?: return
        when (LessonEndPlanner.due(plan, endPrompted, now)) {
            LessonEndPlanner.Action.PROMPT -> {
                endPrompted = true
                notifyLessonEnd(plan)
            }
            LessonEndPlanner.Action.AUTO_STOP -> {
                // The lesson summary posted on stop says it ended automatically.
                autoStopped = true
                requestStop()
            }
            LessonEndPlanner.Action.NONE -> Unit
        }
    }

    /** One notification after the lesson: what was captured, and a tap opens that lesson. */
    private fun postLessonSummary() {
        val course = sessionCourseName.ifBlank { "未命名课程" }
        val minutes = ((System.currentTimeMillis() - sessionStartedAt) / 60_000L).coerceAtLeast(0L)
        val alerts = sessionAlerts.get()
        val answered = answeredEvents.size
        val detail = buildString {
            append("《$course》约 ${formatElapsed(minutes * 60_000L)} · ${sessionTranscripts.get()} 句转写 · ")
            append(if (alerts == 0) "没有课堂提醒" else "$alerts 条提醒")
            if (answered > 0) append("（$answered 条有 AI 回答）")
            append("。点此查看本节课。")
        }
        val title = if (autoStopped) "下课后没有回应，已自动结束并保存" else "本节课已保存"
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            sessionRecordingName?.let { putExtra(EXTRA_OPEN_RECORDING, it) }
        }
        val notification = NotificationCompat.Builder(this, ClassCueApplication.CHANNEL_LESSON_SUMMARY)
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(
                PendingIntent.getActivity(
                    this, NOTIFICATION_SUMMARY, open,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).run {
            cancel(NOTIFICATION_LESSON_END)
            notify(NOTIFICATION_SUMMARY, notification)
        }
    }

    private fun keepListening() {
        if (!running.get() || stopping.get()) return
        endPlan = LessonEndPlanner.afterKeepListening(
            System.currentTimeMillis(),
            ClassCueApplication.settingsStore.settings.value.autoStopAfterClass
        )
        endPrompted = false
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_LESSON_END)
    }

    private fun notifyLessonEnd(plan: LessonEndPlanner.Plan) {
        val clock = java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
        val course = sessionCourseName.ifBlank { "本节课" }
        val title = if (plan.classEndsAt != null) "下课了，结束听课吗？" else "已经听了很久，结束听课吗？"
        val reason = if (plan.classEndsAt != null) {
            "课程表上《$course》${clock.format(java.util.Date(plan.classEndsAt))} 下课。"
        } else {
            "本节课已持续 ${formatElapsed(System.currentTimeMillis() - sessionStartedAt)}。"
        }
        val auto = plan.autoStopAt?.let { "不处理的话，${clock.format(java.util.Date(it))} 会自动结束并保存。" }.orEmpty()
        notifyLessonEndText(title, reason + auto, withActions = true)
    }

    private fun formatElapsed(ms: Long): String {
        val minutes = (ms / 60_000L).coerceAtLeast(0L)
        return if (minutes >= 60L) "${minutes / 60L} 小时 ${minutes % 60L} 分钟" else "$minutes 分钟"
    }

    private fun notifyLessonEndText(title: String, detail: String, withActions: Boolean) {
        val settings = ClassCueApplication.settingsStore.settings.value
        val builder = NotificationCompat.Builder(
            this,
            ClassCueApplication.alertChannelId(settings.phoneVibrationEnabled)
        )
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(openAppIntent(NOTIFICATION_LESSON_END))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
        if (withActions) {
            builder.addAction(0, "结束并保存", serviceIntent(ACTION_STOP, 701))
            builder.addAction(0, "继续听课", serviceIntent(ACTION_KEEP_LISTENING, 702))
        }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_LESSON_END, builder.build())
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        Intent(this, ListenService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Warns once when space runs low and stops only the WAV before the disk is full. */
    private fun checkStorage() {
        val free = StorageGuard.freeBytes(this, ClassCueApplication.recordingRepository.directory)
        val level = StorageGuard.level(free)
        if (level == storageLevel) return
        val previous = storageLevel
        storageLevel = level
        when (level) {
            StorageGuard.Level.CRITICAL -> recordingEngine?.stopSavingAudio("手机剩余空间不足 100 MB")
            StorageGuard.Level.LOW -> if (previous == StorageGuard.Level.OK) {
                notifyStorage(
                    title = "手机剩余空间不多",
                    detail = "大约还能保存 ${StorageGuard.minutesLeft(free)} 分钟录音。空间用完后会停止保存录音，提醒和转写不受影响。",
                    vibrate = false
                )
            }
            StorageGuard.Level.OK -> Unit
        }
    }

    private fun reportSavingStopped(reason: String) {
        storageLevel = StorageGuard.Level.CRITICAL
        notifyStorage(
            title = "已停止保存本节录音",
            detail = "$reason。已录的部分会保留；听课、转写和点名提醒继续进行。清理空间后，下节课会正常录音。",
            vibrate = true
        )
        ClassCueRuntime.update { it.copy(statusText = "已停止保存录音 · 提醒继续") }
        updateListeningNotification("提醒继续 · 已停止保存录音")
    }

    private fun notifyStorage(title: String, detail: String, vibrate: Boolean) {
        val settings = ClassCueApplication.settingsStore.settings.value
        val notification = NotificationCompat.Builder(
            this,
            ClassCueApplication.alertChannelId(settings.phoneVibrationEnabled)
        )
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(openAppIntent(NOTIFICATION_STORAGE))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(if (vibrate) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_DEFAULT)
            .setOnlyAlertOnce(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_STORAGE, notification)
        if (vibrate && settings.phoneVibrationEnabled) {
            AlertVibration.vibrate(this, RiskLevel.MEDIUM, settings.vibrationStrength)
        }
    }

    /** Tells the student at once when the lesson is no longer being recorded properly. */
    private fun reportCaptureHealth(change: CaptureHealthMonitor.Change) {
        val manager = getSystemService(NotificationManager::class.java)
        if (change.problem == CaptureHealthMonitor.Problem.NONE) {
            manager.cancel(NOTIFICATION_CAPTURE_PROBLEM)
            ClassCueRuntime.update { it.copy(statusText = "麦克风已恢复 · 正在听课") }
            updateListeningNotification("麦克风已恢复 · 正在听课")
            return
        }
        val seconds = (change.sinceMs / 1_000L).coerceAtLeast(1L)
        val (title, detail) = when (change.problem) {
            CaptureHealthMonitor.Problem.SYSTEM_SILENCED ->
                "麦克风被占用，现在录不到声音" to
                    "通话、录音、语音助手等其他应用正在使用麦克风。它们结束后课醒会自动继续录音。"
            CaptureHealthMonitor.Problem.DIGITAL_SILENCE ->
                "麦克风没有声音" to
                    "已连续 $seconds 秒收到完全无声的数据。请检查快捷开关里的“麦克风”是否被关闭，或是否有其他应用占用了麦克风。"
            CaptureHealthMonitor.Problem.STALLED ->
                "录音卡住了" to
                    "已 $seconds 秒没有收到任何录音数据。建议结束本节课后重新开始。"
            CaptureHealthMonitor.Problem.NONE -> return
        }
        val settings = ClassCueApplication.settingsStore.settings.value
        val notification = NotificationCompat.Builder(
            this,
            ClassCueApplication.alertChannelId(settings.phoneVibrationEnabled)
        )
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(openAppIntent(NOTIFICATION_CAPTURE_PROBLEM))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOnlyAlertOnce(true)
            .build()
        manager.notify(NOTIFICATION_CAPTURE_PROBLEM, notification)
        if (settings.phoneVibrationEnabled) {
            AlertVibration.vibrate(this, RiskLevel.HIGH, settings.vibrationStrength)
        }
        ClassCueRuntime.update { it.copy(statusText = "$title · $detail") }
        updateListeningNotification(title)
    }

    private fun processTranscript(rawText: String, isFinal: Boolean, audioOffsetMs: Long? = null) {
        val text = rawText.trim()
        if (text.isBlank()) return
        val now = System.currentTimeMillis()
        val settings = ClassCueApplication.settingsStore.settings.value
        if (!isFinal) {
            // The lesson is already being closed; keep the text but do not alert any more.
            if (stopping.get()) return
            ClassCueRuntime.update { it.copy(partialText = text) }
            val alert = cueEngine.onPartial(text, now, CueEngine.Settings.from(settings))?.alert ?: return
            ClassCueRuntime.update { it.copy(lastCue = alert.result) }
            deliverAlert(alert, now, settings)
            return
        }
        ClassCueRuntime.update { current ->
            current.copy(
                partialText = "",
                transcript = (current.transcript + TranscriptLine(text, now, true)).takeLast(12)
            )
        }
        if (!stopping.get()) {
            val decision = cueEngine.onFinal(text, now, CueEngine.Settings.from(settings))
            ClassCueRuntime.update { it.copy(lastCue = decision.result.takeIf { cue -> cue.shouldAlert() }) }
            decision.alert?.let { deliverAlert(it, now, settings) }
        }
        // Saved after the alert went out; the single writer keeps the sentences in order.
        val record = TranscriptRecord(
            createdAt = now,
            text = text,
            recordingName = recordingEngine?.recordingFileName,
            courseName = sessionCourseName,
            audioOffsetMs = audioOffsetMs
        )
        runCatching { historyWriter.execute { ClassCueApplication.historyStore.insertTranscript(record) } }
            .onFailure { ClassCueApplication.historyStore.insertTranscript(record) }
        sessionTranscripts.incrementAndGet()
    }

    private fun deliverAlert(alert: CueEngine.Alert, now: Long, settings: AppSettings) {
        val result = alert.result
        // Vibration is what the student notices first, so it does not wait for the database.
        if (settings.phoneVibrationEnabled) {
            AlertVibration.vibrate(this, result.risk, settings.vibrationStrength)
        }
        val eventId = ClassCueApplication.historyStore.insert(
            HistoryEvent(
                createdAt = now,
                type = result.type,
                risk = result.risk,
                transcript = alert.contextWindow,
                confidence = result.confidence,
                reason = result.reason,
                recordingName = recordingEngine?.recordingFileName,
                recordingOffsetMs = (now - sessionStartedAt).coerceAtLeast(0L),
                courseName = sessionCourseName
            )
        )
        latestCueEventId = eventId
        sessionAlerts.incrementAndGet()
        notifyCue(eventId, result, alert.contextWindow, answer = null, settings, status = AnswerStatus.NONE)
        WearEngineBridge.sendCue(this, eventId, cueTitle(result), alert.contextWindow, settings)

        when (val autoAi = alert.autoAi) {
            is CueEngine.AutoAi.Send ->
                requestAiAnswers(eventId, result, alert.contextWindow, autoAi.context, settings)
            is CueEngine.AutoAi.Limited -> {
                val message = "自动 AI 回答已达上限（10 分钟内 ${autoAi.limit} 次），" +
                    "约 ${autoAi.waitMinutes} 分钟后恢复；需要时可点「AI 重答」手动发送"
                ClassCueApplication.historyStore.updateAnswer(eventId, message)
                notifyCue(eventId, result, alert.contextWindow, message, settings, onlyAlertOnce = true, status = AnswerStatus.LIMITED)
            }
            CueEngine.AutoAi.Off -> Unit
        }
    }

    private fun retryAi(intent: Intent) {
        val eventId = intent.getLongExtra(EXTRA_EVENT_ID, 0L)
        val event = ClassCueApplication.historyStore.getEvent(eventId)
        if (event == null) {
            if (!running.get()) stopSelf()
            return
        }
        val question = intent.getStringExtra(EXTRA_QUESTION)?.trim().orEmpty()
            .ifBlank { event.transcript }
        val selectedProfileIds = intent.getStringArrayListExtra(EXTRA_PROFILE_IDS)?.toSet()
        val settings = ClassCueApplication.settingsStore.settings.value
        latestCueEventId = eventId
        val result = CueResult(event.type, event.risk, event.confidence, event.reason)
        requestAiAnswers(
            eventId = eventId,
            result = result,
            question = question,
            // Earlier lesson text only; never a second copy of the question itself.
            recentContext = if (running.get()) {
                cueEngine.aiContext(question)
            } else {
                event.transcript.takeIf { it.trim() != question }.orEmpty()
            },
            settings = settings,
            selectedProfileIds = selectedProfileIds,
            manualQuestion = question
        )
    }

    private fun requestAiAnswers(
        eventId: Long,
        result: CueResult,
        question: String,
        recentContext: String,
        settings: AppSettings,
        selectedProfileIds: Set<String>? = null,
        manualQuestion: String? = null
    ) {
        val generation = aiGenerations.computeIfAbsent(eventId) { AtomicInteger(0) }.incrementAndGet()
        aiAnswers.remove(eventId)
        val configured = settings.aiProfiles
            .filter { profile ->
                profile.enabled && profile.baseUrl.isNotBlank() && profile.model.isNotBlank() &&
                    (selectedProfileIds.isNullOrEmpty() || profile.id in selectedProfileIds)
            }
            .mapNotNull { profile ->
                ClassCueApplication.secretStore.getApiKey(profile.id)
                    .takeIf { it.isNotBlank() }
                    ?.let { keyValue -> profile to keyValue }
            }
        if (configured.isEmpty()) {
            val message = "AI 未配置可用的模型与 Key"
            ClassCueApplication.historyStore.updateAnswer(eventId, message)
            notifyCue(eventId, result, question, message, settings, onlyAlertOnce = true, status = AnswerStatus.FAILED)
            finishManualRequestIfIdle(manualQuestion)
            return
        }

        if (manualQuestion != null) {
            val pending = "【本次发送】\n${manualQuestion.trim()}\n\n正在调用 ${configured.joinToString("、") { it.first.model }}…"
            ClassCueApplication.historyStore.updateAnswer(eventId, pending)
            notifyCue(eventId, result, question, pending, settings, onlyAlertOnce = true, status = AnswerStatus.CALLING)
        }
        val completed = AtomicInteger(0)
        val succeeded = AtomicInteger(0)
        val lastStreamUpdate = AtomicLong(0L)
        configured.forEach { (profile, keyValue) ->
            scope.launch {
                try {
                    val tierLabel = if (profile.tier == AiTier.FAST) "极速" else "强力"
                    AiAnswerClient().answer(
                        profile = profile,
                        systemPrompt = settings.aiSystemPrompt,
                        apiKey = keyValue,
                        question = question,
                        recentContext = recentContext,
                        onPartial = { partial ->
                            // Show the answer while it is being written, at most every 0.7 s.
                            val now = System.currentTimeMillis()
                            val previous = lastStreamUpdate.get()
                            if (aiGenerations[eventId]?.get() == generation &&
                                now - previous >= STREAM_UPDATE_MS &&
                                lastStreamUpdate.compareAndSet(previous, now)
                            ) {
                                val eventAnswers = aiAnswers.computeIfAbsent(eventId) { ConcurrentHashMap() }
                                synchronized(eventAnswers) {
                                    if (eventAnswers[profile.id]?.final != true) {
                                        eventAnswers[profile.id] = ModelAnswer(profile.tier, profile.model, "$tierLabel · 生成中", partial, final = false)
                                        if (latestCueEventId == eventId) {
                                            notifyCue(eventId, result, question, combineAnswers(eventAnswers.values, manualQuestion), settings, onlyAlertOnce = true, status = AnswerStatus.STREAMING)
                                        }
                                    }
                                }
                            }
                        }
                    ).onSuccess { answer ->
                        if (aiGenerations[eventId]?.get() != generation) return@onSuccess
                        succeeded.incrementAndGet()
                        val tier = tierLabel
                        val eventAnswers = aiAnswers.computeIfAbsent(eventId) { ConcurrentHashMap() }
                        synchronized(eventAnswers) {
                            val modelAnswer = ModelAnswer(profile.tier, profile.model, tier, answer)
                            eventAnswers[profile.id] = modelAnswer
                            val combined = combineAnswers(eventAnswers.values.filter { it.final }, manualQuestion)
                            ClassCueApplication.historyStore.updateAnswer(eventId, combined)
                            answeredEvents.add(eventId)
                            WearEngineBridge.sendAnswer(
                                context = this@ListenService,
                                eventId = eventId,
                                tier = tier,
                                model = profile.model,
                                answer = answer,
                                settings = settings
                            )
                            if (latestCueEventId == eventId) {
                                notifyCue(
                                    eventId, result, question,
                                    combineAnswers(eventAnswers.values, manualQuestion),
                                    settings, onlyAlertOnce = true,
                                    status = if (eventAnswers.values.all { it.final }) AnswerStatus.DONE else AnswerStatus.STREAMING
                                )
                            }
                        }
                    }
                } finally {
                    if (completed.incrementAndGet() == configured.size &&
                        aiGenerations[eventId]?.get() == generation
                    ) {
                        aiAnswers.remove(eventId)
                        aiGenerations.remove(eventId)
                        if (succeeded.get() == 0) {
                            val failure = "所有 AI 模型均未能返回答案，请检查接口或网络"
                            ClassCueApplication.historyStore.updateAnswer(eventId, failure)
                            if (latestCueEventId == eventId) {
                                notifyCue(eventId, result, question, failure, settings, onlyAlertOnce = true, status = AnswerStatus.FAILED)
                            }
                        }
                        finishManualRequestIfIdle(manualQuestion)
                    }
                }
            }
        }
    }

    private fun combineAnswers(answers: Collection<ModelAnswer>, manualQuestion: String?): String {
        val responses = answers
            .sortedWith(compareByDescending<ModelAnswer> { it.tier == AiTier.STRONG }.thenBy { it.model })
            .joinToString("\n\n") { item -> "【${item.tierLabel} · ${item.model}】\n${item.answer.trim()}" }
        return if (manualQuestion == null) responses else "【本次发送】\n${manualQuestion.trim()}\n\n$responses"
    }

    private fun finishManualRequestIfIdle(manualQuestion: String?) {
        if (manualQuestion != null && !running.get()) stopSelf()
    }

    private fun notifyCue(
        eventId: Long,
        result: CueResult,
        transcript: String,
        answer: String?,
        settings: AppSettings,
        onlyAlertOnce: Boolean = false,
        status: AnswerStatus
    ) {
        val content = if (answer.isNullOrBlank()) transcript else "$transcript\n\n建议回答：$answer"
        val builder = NotificationCompat.Builder(
            this,
            ClassCueApplication.alertChannelId(settings.phoneVibrationEnabled)
        )
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(cueTitle(result))
            .setContentText(if (answer.isNullOrBlank()) transcript else "AI 回答已生成，点此查看")
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setContentIntent(openAppIntent(eventId.toInt()))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            // Shown on a lock screen that hides private content: the student still sees that
            // they may be called, without the classroom text.
            .setPublicVersion(
                NotificationCompat.Builder(this, ClassCueApplication.alertChannelId(settings.phoneVibrationEnabled))
                    .setSmallIcon(R.drawable.ic_stat_alert)
                    .setContentTitle(cueTitle(result))
                    .setContentText("解锁查看老师原话")
                    .setCategory(NotificationCompat.CATEGORY_REMINDER)
                    .build()
            )
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setTicker(cueTitle(result))
            .setAutoCancel(true)
            .setOnlyAlertOnce(onlyAlertOnce || !answer.isNullOrBlank())
            .setTimeoutAfter(90_000)
        if (settings.aiEnabled && settings.aiProfiles.any { it.enabled } &&
            ClassCueApplication.historyStore.getEvent(eventId) != null
        ) {
            builder.addAction(0, "AI 重答", retryAiIntent(eventId))
        }
        val notification = builder.build()
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ACTIVE_CUE, notification)
        if (running.get()) updateListeningNotification(status.listeningText)
    }

    private fun cueTitle(result: CueResult): String = when (result.type) {
        CueType.ROLL_CALL -> "可能正在点名"
        CueType.DIRECT_QUESTION -> "老师可能在问你"
        CueType.GENERAL_QUESTION -> "老师提出了问题"
        CueType.NONE -> "课堂提醒"
    }

    private fun listeningNotification(status: String): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            700,
            Intent(this, ListenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val startedAt = sessionStartedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
        return NotificationCompat.Builder(this, ClassCueApplication.CHANNEL_LISTENING)
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle("课醒正在听课")
            .setContentText(status)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$status\n录音与课堂文字长期保存在本机，可在历史记录中手动管理"))
            .setContentIntent(openAppIntent(600))
            .addAction(0, "结束并保存", stopIntent)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setWhen(startedAt)
            .setUsesChronometer(true)
            .setShortCriticalText(capsuleText(status))
            .setRequestPromotedOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun capsuleText(status: String): String = when {
        status.contains("AI") -> "AI 已答"
        status.contains("检测到") -> "有提醒"
        else -> "听课中"
    }

    private fun updateListeningNotification(status: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_LISTENING, listeningNotification(status))
    }

    private fun openAppIntent(requestCode: Int): PendingIntent = PendingIntent.getActivity(
        this,
        requestCode,
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun retryAiIntent(eventId: Long): PendingIntent = PendingIntent.getService(
        this,
        (eventId xor (eventId ushr 32)).toInt(),
        Intent(this, ListenService::class.java).apply {
            action = ACTION_RETRY_AI
            putExtra(EXTRA_EVENT_ID, eventId)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun showTestAlert(intent: Intent) {
        val settings = ClassCueApplication.settingsStore.settings.value
        // The self-test sends what the recognizer heard, so the banner shows the real alert text.
        val type = intent.getStringExtra(EXTRA_TEST_TYPE)
            ?.let { name -> CueType.entries.firstOrNull { it.name == name } }
            ?: CueType.DIRECT_QUESTION
        val result = CueResult(type, RiskLevel.HIGH, 0.96, "提醒测试")
        val eventId = System.currentTimeMillis()
        val question = intent.getStringExtra(EXTRA_TEST_TEXT)?.let { "自检：$it" }
            ?: "提醒测试：老师可能正在叫你回答问题"
        notifyCue(eventId, result, question, null, settings, status = AnswerStatus.NONE)
        if (settings.phoneVibrationEnabled) AlertVibration.vibrate(this, RiskLevel.HIGH, settings.vibrationStrength)
        if (!running.get()) stopSelf()
    }

    private fun acquireWakeLock() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClassCue::Listening")
            .apply {
                setReferenceCounted(false)
                // Upper bound so a lost release can never keep the CPU awake indefinitely.
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onDestroy() {
        if (running.get() && !stopping.get()) stopSessionNow()
        // Lets queued sentences finish saving; nothing new is accepted.
        historyWriter.shutdown()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.classcue.kexing.START"
        const val ACTION_STOP = "com.classcue.kexing.STOP"
        const val ACTION_TEST_ALERT = "com.classcue.kexing.TEST_ALERT"
        const val EXTRA_TEST_TEXT = "test_text"
        const val EXTRA_TEST_TYPE = "test_type"
        const val ACTION_RETRY_AI = "com.classcue.kexing.RETRY_AI"
        const val ACTION_KEEP_LISTENING = "com.classcue.kexing.KEEP_LISTENING"
        const val EXTRA_EVENT_ID = "event_id"
        /** Recording file name of the lesson to open, set by the lesson summary notification. */
        const val EXTRA_OPEN_RECORDING = "open_recording"
        const val EXTRA_QUESTION = "question"
        const val EXTRA_PROFILE_IDS = "profile_ids"
        private const val NOTIFICATION_LISTENING = 2001
        const val NOTIFICATION_ACTIVE_CUE = 2100
        private const val NOTIFICATION_CAPTURE_PROBLEM = 2200
        private const val CAPTURE_CHECK_INTERVAL_MS = 2_000L
        private const val NOTIFICATION_STORAGE = 2300
        private const val NOTIFICATION_LESSON_END = 2400
        private const val NOTIFICATION_SUMMARY = 2500
        /** Free space is checked every 30 s (15 capture checks). */
        private const val STORAGE_CHECK_EVERY = 15
        private const val WAKE_LOCK_TIMEOUT_MS = 8L * 60L * 60L * 1_000L
        private const val STREAM_UPDATE_MS = 700L
    }

    /** What the AI part of an alert is doing; shown in the ongoing listening notification. */
    private enum class AnswerStatus(val listeningText: String) {
        NONE("检测到课堂提醒 · 点开确认老师原话"),
        CALLING("AI 正在回答 · 极速模型会先显示"),
        STREAMING("AI 正在回答 · 文字逐步显示"),
        LIMITED("自动 AI 已达频率上限 · 可手动重答"),
        FAILED("AI 回答失败 · 点开检查设置"),
        DONE("AI 回答已生成 · 点开查看")
    }

    private data class ModelAnswer(
        val tier: AiTier,
        val model: String,
        val tierLabel: String,
        val answer: String,
        /** False while the answer is still streaming; only final answers are saved. */
        val final: Boolean = true
    )
}
