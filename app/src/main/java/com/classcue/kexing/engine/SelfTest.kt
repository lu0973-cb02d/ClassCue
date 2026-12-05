package com.classcue.kexing.engine

import com.classcue.kexing.model.AppSettings

/** One line of the self-test report. */
data class SelfTestStep(val title: String, val state: State, val detail: String = "") {
    enum class State {
        WAITING, RUNNING, PASSED, FAILED, SKIPPED,
        /** Done by the app, but only the student can tell whether it worked (a banner, a vibration). */
        CHECK_YOURSELF
    }
}

/** The pure parts of the self-test: the sentence spoken and what counts as passing. */
object SelfTestJudge {
    const val NAME = "姓名"
    const val SPEECH = "语音合成"
    const val RECOGNITION = "离线识别"
    const val DECISION = "提醒判断"
    const val BANNER = "横幅通知"
    const val VIBRATION = "震动"
    val STEPS = listOf(NAME, SPEECH, RECOGNITION, DECISION, BANNER, VIBRATION)

    fun sentence(settings: AppSettings): String = "${settings.displayName.trim()}，请你来回答一下这个问题。"

    /** A recognizer result in the order it arrived; finals end a sentence. */
    data class Heard(val text: String, val isFinal: Boolean)

    data class Verdict(val alert: CueEngine.Alert?, val heardText: String, val nameHeard: Boolean) {
        val passed: Boolean get() = alert != null && nameHeard
    }

    /**
     * Runs what the recognizer heard through a fresh alert engine exactly as a lesson would.
     * The sentence also contains "请你来回答", which alerts on its own, so the test only passes
     * when the name was heard too ([Verdict.passed]).
     */
    fun evaluate(heard: List<Heard>, settings: AppSettings, nameSounds: CueClassifier.NameSoundMatcher?, startAt: Long): Verdict {
        val engine = CueEngine(nameSounds)
        val engineSettings = CueEngine.Settings.from(settings)
        var alert: CueEngine.Alert? = null
        heard.forEachIndexed { index, item ->
            val now = startAt + index * 200L
            val found = if (item.isFinal) {
                engine.onFinal(item.text, now, engineSettings).alert
            } else {
                engine.onPartial(item.text, now, engineSettings)?.alert
            }
            if (alert == null) alert = found
        }
        val text = heard.filter { it.isFinal }.joinToString("") { it.text.trim() }
            .ifEmpty { heard.lastOrNull()?.text?.trim().orEmpty() }
        val nameHeard = text.isNotEmpty() && CueClassifier.mentionsIdentity(text, settings.classifierConfig(), nameSounds)
        return Verdict(alert, text, nameHeard)
    }

    /** Advice when the spoken sentence did not alert. */
    fun noAlertAdvice(verdict: Verdict, settings: AppSettings): String = buildString {
        if (verdict.heardText.isEmpty()) {
            append("识别器没有输出文字。")
            return@buildString
        }
        if (verdict.alert != null) {
            append("提醒只是被“请你来回答”这类说法触发的，")
        } else {
            append("识别为“${verdict.heardText}”，但没有触发提醒。")
        }
        if (!verdict.nameHeard) {
            append("名字没有被认出来：可以在“我可能被叫到的称呼”里补上常被识别成的写法")
            if (settings.transcriptionModelSize != com.classcue.kexing.model.TranscriptionModelSize.SMALL && !settings.nameHotwordsEnabled) {
                append("，或在“语音转写”里打开名字热词")
            }
            append("。")
        } else {
            append("可以调高灵敏度，或检查“检测范围”。")
        }
    }
}
