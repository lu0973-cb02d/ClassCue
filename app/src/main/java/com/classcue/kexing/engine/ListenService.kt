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
    private val captureHealth = CaptureHealthMonitor()
    private var captureHealthJob: Job? = null
    @Volatile private var storageLevel = StorageGuard.Level.OK
    @Volatile private var endPlan: LessonEndPlanner.Plan? = null
    @Volatile private var endPrompted = false
    @Volatile private var autoStopped = false
    @Volatile private var sessionRecordingName: String? = null
    /** Course to start listening to as soon as the current lesson is saved. */
    @Volatile private var nextCourse: String? = null
    /** Event of an alert raised before its sentence ended; the whole sentence is added to it. */
    @Volatile private var earlyEventId = 0L
    private val recognizerLabel = AtomicReference("")
    private val inputRouteLabel = AtomicReference("手机麦克风")
    /** Position in the recording, kept across a restart of the recognizer. */
    private var recordingClock = UtteranceClock()
    @Volatile private var recognizerDown = false
    private var recognizerFailures = 0
    private var lastRecognizerFailureAt = 0L
    /** Guards [transcriber] and [recognizerRestart] between a restart and the end of the lesson. */
    private val transcriberLock = Any()
    private var recognizerRestart: Job? = null
    private val sessionTranscripts = AtomicInteger(0)
    /** Alerts of this lesson by event ID; an answer to one of the lesson before may still come in. */
    private val sessionEvents: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val answeredEvents: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_STOP -> {
                // Also while switching courses: then the lesson after this one does not start.
                nextCourse = null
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
                stopIfIdle()
                START_NOT_STICKY
            }
            ACTION_SWITCH_COURSE -> {
                switchCourse(intent.getStringExtra(EXTRA_COURSE_NAME).orEmpty().trim())
                stopIfIdle()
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
                stopIfIdle()
                START_NOT_STICKY
            }
        }
    }

    /** A button of a notification that outlived its lesson must not leave an idle service behind. */
    private fun stopIfIdle() {
        if (!running.get()) stopSelf()
    }

    /** @param alreadyForeground true when this lesson follows another one without a break. */
    private fun startSession(alreadyForeground: Boolean = false) {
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
        if (alreadyForeground) {
            updateListeningNotification("正在启动录音和识别…")
        } else {
            startForeground(NOTIFICATION_LISTENING, listeningNotification("正在启动录音和识别…"))
        }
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
        sessionEvents.clear()
        answeredEvents.clear()
        ClassCueRuntime.update {
            SessionState(
                phase = SessionPhase.STARTING,
                startedAt = sessionStartedAt,
                statusText = "正在启动录音和识别…"
            )
        }
        acquireWakeLock()

        recognizerDown = false
        recognizerFailures = 0
        earlyEventId = 0L
        inputRouteLabel.set("手机麦克风")
        recordingClock = UtteranceClock()
        val startSettings = ClassCueApplication.settingsStore.settings.value
        transcriber = createTranscriber(startSettings, startSettings.transcriptionModelSize).also { it.start() }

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

    private fun createTranscriber(settings: AppSettings, modelSize: TranscriptionModelSize): TranscriberEngine {
        recognizerLabel.set(when (modelSize) {
            TranscriptionModelSize.SMALL -> "小档 · 离线快速"
            TranscriptionModelSize.MEDIUM -> "中档 · Zipformer 流式"
            TranscriptionModelSize.LARGE -> "大档 · Zipformer 两遍识别"
        })
        val onStatus: (String) -> Unit = { message ->
            if (running.get() && !stopping.get()) {
                ClassCueRuntime.update { it.copy(statusText = "$message · 原始录音已开启") }
                updateListeningNotification("录音中 · $message")
            }
        }
        val onReady: () -> Unit = {
            if (running.get() && !stopping.get()) {
                recognizerDown = false
                getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_RECOGNIZER)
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
        val onPartial: (String) -> Unit = { text -> if (running.get()) processTranscript(text, isFinal = false) }
        val onFinal: (String, Long?) -> Unit = { text, startMs ->
            if (running.get()) processTranscript(text, isFinal = true, audioOffsetMs = startMs)
        }
        return when (modelSize) {
            TranscriptionModelSize.SMALL -> OfflineTranscriber(
                context = applicationContext,
                onStatus = onStatus,
                onReady = onReady,
                onPartial = onPartial,
                onFinal = onFinal,
                onError = ::onRecognizerFailed,
                offerClock = recordingClock
            )
            TranscriptionModelSize.MEDIUM, TranscriptionModelSize.LARGE -> SherpaTranscriber(
                context = applicationContext,
                secondPass = modelSize == TranscriptionModelSize.LARGE,
                nameHotwords = settings.takeIf { it.nameHotwordsEnabled }
                    ?.let { listOf(it.displayName) + it.aliases }
                    .orEmpty(),
                numThreads = if (settings.powerSavingRecognition) 2 else 4,
                onStatus = onStatus,
                onReady = onReady,
                onPartial = onPartial,
                onFinal = onFinal,
                onFallback = {
                    recognizerLabel.set("小档 · 自动兼容")
                    ClassCueRuntime.update { it.copy(recognizerMode = "小档 · 自动兼容 · ${inputRouteLabel.get()}") }
                },
                onError = ::onRecognizerFailed,
                offerClock = recordingClock
            )
        }
    }

    /**
     * The recognizer died. Without it nothing in the rest of the lesson can raise an alert, so it is
     * started once more, and if that fails too the student is told as loudly as for a dead
     * microphone. The recording is not affected.
     */
    private fun onRecognizerFailed(message: String) {
        if (!running.get() || stopping.get()) return
        recognizerDown = true
        cueEngine.abandonSentence()
        earlyEventId = 0L
        val now = System.currentTimeMillis()
        if (now - lastRecognizerFailureAt > RECOGNIZER_STABLE_MS) recognizerFailures = 0
        lastRecognizerFailureAt = now
        recognizerFailures++
        if (recognizerFailures <= MAX_RECOGNIZER_RESTARTS) {
            ClassCueRuntime.update { it.copy(phase = SessionPhase.ERROR, statusText = "识别出错，正在重新启动；录音仍在继续") }
            updateListeningNotification("识别出错 · 正在重新启动")
            recognizerRestart = scope.launch {
                delay(RECOGNIZER_RESTART_DELAY_MS)
                synchronized(transcriberLock) {
                    // Cancelled under the same lock when the lesson ends.
                    if (!isActive) return@launch
                    // The bundled model is the last resort of every setting, so it is the one to restart.
                    transcriber = createTranscriber(
                        ClassCueApplication.settingsStore.settings.value, TranscriptionModelSize.SMALL
                    ).also { it.start() }
                }
            }
            return
        }
        ClassCueRuntime.update { it.copy(phase = SessionPhase.ERROR, statusText = "识别已停止，现在不会提醒你；录音仍在继续") }
        updateListeningNotification("识别已停止 · 不会再有提醒")
        notifyProblem(
            NOTIFICATION_RECOGNIZER,
            title = "识别已停止，现在不会提醒你",
            detail = "自动重启没有成功（$message）。录音仍在继续。请结束本节课后重新开始；反复出现时，在设置里换成小档模型。"
        )
    }

    /** A fault that silences alerts: a high-priority banner and the strongest vibration. */
    private fun notifyProblem(id: Int, title: String, detail: String) {
        val settings = ClassCueApplication.settingsStore.settings.value
        val notification = NotificationCompat.Builder(
            this,
            ClassCueApplication.alertChannelId(settings.phoneVibrationEnabled)
        )
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setContentIntent(openAppIntent(id))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOnlyAlertOnce(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(id, notification)
        if (settings.phoneVibrationEnabled) {
            AlertVibration.vibrate(this, RiskLevel.HIGH, settings.vibrationStrength)
        }
    }

    /** Saves this lesson and starts listening to [course], staying in the foreground all the while. */
    private fun switchCourse(course: String) {
        if (course.isEmpty() || !running.get() || stopping.get()) return
        nextCourse = course
        requestStop()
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
        val engine = synchronized(transcriberLock) {
            recognizerRestart?.cancel()
            recognizerRestart = null
            transcriber.also { transcriber = null }
        }
        runCatching { engine?.stop() }
        recordingEngine = null
    }

    private fun completeStop(wasRunning: Boolean) {
        running.set(false)
        stopping.set(false)
        captureHealthJob?.cancel()
        captureHealthJob = null
        getSystemService(NotificationManager::class.java).run {
            cancel(NOTIFICATION_CAPTURE_PROBLEM)
            cancel(NOTIFICATION_RECOGNIZER)
        }
        releaseWakeLock()
        SessionWatchdog.stop(this)
        SessionRecovery.markStopped(this)
        ClassCueApplication.recordingRepository.cleanupExpired()
        if (ClassCueApplication.settingsStore.settings.value.compressRecordings) {
            RecordingCompressionJob.schedule(this)
        }
        if (wasRunning && sessionStartedAt > 0L) postLessonSummary()
        val switchTo = nextCourse
        nextCourse = null
        if (wasRunning && switchTo != null) {
            // The service stays in the foreground, so the microphone remains available even though
            // the app may be in the background by now. The next lesson takes over the state.
            ClassCueApplication.settingsStore.update { it.copy(courseName = switchTo) }
            mainExecutor.execute { startSession(alreadyForeground = true) }
            return
        }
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
        val alerts = sessionEvents.size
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
            ClassCueApplication.scheduleStore.timetable.value,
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
        val next = plan.next
        val following = next?.let {
            "下一节《${it.courseName}》${clock.format(java.util.Date(it.startsAt))} 开始，点“切换”会保存这节课并接着听下一节。"
        }.orEmpty()
        val auto = plan.autoStopAt?.let {
            val until = clock.format(java.util.Date(it))
            if (next != null) "不处理的话会一直听到 $until，记录仍归在《$course》下。" else "不处理的话，$until 会自动结束并保存。"
        }.orEmpty()
        notifyLessonEndText(title, reason + following + auto, next?.courseName)
    }

    private fun formatElapsed(ms: Long): String {
        val minutes = (ms / 60_000L).coerceAtLeast(0L)
        return if (minutes >= 60L) "${minutes / 60L} 小时 ${minutes % 60L} 分钟" else "$minutes 分钟"
    }

    private fun notifyLessonEndText(title: String, detail: String, nextCourse: String?) {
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
        if (nextCourse != null) builder.addAction(0, "切换到下一节", switchCourseIntent(nextCourse))
        builder.addAction(0, "结束并保存", serviceIntent(ACTION_STOP, 701))
        builder.addAction(0, "继续听课", serviceIntent(ACTION_KEEP_LISTENING, 702))
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_LESSON_END, builder.build())
    }

    private fun switchCourseIntent(course: String): PendingIntent = PendingIntent.getService(
        this,
        703,
        Intent(this, ListenService::class.java).setAction(ACTION_SWITCH_COURSE).putExtra(EXTRA_COURSE_NAME, course),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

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
            val status = if (recognizerDown) "麦克风已恢复 · 识别已停止" else "麦克风已恢复 · 正在听课"
            ClassCueRuntime.update { it.copy(statusText = status) }
            updateListeningNotification(status)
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
        notifyProblem(NOTIFICATION_CAPTURE_PROBLEM, title, detail)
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
            val shown = decision.revision?.result ?: decision.result.takeIf { cue -> cue.shouldAlert() }
            ClassCueRuntime.update { it.copy(lastCue = shown) }
            decision.alert?.let { deliverAlert(it, now, settings) }
            decision.revision?.let { reviseAlert(it, settings) }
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
        // A guess gets a notification of its own: the alert before it may still wait for its AI answer.
        val guess = result.reason == CueClassifier.REASON_LIKELY_OPENING
        if (!guess) {
            latestCueEventId = eventId
            earlyEventId = if (alert.early) eventId else 0L
        }
        sessionEvents.add(eventId)
        notifyCue(
            eventId, result, alert.contextWindow, answer = null, settings, status = AnswerStatus.NONE,
            slot = if (guess) NOTIFICATION_LIKELY_ROLL_CALL else NOTIFICATION_ACTIVE_CUE
        )
        WearEngineBridge.sendCue(this, eventId, cueTitle(result), alert.contextWindow, settings)
        startAutoAi(eventId, alert, settings)
    }

    /**
     * The sentence behind an early alert is complete. The student already felt the vibration, so the
     * saved event and the notification only take over the whole sentence, and the question can go to
     * the AI now that all of it was heard.
     */
    private fun reviseAlert(alert: CueEngine.Alert, settings: AppSettings) {
        val eventId = earlyEventId
        earlyEventId = 0L
        if (eventId == 0L) return
        val result = alert.result
        ClassCueApplication.historyStore.reviseEvent(eventId, result, alert.contextWindow)
        if (latestCueEventId == eventId) {
            notifyCue(eventId, result, alert.contextWindow, answer = null, settings, onlyAlertOnce = true, status = AnswerStatus.NONE)
        }
        startAutoAi(eventId, alert, settings)
    }

    private fun startAutoAi(eventId: Long, alert: CueEngine.Alert, settings: AppSettings) {
        val result = alert.result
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
        val previous = if (manualQuestion == null) null else ClassCueApplication.historyStore.getEvent(eventId)?.answer
        val wanted = settings.aiProfiles.filter { profile ->
            profile.enabled && profile.baseUrl.isNotBlank() && profile.model.isNotBlank() &&
                (selectedProfileIds.isNullOrEmpty() || profile.id in selectedProfileIds)
        }
        val configured = wanted.mapNotNull { profile ->
            ClassCueApplication.secretStore.getApiKey(profile.id)
                .takeIf { it.isNotBlank() }
                ?.let { keyValue -> profile to keyValue }
        }
        if (configured.isEmpty()) {
            val reasons = if (wanted.isEmpty()) {
                mapOf("设置" to "没有启用任何 AI 模型")
            } else {
                wanted.associate { it.model to "还没有填 API Key" }
            }
            showAiFailure(eventId, result, question, reasons, manualQuestion, previous, settings)
            finishManualRequestIfIdle(manualQuestion)
            return
        }

        if (manualQuestion != null) {
            val pending = AiAnswerText.calling(configured.map { it.first.model }, manualQuestion, previous)
            ClassCueApplication.historyStore.updateAnswer(eventId, pending)
            notifyCue(eventId, result, question, "正在调用 AI…", settings, onlyAlertOnce = true, status = AnswerStatus.CALLING)
        }
        val completed = AtomicInteger(0)
        val failures = ConcurrentHashMap<String, String>()
        val lastStreamUpdate = AtomicLong(0L)
        fun current() = aiGenerations[eventId]?.get() == generation
        configured.forEach { (profile, keyValue) ->
            aiScope.launch {
                val outcome = AiAnswerClient().answer(
                    profile = profile,
                    systemPrompt = settings.aiSystemPrompt,
                    apiKey = keyValue,
                    question = question,
                    recentContext = recentContext,
                    onPartial = { partial ->
                        // Show the answer while it is being written, at most every 0.7 s.
                        val now = System.currentTimeMillis()
                        val last = lastStreamUpdate.get()
                        if (current() && now - last >= STREAM_UPDATE_MS && lastStreamUpdate.compareAndSet(last, now)) {
                            val answers = aiAnswers.computeIfAbsent(eventId) { ConcurrentHashMap() }
                            synchronized(answers) {
                                if (answers[profile.id]?.final != true) {
                                    answers[profile.id] = AiAnswerText.Answer(profile.tier, profile.model, partial, final = false)
                                    if (latestCueEventId == eventId) {
                                        notifyCue(
                                            eventId, result, question, AiAnswerText.answered(answers.values, manualQuestion),
                                            settings, onlyAlertOnce = true, status = AnswerStatus.STREAMING
                                        )
                                    }
                                }
                            }
                        }
                    }
                )
                val answers = aiAnswers.computeIfAbsent(eventId) { ConcurrentHashMap() }
                synchronized(answers) {
                    if (!current()) return@launch
                    outcome.onSuccess { answer ->
                        answers[profile.id] = AiAnswerText.Answer(profile.tier, profile.model, answer)
                        if (eventId in sessionEvents) answeredEvents.add(eventId)
                        WearEngineBridge.sendAnswer(
                            context = this@ListenService,
                            eventId = eventId,
                            tier = AiAnswerText.label(profile.tier),
                            model = profile.model,
                            answer = answer,
                            settings = settings
                        )
                    }.onFailure { error ->
                        // A partial answer of a model that broke off is not worth keeping.
                        answers.remove(profile.id)
                        failures[profile.model] = AiFailure.describe(error)
                    }
                    val all = completed.incrementAndGet() == configured.size
                    val final = answers.values.filter { it.final }
                    if (final.isNotEmpty()) {
                        // Reasons are added once it is clear which models did not make it.
                        val reasons = if (all) failures.toMap() else emptyMap()
                        ClassCueApplication.historyStore.updateAnswer(eventId, AiAnswerText.answered(final, manualQuestion, reasons))
                        if (latestCueEventId == eventId) {
                            notifyCue(
                                eventId, result, question, AiAnswerText.answered(answers.values, manualQuestion, reasons),
                                settings, onlyAlertOnce = true, status = if (all) AnswerStatus.DONE else AnswerStatus.STREAMING
                            )
                        }
                    } else if (all) {
                        showAiFailure(eventId, result, question, failures.toMap(), manualQuestion, previous, settings)
                    }
                    // The number of the request stays: a slower, older one must not pass for the latest.
                    if (all) aiAnswers.remove(eventId)
                }
                if (completed.get() == configured.size) finishManualRequestIfIdle(manualQuestion)
            }
        }
    }

    /** Saves and shows why there is no answer; [reasons] by model name. */
    private fun showAiFailure(
        eventId: Long,
        result: CueResult,
        question: String,
        reasons: Map<String, String>,
        manualQuestion: String?,
        previous: String?,
        settings: AppSettings
    ) {
        ClassCueApplication.historyStore.updateAnswer(eventId, AiAnswerText.failed(reasons, manualQuestion, previous))
        if (latestCueEventId == eventId) {
            val short = "AI 没有回答：" + (reasons.values.firstOrNull() ?: "原因不明")
            notifyCue(eventId, result, question, short, settings, onlyAlertOnce = true, status = AnswerStatus.FAILED)
        }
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
        status: AnswerStatus,
        slot: Int = NOTIFICATION_ACTIVE_CUE
    ) {
        val answered = status == AnswerStatus.DONE || status == AnswerStatus.STREAMING
        // The text goes back a minute; the banner has room for one line, and that is the last one.
        val said = transcript.lineSequence().lastOrNull { it.isNotBlank() } ?: transcript
        val content = when {
            answer.isNullOrBlank() -> transcript
            answered -> "$transcript\n\n建议回答：$answer"
            else -> "$transcript\n\n$answer"
        }
        val builder = NotificationCompat.Builder(
            this,
            ClassCueApplication.alertChannelId(settings.phoneVibrationEnabled)
        )
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle(cueTitle(result))
            .setContentText(
                when (status) {
                    AnswerStatus.NONE -> said
                    AnswerStatus.CALLING -> "正在调用 AI…"
                    AnswerStatus.STREAMING -> "AI 正在回答，点此查看"
                    AnswerStatus.DONE -> "AI 回答已生成，点此查看"
                    // What the teacher said matters more than why the AI is silent.
                    AnswerStatus.LIMITED -> "$said · 自动 AI 已达上限"
                    AnswerStatus.FAILED -> "$said · $answer"
                }
            )
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setContentIntent(openAlertIntent(eventId))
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
        // There is nothing to answer when a roll call may have started.
        if (slot == NOTIFICATION_ACTIVE_CUE && settings.aiEnabled && settings.aiProfiles.any { it.enabled } &&
            ClassCueApplication.historyStore.getEvent(eventId) != null
        ) {
            builder.addAction(0, "AI 重答", retryAiIntent(eventId))
        }
        val notification = builder.build()
        getSystemService(NotificationManager::class.java)
            .notify(slot, notification)
        if (running.get() && slot == NOTIFICATION_ACTIVE_CUE) updateListeningNotification(status.listeningText)
    }

    private fun cueTitle(result: CueResult): String = CueTitles.of(result.type, result.reason)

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

    /** Opens the alert itself, wherever the student last was in the app. */
    private fun openAlertIntent(eventId: Long): PendingIntent = PendingIntent.getActivity(
        this,
        eventId.toInt(),
        Intent(this, MainActivity::class.java).apply {
            // Extras do not tell PendingIntents apart; the action keeps an event ID from colliding
            // with the request codes of the other notifications.
            action = ACTION_OPEN_ALERT
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_ALERT, eventId)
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
        val result = CueResult(type, RiskLevel.HIGH, 0.96, intent.getStringExtra(EXTRA_TEST_REASON) ?: "提醒测试")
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
        /**
         * AI requests outlive the service, so an answer that arrives after the lesson ended is still
         * saved. What tells an old request from a new one is therefore shared, too: the answers so
         * far and the number of the latest request by event, and the alert that is on screen.
         */
        private val aiScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val aiAnswers = ConcurrentHashMap<Long, ConcurrentHashMap<String, AiAnswerText.Answer>>()
        private val aiGenerations = ConcurrentHashMap<Long, AtomicInteger>()
        @Volatile private var latestCueEventId = 0L

        const val ACTION_START = "com.classcue.kexing.START"
        const val ACTION_STOP = "com.classcue.kexing.STOP"
        const val ACTION_TEST_ALERT = "com.classcue.kexing.TEST_ALERT"
        const val EXTRA_TEST_TEXT = "test_text"
        const val EXTRA_TEST_TYPE = "test_type"
        const val EXTRA_TEST_REASON = "test_reason"
        const val ACTION_RETRY_AI = "com.classcue.kexing.RETRY_AI"
        const val ACTION_KEEP_LISTENING = "com.classcue.kexing.KEEP_LISTENING"
        /** Saves the running lesson and starts the one in [EXTRA_COURSE_NAME]. */
        const val ACTION_SWITCH_COURSE = "com.classcue.kexing.SWITCH_COURSE"
        const val EXTRA_COURSE_NAME = "course_name"
        const val EXTRA_EVENT_ID = "event_id"
        /** Recording file name of the lesson to open, set by the lesson summary notification. */
        const val EXTRA_OPEN_RECORDING = "open_recording"
        /** Event ID of the alert to show, set by the alert notification. */
        const val EXTRA_OPEN_ALERT = "open_alert"
        private const val ACTION_OPEN_ALERT = "com.classcue.kexing.OPEN_ALERT"
        const val EXTRA_QUESTION = "question"
        const val EXTRA_PROFILE_IDS = "profile_ids"
        private const val NOTIFICATION_LISTENING = 2001
        const val NOTIFICATION_ACTIVE_CUE = 2100
        private const val NOTIFICATION_LIKELY_ROLL_CALL = 2101
        private const val NOTIFICATION_CAPTURE_PROBLEM = 2200
        private const val CAPTURE_CHECK_INTERVAL_MS = 2_000L
        private const val NOTIFICATION_STORAGE = 2300
        private const val NOTIFICATION_LESSON_END = 2400
        private const val NOTIFICATION_SUMMARY = 2500
        private const val NOTIFICATION_RECOGNIZER = 2600
        private const val MAX_RECOGNIZER_RESTARTS = 1
        private const val RECOGNIZER_RESTART_DELAY_MS = 2_000L
        /** After running this long the recognizer earns another restart. */
        private const val RECOGNIZER_STABLE_MS = 5L * 60_000L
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
        FAILED("AI 没有回答 · 点开看原因"),
        DONE("AI 回答已生成 · 点开查看")
    }

}
