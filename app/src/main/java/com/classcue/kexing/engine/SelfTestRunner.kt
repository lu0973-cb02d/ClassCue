package com.classcue.kexing.engine

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.classcue.kexing.ClassCueApplication
import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.TranscriptionModelSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import com.classcue.kexing.engine.SelfTestJudge as Judge
import com.classcue.kexing.engine.SelfTestStep.State

/**
 * End-to-end self-test on the phone: the system text-to-speech engine says a sentence with the
 * student's name, the audio goes through the same offline recognizer and alert logic as a lesson,
 * and a real banner and vibration go out. The microphone is not involved and nothing is saved.
 */
object SelfTestRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _steps = MutableStateFlow<List<SelfTestStep>>(emptyList())
    val steps: StateFlow<List<SelfTestStep>> = _steps
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private const val CHUNK_BYTES = 3_200 // 100 ms of 16 kHz 16-bit audio

    fun start(context: Context) {
        if (_running.value) return
        if (ClassCueRuntime.session.value.phase != SessionPhase.STOPPED) {
            _steps.value = listOf(SelfTestStep("自检", State.FAILED, "正在听课，结束本节课后再自检。"))
            return
        }
        _running.value = true
        _steps.value = Judge.STEPS.map { SelfTestStep(it, State.WAITING) }
        val app = context.applicationContext
        scope.launch {
            try {
                run(app)
            } catch (error: Throwable) {
                val current = _steps.value.firstOrNull { it.state == State.RUNNING }?.title ?: Judge.NAME
                set(current, State.FAILED, error.message ?: error.javaClass.simpleName)
                skipRemaining("前一步没有通过")
            } finally {
                _running.value = false
            }
        }
    }

    private fun set(title: String, state: State, detail: String = "") {
        _steps.value = _steps.value.map { if (it.title == title) SelfTestStep(title, state, detail) else it }
    }

    private fun skipRemaining(reason: String) {
        _steps.value = _steps.value.map {
            if (it.state == State.WAITING || it.state == State.RUNNING) SelfTestStep(it.title, State.SKIPPED, reason) else it
        }
    }

    private suspend fun run(app: Context) {
        val settings = ClassCueApplication.settingsStore.settings.value
        set(Judge.NAME, State.RUNNING)
        if (settings.displayName.isBlank()) {
            set(Judge.NAME, State.FAILED, "先在“身份与提醒规则”里填写姓名。")
            skipRemaining("没有姓名")
            return
        }
        set(Judge.NAME, State.PASSED, settings.displayName.trim())

        val sentence = Judge.sentence(settings)
        set(Judge.SPEECH, State.RUNNING, "正在用手机自带的语音合成念：$sentence")
        val samples = synthesize(app, sentence)
        set(Judge.SPEECH, State.PASSED, "“$sentence”，约 ${"%.1f".format(Locale.ROOT, samples.size / 16_000.0)} 秒")

        set(Judge.RECOGNITION, State.RUNNING, "正在加载离线模型并识别…")
        val (heard, recognizer) = recognize(app, settings, samples)
        val verdict = Judge.evaluate(heard, settings, AndroidPinyin.matcher(), System.currentTimeMillis())
        if (verdict.heardText.isEmpty()) {
            set(Judge.RECOGNITION, State.FAILED, "${recognizer}没有识别出文字。")
            skipRemaining("没有识别结果")
            return
        }
        set(Judge.RECOGNITION, State.PASSED, "${recognizer}识别为“${verdict.heardText}”")

        val alert = verdict.alert
        if (alert == null || !verdict.passed) {
            set(Judge.DECISION, State.FAILED, Judge.noAlertAdvice(verdict, settings))
            skipRemaining("没有触发提醒")
            return
        }
        val percent = (alert.result.confidence * 100).roundToInt()
        set(
            Judge.DECISION, State.PASSED,
            "判断为“${cueTitle(alert.result.type)}”，置信度 $percent%" + if (alert.early) "，句子没说完就提醒了" else ""
        )

        set(Judge.BANNER, State.RUNNING, "正在发出提醒…")
        checkBanner(app, settings, alert)
        checkVibration(app, settings)
    }

    private fun cueTitle(type: CueType): String = when (type) {
        CueType.ROLL_CALL -> "可能正在点名"
        CueType.DIRECT_QUESTION -> "老师可能在问你"
        CueType.GENERAL_QUESTION -> "老师提出了问题"
        CueType.NONE -> "课堂记录"
    }

    private suspend fun synthesize(app: Context, text: String): ShortArray {
        val tts = withContext(Dispatchers.Main) {
            val ready = CompletableDeferred<Int>()
            TextToSpeech(app) { status -> ready.complete(status) } to ready
        }.let { (engine, ready) ->
            val status = withTimeoutOrNull(10_000) { ready.await() }
            if (status != TextToSpeech.SUCCESS) {
                engine.shutdown()
                error("手机没有可用的系统语音引擎（文字转语音），无法自检。可在系统设置里搜索“文字转语音”安装。")
            }
            engine
        }
        val file = File(app.cacheDir, "selftest/speech.wav").apply { parentFile?.mkdirs(); delete() }
        try {
            val language = tts.setLanguage(Locale.SIMPLIFIED_CHINESE)
            if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
                error("系统语音引擎没有中文语音。可在系统设置的“文字转语音”里安装中文语音包后再试。")
            }
            val done = CompletableDeferred<Boolean>()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { done.complete(true) }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { done.complete(false) }
                override fun onError(utteranceId: String?, errorCode: Int) { done.complete(false) }
            })
            check(tts.synthesizeToFile(text, Bundle(), file, "classcue-selftest") == TextToSpeech.SUCCESS) { "语音合成失败" }
            when (withTimeoutOrNull(30_000) { done.await() }) {
                true -> Unit
                false -> error("语音合成失败")
                null -> error("语音合成超时")
            }
            val pcm = runCatching { SelfTestAudio.parseWav(file.readBytes()) }
                .getOrElse { error("语音引擎输出的音频无法读取（${it.message}）") }
            val samples = SelfTestAudio.toMono16k(pcm)
            check(samples.size >= 8_000 && samples.any { abs(it.toInt()) > 500 }) { "合成的语音是空的" }
            return samples
        } finally {
            tts.shutdown()
            file.delete()
        }
    }

    /** Feeds the speech through the recognizer the lesson would use; returns what it heard and its name. */
    private fun recognize(app: Context, settings: AppSettings, samples: ShortArray): Pair<List<Judge.Heard>, String> {
        val heard = Collections.synchronizedList(mutableListOf<Judge.Heard>())
        val ready = CountDownLatch(1)
        val failure = AtomicReference<String?>()
        val label = AtomicReference(
            when (settings.transcriptionModelSize) {
                TranscriptionModelSize.SMALL -> "小档"
                TranscriptionModelSize.MEDIUM -> "中档"
                TranscriptionModelSize.LARGE -> "大档"
            }
        )
        val onError: (String) -> Unit = { message ->
            failure.compareAndSet(null, message)
            ready.countDown()
        }
        val transcriber: TranscriberEngine = when (settings.transcriptionModelSize) {
            TranscriptionModelSize.SMALL -> OfflineTranscriber(
                context = app,
                onStatus = {},
                onReady = { ready.countDown() },
                onPartial = { heard += Judge.Heard(it, isFinal = false) },
                onFinal = { text, _ -> heard += Judge.Heard(text, isFinal = true) },
                onError = onError
            )
            TranscriptionModelSize.MEDIUM, TranscriptionModelSize.LARGE -> SherpaTranscriber(
                context = app,
                secondPass = settings.transcriptionModelSize == TranscriptionModelSize.LARGE,
                nameHotwords = settings.takeIf { it.nameHotwordsEnabled }
                    ?.let { listOf(it.displayName) + it.aliases }
                    .orEmpty(),
                numThreads = if (settings.powerSavingRecognition) 2 else 4,
                onStatus = {},
                onReady = { ready.countDown() },
                onPartial = { heard += Judge.Heard(it, isFinal = false) },
                onFinal = { text, _ -> heard += Judge.Heard(text, isFinal = true) },
                onFallback = { label.set("小档（${label.get()}模型不可用，已自动改用）") },
                onError = onError
            )
        }
        transcriber.start()
        try {
            check(ready.await(120, TimeUnit.SECONDS)) { "模型加载超时" }
            failure.get()?.let { error("离线识别出错：$it") }
            val bytes = SelfTestAudio.toPcmBytes(samples, beforeMs = 500, afterMs = 1_500)
            var offset = 0
            while (offset < bytes.size) {
                val end = minOf(offset + CHUNK_BYTES, bytes.size)
                transcriber.offer(bytes.copyOfRange(offset, end))
                offset = end
            }
        } finally {
            // Stopping drains the queue and flushes the last sentence.
            transcriber.stop()
        }
        failure.get()?.let { error("离线识别出错：$it") }
        return heard.toList() to label.get()
    }

    private suspend fun checkBanner(app: Context, settings: AppSettings, alert: CueEngine.Alert) {
        val manager = app.getSystemService(NotificationManager::class.java)
        val since = System.currentTimeMillis()
        val sent = runCatching {
            app.startService(
                Intent(app, ListenService::class.java)
                    .setAction(ListenService.ACTION_TEST_ALERT)
                    .putExtra(ListenService.EXTRA_TEST_TEXT, alert.contextWindow)
                    .putExtra(ListenService.EXTRA_TEST_TYPE, alert.result.type.name)
            )
        }.isSuccess
        if (!sent) {
            set(Judge.BANNER, State.FAILED, "课醒已切到后台，系统不允许发出测试提醒；请停留在本页重新自检。")
            set(Judge.VIBRATION, State.SKIPPED, "提醒没有发出")
            return
        }
        delay(1_500)
        val posted = manager.activeNotifications.any {
            it.id == ListenService.NOTIFICATION_ACTIVE_CUE && it.postTime >= since - 1_000
        }
        val problems = buildList {
            if (!manager.areNotificationsEnabled()) add("课醒的通知被关闭了")
            val channel = manager.getNotificationChannel(ClassCueApplication.alertChannelId(settings.phoneVibrationEnabled))
            if (channel != null && channel.importance < NotificationManager.IMPORTANCE_HIGH) {
                add("“课堂提醒”通知没有设为横幅/重要")
            }
        }
        val quiet = manager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        when {
            !posted -> set(
                Judge.BANNER, State.FAILED,
                "提醒通知没有出现在通知栏。" + problems.joinToString("；").ifEmpty { "请检查课醒的通知权限。" }
            )
            problems.isNotEmpty() -> set(Judge.BANNER, State.FAILED, "通知已发出，但${problems.joinToString("；")}。")
            else -> set(
                Judge.BANNER, State.CHECK_YOURSELF,
                "已发出。请确认屏幕顶部弹出过“${cueTitle(alert.result.type)}”横幅。" +
                    if (quiet) "勿扰模式开着，上课时横幅可能不会弹出。" else ""
            )
        }
    }

    private fun checkVibration(app: Context, settings: AppSettings) {
        if (!settings.phoneVibrationEnabled) {
            set(Judge.VIBRATION, State.SKIPPED, "手机震动已在设置里关闭。")
            return
        }
        val vibrator = app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        if (vibrator?.hasVibrator() != true) {
            set(Judge.VIBRATION, State.FAILED, "这台手机没有可用的震动马达。")
            return
        }
        set(Judge.VIBRATION, State.CHECK_YOURSELF, "已随横幅震动（力度 ${settings.vibrationStrength}/5）。请确认是否感觉到。")
    }
}
