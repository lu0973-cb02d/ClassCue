package com.classcue.kexing.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.classcue.kexing.engine.CueResult
import com.classcue.kexing.engine.CueType
import com.classcue.kexing.engine.ModelDownloadPhase
import com.classcue.kexing.engine.ModelDownloadState
import com.classcue.kexing.engine.OfflineModelPack
import com.classcue.kexing.engine.RiskLevel
import com.classcue.kexing.engine.SessionPhase
import com.classcue.kexing.engine.SessionState
import com.classcue.kexing.engine.StartReadiness
import com.classcue.kexing.engine.TranscriptLine
import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.TranscriptionModelSize
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Screens not covered by the other screenshot tests, rendered for design reviews (-Pscreenshots). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h860dp-xhdpi")
class DesignReviewScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val start = 1_760_500_800_000L
    private val settings = AppSettings(courseName = "微观经济学", displayName = "张伟", aliases = listOf("小张"))

    @Test
    fun listenScreenIdle() {
        compose.setContent {
            ClassCueTheme {
                ListenScreen(
                    modifier = Modifier,
                    session = SessionState(phase = SessionPhase.STOPPED, statusText = "尚未开始"),
                    settings = settings,
                    hasAudioPermission = true,
                    hasNotificationPermission = true,
                    onStart = {}, onStop = {}, onTestAlert = {}, onOpenSettings = {}, onUpdateSettings = {},
                    latestEvent = null, onRetryEvent = {},
                    interruptedSession = null,
                    onDismissInterrupted = {}
                )
            }
        }
        compose.saveScreenshot("design_listen_idle")
    }

    @Test
    fun listenScreenListeningWithCue() {
        compose.setContent {
            ClassCueTheme {
                ListenScreen(
                    modifier = Modifier,
                    session = SessionState(
                        phase = SessionPhase.LISTENING,
                        startedAt = start,
                        statusText = "正在听课 · 离线转写已就绪 · 原始录音已开启",
                        partialText = "那么上大学的机会成本",
                        transcript = listOf(
                            TranscriptLine("好我们今天接着讲机会成本", start + 60_000L, true),
                            TranscriptLine("机会成本是指为了得到某种东西而放弃的最高价值", start + 75_000L, true),
                            TranscriptLine("张伟你来回答一下", start + 98_000L, true)
                        ),
                        lastCue = CueResult(CueType.DIRECT_QUESTION, RiskLevel.HIGH, 0.92, "检测到称呼和提问语气"),
                        recordingBytes = 42_000_000L,
                        inputLevel = 46,
                        recognizerMode = "中档 · Zipformer 流式 · 系统自动选择输入"
                    ),
                    settings = settings,
                    hasAudioPermission = true,
                    hasNotificationPermission = true,
                    onStart = {}, onStop = {}, onTestAlert = {}, onOpenSettings = {}, onUpdateSettings = {},
                    latestEvent = null, onRetryEvent = {},
                    interruptedSession = null,
                    onDismissInterrupted = {}
                )
            }
        }
        compose.saveScreenshot("design_listen_active")
    }

    @Test
    @Config(qualifiers = "w400dp-h4200dp-xhdpi")
    fun settingsScreenFull() {
        compose.setContent {
            ClassCueTheme {
                SettingsScreen(
                    modifier = Modifier,
                    settings = settings.copy(transcriptionModelSize = TranscriptionModelSize.MEDIUM),
                    recordings = emptyList(),
                    modelStates = mapOf(
                        OfflineModelPack.MEDIUM to ModelDownloadState(OfflineModelPack.MEDIUM, ModelDownloadPhase.READY, message = "已安装"),
                        OfflineModelPack.LARGE to ModelDownloadState(OfflineModelPack.LARGE, ModelDownloadPhase.NOT_DOWNLOADED, message = "未下载")
                    ),
                    apiKeys = emptyMap(),
                    hasAudioPermission = true,
                    hasNotificationPermission = true,
                    alertChannelReady = true,
                    onUpdateSettings = {}, onApiKeyChange = { _, _ -> }, onDeleteAiProfile = {},
                    onDownloadModel = {}, onPauseModelDownload = {}, onDeleteModel = {},
                    modelDeletionEnabled = true,
                    onTestAlert = {}, wearEngineStatus = "尚未测试 Wear Engine 直连", onTestWearEngine = {},
                    onOpenNotificationSettings = {}, onOpenLiveUpdateSettings = {}, onOpenBatterySettings = {}
                )
            }
        }
        compose.saveScreenshot("design_settings_full")
    }

    @Test
    fun startReadinessDialog() {
        compose.setContent {
            ClassCueTheme {
                StartReadinessDialog(
                    issues = StartReadiness.issues(
                        StartReadiness.Inputs(TranscriptionModelSize.MEDIUM, false, false, false, true, true)
                    ),
                    onFix = {}, onStart = {}, onDismiss = {}
                )
            }
        }
        compose.saveDialogScreenshot("design_readiness_dialog")
    }
}
