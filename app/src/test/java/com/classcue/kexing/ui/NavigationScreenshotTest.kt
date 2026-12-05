package com.classcue.kexing.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.classcue.kexing.engine.SessionPhase
import com.classcue.kexing.engine.SessionState
import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.LessonArchive
import com.classcue.kexing.model.LessonSummary
import com.classcue.kexing.model.Timetable
import com.classcue.kexing.model.TranscriptRecord
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Second-level pages hide the bottom bar and show one top bar with a back button. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h860dp-xhdpi")
class NavigationScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val start = 1_760_500_800_000L
    private val recording = "class_$start.wav"
    private val summary = LessonSummary("微观经济学", recording, start + 60_000L, start + 5_400_000L, 2, 0)
    private val lines = listOf(
        TranscriptRecord(1, start + 62_000L, "好，我们今天接着讲机会成本", recording, "微观经济学"),
        TranscriptRecord(2, start + 75_000L, "机会成本是指为了得到某种东西而放弃的最高价值", recording, "微观经济学")
    )

    private fun setRoot() {
        compose.setContent {
            ClassCueTheme {
                ClassCueRoot(
                    session = SessionState(phase = SessionPhase.STOPPED, statusText = "尚未开始"),
                    settings = AppSettings(courseName = "微观经济学", displayName = "张伟"),
                    events = emptyList(), transcripts = lines, lessonSummaries = listOf(summary),
                    recordings = emptyList(), modelStates = emptyMap(),
                    interruptedSession = null, onDismissInterrupted = {},
                    apiKeys = emptyMap(),
                    notificationPermissionGranted = true, alertChannelReady = true, audioPermissionGranted = true,
                    onStart = {}, onStop = {}, onTestAlert = {},
                    wearEngineStatus = "", onTestWearEngine = {},
                    onUpdateSettings = {}, onApiKeyChange = { _, _ -> }, onDeleteAiProfile = {},
                    onDeleteHistory = {}, onRetryAi = { _, _, _ -> },
                    onDownloadModel = {}, onPauseModelDownload = {}, onDeleteModel = {},
                    onPlayRecording = {}, onShareRecording = {}, onDeleteRecording = {},
                    onExportAllMarkdown = {}, onExportCourseMarkdown = {}, onExportLessonMarkdown = {},
                    onDeleteLesson = {},
                    loadLesson = { LessonArchive(it.courseName, it.recordingName, it.startedAt, it.endedAt, lines, emptyList()) },
                    searchHistory = { emptyList() },
                    timetable = Timetable(),
                    onUpdateTimetable = {},
                    courseConfirmRequest = null, onConsumeCourseConfirmRequest = {},
                    onDeleteCompressedOriginals = {},
                    onOpenNotificationSettings = {}, onOpenLiveUpdateSettings = {}, onOpenBatterySettings = {},
                    onRequestPermissions = {}
                )
            }
        }
    }

    @Test
    fun settingsSubPageHasBackAndNoBottomBar() {
        setRoot()
        compose.onNodeWithText(Destination.SETTINGS.title).performClick()
        compose.onNodeWithText(SettingsSection.AI.title).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(Destination.LISTEN.title).assertCountEquals(0)
        compose.saveScreenshot("nav_settings_ai")
        compose.onNodeWithContentDescription("返回设置").performClick()
        compose.onAllNodesWithText(Destination.LISTEN.title).assertCountEquals(1)
    }

    @Test
    fun lessonPageHasOneTopBarAndNoBottomBar() {
        setRoot()
        compose.onNodeWithText(Destination.HISTORY.title).performClick()
        compose.waitForIdle()
        compose.saveScreenshot("nav_history_list")
        compose.onNodeWithText("查看与回放").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(Destination.LISTEN.title).assertCountEquals(0)
        compose.onAllNodesWithText(Destination.HISTORY.title).assertCountEquals(0)
        compose.saveScreenshot("nav_lesson_detail")
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onAllNodesWithText(Destination.LISTEN.title).assertCountEquals(1)
    }
}
