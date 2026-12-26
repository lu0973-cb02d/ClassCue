@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.classcue.kexing.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import com.classcue.kexing.engine.ModelDownloadState
import com.classcue.kexing.engine.OfflineModelPack
import com.classcue.kexing.engine.InterruptedSession
import com.classcue.kexing.engine.SessionPhase
import com.classcue.kexing.engine.SessionState
import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.data.BackupRunner
import com.classcue.kexing.engine.SelfTestStep
import com.classcue.kexing.model.CueFeedback
import com.classcue.kexing.model.FeedbackStats
import com.classcue.kexing.model.HistoryEvent
import com.classcue.kexing.model.LessonArchive
import com.classcue.kexing.model.LessonSummary
import com.classcue.kexing.model.SearchHit
import com.classcue.kexing.model.RecordingInfo
import com.classcue.kexing.model.TranscriptRecord
import java.io.File
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.runtime.LaunchedEffect
import com.classcue.kexing.model.Timetable
import java.time.LocalDateTime
import kotlinx.coroutines.delay

/** Bottom-bar tabs; the title is used both in the top bar and under the icon. */
internal enum class Destination(val title: String) { LISTEN("听课"), SCHEDULE("课表"), HISTORY("记录"), SETTINGS("设置") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClassCueRoot(
    session: SessionState,
    settings: AppSettings,
    events: List<HistoryEvent>,
    transcripts: List<TranscriptRecord>,
    lessonSummaries: List<LessonSummary>,
    recordings: List<RecordingInfo>,
    modelStates: Map<OfflineModelPack, ModelDownloadState>,
    interruptedSession: InterruptedSession?,
    onDismissInterrupted: () -> Unit,
    apiKeys: Map<String, String>,
    notificationPermissionGranted: Boolean,
    alertChannelReady: Boolean,
    audioPermissionGranted: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onTestAlert: () -> Unit,
    wearEngineStatus: String,
    onTestWearEngine: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onApiKeyChange: (String, String) -> Unit,
    onDeleteAiProfile: (String) -> Unit,
    onDeleteHistory: () -> Unit,
    onRetryAi: (Long, String, List<String>) -> Unit,
    onDownloadModel: (OfflineModelPack) -> Unit,
    onPauseModelDownload: () -> Unit,
    onDeleteModel: (OfflineModelPack) -> Unit,
    onPlayRecording: (File) -> Unit,
    onShareRecording: (File) -> Unit,
    onDeleteRecording: (File) -> Unit,
    onExportAllMarkdown: () -> Unit,
    onExportCourseMarkdown: (String) -> Unit,
    onExportLessonMarkdown: (LessonSummary) -> Unit,
    onDeleteLesson: (LessonSummary) -> Unit,
    loadLesson: suspend (LessonSummary) -> LessonArchive?,
    searchHistory: suspend (String) -> List<SearchHit>,
    timetable: Timetable,
    onUpdateTimetable: ((Timetable) -> Timetable) -> Unit,
    courseConfirmRequest: String?,
    onConsumeCourseConfirmRequest: () -> Unit,
    onDeleteCompressedOriginals: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenLiveUpdateSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onRequestPermissions: () -> Unit,
    /** Recording file name of a lesson to open (from the lesson summary notification). */
    openLessonRequest: String? = null,
    onConsumeOpenLessonRequest: () -> Unit = {},
    /** Event ID of an alert opened from its notification. */
    openAlertRequest: Long? = null,
    onConsumeOpenAlertRequest: () -> Unit = {},
    onSwitchCourse: (String) -> Unit = {},
    onEventFeedback: (Long, CueFeedback) -> Unit = { _, _ -> },
    onMarkMissed: (Long, Boolean) -> Unit = { _, _ -> },
    feedbackStats: FeedbackStats = FeedbackStats(),
    onExportFeedback: () -> Unit = {},
    backupStatus: BackupRunner.Status = BackupRunner.Status.Idle,
    onBackup: (Boolean) -> Unit = {},
    onRestore: () -> Unit = {},
    onDismissBackupStatus: () -> Unit = {},
    selfTestSteps: List<SelfTestStep> = emptyList(),
    selfTestRunning: Boolean = false,
    onStartSelfTest: () -> Unit = {}
) {
    var destination by rememberSaveable { mutableStateOf(Destination.LISTEN) }
    // Second-level pages. They are saved by key so rotation or process recreation reopens them.
    var settingsSection by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    var openedLessonKey by rememberSaveable { mutableStateOf<String?>(null) }
    var openedLessonFocus by rememberSaveable { mutableStateOf<Long?>(null) }
    val openedLesson = openedLessonKey?.let { key ->
        lessonSummaries.firstOrNull { lessonKey(it) == key }?.let { OpenedLesson(it, openedLessonFocus) }
    }
    val lessonPageOpen = destination == Destination.HISTORY && openedLesson != null
    val settingsPage = settingsSection.takeIf { destination == Destination.SETTINGS }
    BackHandler(enabled = settingsPage != null) { settingsSection = null }
    LaunchedEffect(openLessonRequest, lessonSummaries) {
        val recording = openLessonRequest ?: return@LaunchedEffect
        val lesson = lessonSummaries.firstOrNull { it.recordingName == recording }
        // The new lesson may not be in the list yet; wait for it unless the list is already loaded
        // and simply has no text for that recording.
        if (lesson == null && lessonSummaries.isEmpty()) return@LaunchedEffect
        destination = Destination.HISTORY
        openedLessonKey = lesson?.let(::lessonKey)
        openedLessonFocus = null
        onConsumeOpenLessonRequest()
    }
    LaunchedEffect(courseConfirmRequest) {
        if (courseConfirmRequest != null) destination = Destination.LISTEN
    }
    var showAlert by remember { mutableStateOf(false) }
    /** The alert whose notification was tapped during this lesson. */
    var tappedAlert by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(openAlertRequest, lessonSummaries.isEmpty()) {
        val id = openAlertRequest ?: return@LaunchedEffect
        val listening = session.phase != SessionPhase.STOPPED
        // After a cold start the history is still loading; this restarts as soon as it is there.
        if (!listening && lessonSummaries.isEmpty()) delay(HISTORY_LOAD_WAIT_MS)
        val event = events.firstOrNull { it.id == id }
        val current = listening && (event == null || event.createdAt >= (session.startedAt ?: 0L))
        val lesson = event?.let { alert ->
            lessonSummaries.firstOrNull { it.recordingName == alert.recordingName && it.courseName == alert.courseName }
        }
        if (!current && event != null && lesson != null) {
            // Its lesson is over; the lesson page has the alert between the sentences around it.
            destination = Destination.HISTORY
            openedLessonKey = lessonKey(lesson)
            openedLessonFocus = event.createdAt
        } else {
            destination = Destination.LISTEN
            showAlert = current
            tappedAlert = id
        }
        onConsumeOpenAlertRequest()
    }
    var retryEvent by remember { mutableStateOf<HistoryEvent?>(null) }
    retryEvent?.let { event ->
        AiRetryDialog(
            event = event,
            settings = settings,
            onDismiss = { retryEvent = null },
            onSend = { question, profileIds ->
                onRetryAi(event.id, question, profileIds)
                retryEvent = null
            }
        )
    }
    Scaffold(
        topBar = {
            when {
                // The lesson page draws its own header with a back button.
                lessonPageOpen -> Unit
                settingsPage != null -> TopAppBar(
                    title = { Text(settingsPage.title, fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        IconButton(onClick = { settingsSection = null }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回设置")
                        }
                    }
                )
                else -> CenterAlignedTopAppBar(
                    title = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(destination.title, fontWeight = FontWeight.SemiBold)
                            if (destination == Destination.LISTEN && session.phase == SessionPhase.LISTENING) {
                                Text("录音与识别运行中", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                )
            }
        },
        bottomBar = {
            if (!lessonPageOpen && settingsPage == null) NavigationBar {
                NavigationBarItem(
                    selected = destination == Destination.LISTEN,
                    onClick = { destination = Destination.LISTEN },
                    icon = { Icon(Icons.Rounded.GraphicEq, null) },
                    label = { Text(Destination.LISTEN.title) },
                    colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.primaryContainer)
                )
                NavigationBarItem(
                    selected = destination == Destination.SCHEDULE,
                    onClick = { destination = Destination.SCHEDULE },
                    icon = { Icon(Icons.Rounded.CalendarMonth, null) },
                    label = { Text(Destination.SCHEDULE.title) }
                )
                NavigationBarItem(
                    selected = destination == Destination.HISTORY,
                    onClick = { destination = Destination.HISTORY },
                    icon = { Icon(Icons.Rounded.History, null) },
                    label = { Text(Destination.HISTORY.title) }
                )
                NavigationBarItem(
                    selected = destination == Destination.SETTINGS,
                    onClick = { destination = Destination.SETTINGS },
                    icon = { Icon(Icons.Rounded.Settings, null) },
                    label = { Text(Destination.SETTINGS.title) }
                )
            }
        }
    ) { padding ->
        when (destination) {
            Destination.LISTEN -> ListenScreen(
                modifier = Modifier.padding(padding),
                session = session,
                settings = settings,
                hasAudioPermission = audioPermissionGranted,
                hasNotificationPermission = notificationPermissionGranted,
                onStart = onStart,
                onStop = onStop,
                onTestAlert = onTestAlert,
                onOpenSettings = { section ->
                    settingsSection = section
                    destination = Destination.SETTINGS
                },
                onRequestPermissions = onRequestPermissions,
                onUpdateSettings = onUpdateSettings,
                latestEvent = alertOnListenPage(events, session.startedAt, tappedAlert),
                interruptedSession = interruptedSession,
                onDismissInterrupted = onDismissInterrupted,
                timetable = timetable,
                confirmRequest = courseConfirmRequest,
                onConsumeConfirmRequest = onConsumeCourseConfirmRequest,
                onRetryEvent = { retryEvent = it },
                onEventFeedback = { event, value -> onEventFeedback(event.id, value) },
                onSwitchCourse = onSwitchCourse,
                showAlert = showAlert,
                onAlertShown = { showAlert = false }
            )
            Destination.SCHEDULE -> {
                var clock by remember { mutableStateOf(LocalDateTime.now()) }
                LaunchedEffect(Unit) {
                    while (true) {
                        clock = LocalDateTime.now()
                        delay(30_000)
                    }
                }
                ScheduleScreen(
                    modifier = Modifier.padding(padding),
                    timetable = timetable,
                    now = clock,
                    onUpdate = onUpdateTimetable
                )
            }
            Destination.HISTORY -> HistoryScreen(
                modifier = Modifier.padding(padding),
                events = events,
                transcripts = transcripts,
                lessonSummaries = lessonSummaries,
                recordings = recordings,
                currentCourseName = settings.courseName,
                onDeleteHistory = onDeleteHistory,
                onRetryEvent = { retryEvent = it },
                onPlayRecording = onPlayRecording,
                onShareRecording = onShareRecording,
                onDeleteRecording = onDeleteRecording,
                onExportAllMarkdown = onExportAllMarkdown,
                onExportCourseMarkdown = onExportCourseMarkdown,
                onExportLessonMarkdown = onExportLessonMarkdown,
                onDeleteLesson = onDeleteLesson,
                aiEnabled = settings.aiEnabled,
                loadLesson = loadLesson,
                searchHistory = searchHistory,
                openedLesson = openedLesson,
                onEventFeedback = { event, value -> onEventFeedback(event.id, value) },
                onMarkMissed = { record, value -> onMarkMissed(record.id, value) },
                onOpenLesson = { opened ->
                    openedLessonKey = opened?.let { lessonKey(it.summary) }
                    openedLessonFocus = opened?.focusAt
                },
                onDeleteCompressedOriginals = onDeleteCompressedOriginals
            )
            Destination.SETTINGS -> SettingsScreen(
                modifier = Modifier.padding(padding),
                section = settingsPage,
                onOpenSection = { settingsSection = it },
                settings = settings,
                recordings = recordings,
                modelStates = modelStates,
                apiKeys = apiKeys,
                hasAudioPermission = audioPermissionGranted,
                hasNotificationPermission = notificationPermissionGranted,
                alertChannelReady = alertChannelReady,
                onUpdateSettings = onUpdateSettings,
                onApiKeyChange = onApiKeyChange,
                onDeleteAiProfile = onDeleteAiProfile,
                onDownloadModel = onDownloadModel,
                onPauseModelDownload = onPauseModelDownload,
                onDeleteModel = onDeleteModel,
                modelDeletionEnabled = session.phase == SessionPhase.STOPPED,
                onTestAlert = onTestAlert,
                wearEngineStatus = wearEngineStatus,
                onTestWearEngine = onTestWearEngine,
                onOpenNotificationSettings = onOpenNotificationSettings,
                onOpenLiveUpdateSettings = onOpenLiveUpdateSettings,
                onOpenBatterySettings = onOpenBatterySettings,
                onRequestPermissions = onRequestPermissions,
                feedbackStats = feedbackStats,
                onExportFeedback = onExportFeedback,
                backupStatus = backupStatus,
                onBackup = onBackup,
                onRestore = onRestore,
                onDismissBackupStatus = onDismissBackupStatus,
                selfTestSteps = selfTestSteps,
                selfTestRunning = selfTestRunning,
                onStartSelfTest = onStartSelfTest
            )
        }
    }
}

private const val HISTORY_LOAD_WAIT_MS = 1_500L
