@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.classcue.kexing.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import com.classcue.kexing.engine.CueClassifier
import com.classcue.kexing.engine.CueTitles
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.rounded.Person
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddAlert
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.classcue.kexing.engine.InterruptedSession
import com.classcue.kexing.model.ScheduledClass
import com.classcue.kexing.model.Timetable
import com.classcue.kexing.model.TimetableResolver
import java.time.LocalDateTime
import com.classcue.kexing.engine.SessionPhase
import com.classcue.kexing.engine.SessionState
import com.classcue.kexing.model.AppSettings
import com.classcue.kexing.model.CueFeedback
import com.classcue.kexing.model.HistoryEvent
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
internal fun ListenScreen(
    modifier: Modifier,
    session: SessionState,
    settings: AppSettings,
    hasAudioPermission: Boolean,
    hasNotificationPermission: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onTestAlert: () -> Unit,
    /** Opens settings; with a section, opens that sub-page directly. */
    onOpenSettings: (SettingsSection?) -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    latestEvent: HistoryEvent?,
    onRetryEvent: (HistoryEvent) -> Unit,
    interruptedSession: InterruptedSession?,
    onDismissInterrupted: () -> Unit,
    timetable: Timetable = Timetable(),
    confirmRequest: String? = null,
    onConsumeConfirmRequest: () -> Unit = {},
    onRequestPermissions: () -> Unit = {},
    onEventFeedback: (HistoryEvent, CueFeedback) -> Unit = { _, _ -> },
    /** Saves the running lesson and starts listening to another course. */
    onSwitchCourse: (String) -> Unit = {},
    /** An alert was opened from its notification: bring its card to the top. */
    showAlert: Boolean = false,
    onAlertShown: () -> Unit = {}
) {
    val isStopping = session.phase == SessionPhase.STOPPING
    val isActive = session.phase in setOf(
        SessionPhase.STARTING,
        SessionPhase.LISTENING,
        SessionPhase.ERROR,
        SessionPhase.STOPPING
    ) && session.startedAt != null
    var clock by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            clock = LocalDateTime.now()
            delay(30_000)
        }
    }
    val suggestion = remember(timetable, clock) { TimetableResolver.suggestion(timetable, clock) }
    var confirming by remember { mutableStateOf<String?>(null) }
    var confirmingStop by remember { mutableStateOf(false) }
    var switchingTo by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(confirmRequest, isActive) {
        if (confirmRequest != null) {
            when {
                !isActive -> confirming = confirmRequest
                // The reminder of the next class while this one is still running.
                confirmRequest.isNotBlank() && confirmRequest.trim() != settings.courseName.trim() ->
                    switchingTo = confirmRequest.trim()
            }
            onConsumeConfirmRequest()
        }
    }
    // With a timetable, a lesson is confirmed against it before recording starts, unless the typed
    // course already is the one the timetable says is on now.
    val requestStart: () -> Unit = {
        val now = TimetableResolver.suggestion(timetable, LocalDateTime.now())
        when {
            timetable.slots.isEmpty() -> onStart()
            now != null && now.slot.courseName == settings.courseName.trim() -> onStart()
            else -> confirming = ""
        }
    }
    confirming?.let { preselect ->
        CourseConfirmDialog(
            suggestion = TimetableResolver.suggestion(timetable, LocalDateTime.now()),
            typedCourse = settings.courseName,
            knownCourses = timetable.courseNames,
            preselect = preselect.ifBlank { null },
            onDismiss = { confirming = null },
            onConfirm = { chosen ->
                onUpdateSettings { it.copy(courseName = chosen.trim()) }
                confirming = null
                onStart()
            }
        )
    }
    if (confirmingStop) {
        AlertDialog(
            onDismissRequest = { confirmingStop = false },
            title = { Text("结束本节课？") },
            text = { Text("录音和转写会停止并保存，之后不会再提醒。") },
            confirmButton = {
                Button(onClick = { confirmingStop = false; onStop() }) { Text("结束并保存") }
            },
            dismissButton = { TextButton(onClick = { confirmingStop = false }) { Text("继续听课") } }
        )
    }
    switchingTo?.let { course ->
        AlertDialog(
            onDismissRequest = { switchingTo = null },
            title = { Text("切换到《$course》？") },
            text = {
                Text("正在听《${settings.courseName.trim().ifEmpty { "未命名课程" }}》。切换会先保存这节课，再接着听《$course》，之后的录音、文字和提醒都归到新课程下。")
            },
            confirmButton = {
                Button(enabled = !isStopping, onClick = { switchingTo = null; onSwitchCourse(course) }) { Text("保存并切换") }
            },
            dismissButton = { TextButton(onClick = { switchingTo = null }) { Text("继续听这节") } }
        )
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isActive) {
        while (isActive) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    // Only alerts from this lesson belong on the in-class layout.
    val lessonEvent = latestEvent?.takeIf { event -> session.startedAt?.let { event.createdAt >= it } == true }
    val listState = rememberLazyListState()
    LaunchedEffect(showAlert, isActive, lessonEvent?.id) {
        // Outside a lesson the page has no alert card; during one it may still be on its way here.
        if (showAlert && (!isActive || lessonEvent != null)) {
            if (isActive) listState.scrollToItem(ALERT_CARD_INDEX)
            onAlertShown()
        }
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(Spacing.screen, Spacing.sm, Spacing.screen, 28.dp),
        verticalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        if (isActive) {
            item { LessonHeader(settings.courseName) }
            item { StatusCard(session, now) }
            lessonEvent?.let { event ->
                item {
                    EventCard(
                        event = event,
                        // There is nothing to answer when a roll call may have started.
                        canRetry = settings.aiEnabled && event.reason != CueClassifier.REASON_LIKELY_OPENING,
                        onRetry = { onRetryEvent(event) },
                        onFeedback = { onEventFeedback(event, it) }
                    )
                }
            }
            session.lastCue?.let { cue ->
                item {
                    NoticeCard(
                        icon = Icons.Rounded.AddAlert,
                        title = CueTitles.of(cue.type, cue.reason),
                        body = "${cue.reason} · 置信度 ${(cue.confidence * 100).roundToInt()}%",
                        tone = riskTone(cue.risk)
                    )
                }
            }
            item { LiveTranscriptCard(session) }
            item {
                OutlinedButton(
                    onClick = { confirmingStop = true },
                    enabled = !isStopping,
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) {
                    Icon(Icons.Rounded.StopCircle, null)
                    Spacer(Modifier.width(Spacing.sm))
                    Text(if (isStopping) "正在收尾，请稍候…" else "结束本节课并保存")
                }
            }
            item { SensitivityCard(settings, onUpdateSettings) }
        } else {
            if (interruptedSession != null) {
                item { InterruptedSessionCard(interruptedSession, onDismissInterrupted) }
            }
            if (!hasAudioPermission || !hasNotificationPermission) {
                item {
                    NoticeCard(
                        icon = Icons.Rounded.Warning,
                        title = "需要授权后才能可靠提醒",
                        body = "麦克风用于录音与转写；通知用于点名和提问横幅。",
                        tone = Tone.DANGER,
                        actionLabel = "去授权",
                        onAction = onRequestPermissions
                    )
                }
            }
            if (settings.displayName.isBlank() && settings.studentId.isBlank()) {
                item {
                    NoticeCard(
                        icon = Icons.Rounded.Person,
                        title = "先填写你的姓名或学号",
                        body = "否则只能识别面向全班的一般提问，无法判断老师是否在叫你。",
                        tone = Tone.WARNING,
                        actionLabel = "去填写",
                        onAction = { onOpenSettings(SettingsSection.IDENTITY) }
                    )
                }
            }
            item { CourseCard(settings, suggestion, onUpdateSettings) }
            item { StatusCard(session, now) }
            item {
                Button(
                    onClick = requestStart,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = MaterialTheme.shapes.medium
                ) {
                    Icon(Icons.Rounded.Mic, null)
                    Spacer(Modifier.width(10.dp))
                    Text("开始听课", style = MaterialTheme.typography.titleMedium)
                }
            }
            item { SensitivityCard(settings, onUpdateSettings) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onTestAlert, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Notifications, null)
                        Spacer(Modifier.width(8.dp))
                        Text("测试提醒")
                    }
                    FilledTonalButton(onClick = { onOpenSettings(null) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Settings, null)
                        Spacer(Modifier.width(8.dp))
                        Text("详细设置")
                    }
                }
            }
        }
    }
}

/** In class the course is fixed, so it is one line instead of the editable card. */
@Composable
private fun LessonHeader(courseName: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "《${courseName.trim().ifEmpty { "未命名课程" }}》",
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            "本节按此课程归档",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CourseCard(
    settings: AppSettings,
    suggestion: ScheduledClass?,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit
) {
    var courseName by remember(settings.courseName) { mutableStateOf(settings.courseName) }
    SectionCard("本节课程") {
        OutlinedTextField(
            value = courseName,
            onValueChange = { value ->
                courseName = value.take(60)
                onUpdateSettings { it.copy(courseName = courseName) }
            },
            label = { Text("课程名称") },
            supportingText = { Text("用于按课程整理记录并导出整学期 Markdown") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (suggestion != null) {
            val scheduled = suggestion.slot
            if (scheduled.courseName != settings.courseName.trim()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "课程表：现在是《${scheduled.courseName}》${timeRange(scheduled)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { onUpdateSettings { it.copy(courseName = scheduled.courseName) } }) {
                        Text("改用")
                    }
                }
            } else {
                Text(
                    "与课程表一致 · ${timeRange(scheduled)}${scheduled.location.takeIf(String::isNotBlank)?.let { " · $it" }.orEmpty()}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SensitivityCard(settings: AppSettings, onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit) {
    SectionCard(title = "识别灵敏度", subtitle = sensitivityLabel(settings.sensitivity)) {
        Slider(
            value = settings.sensitivity.toFloat(),
            onValueChange = { value -> onUpdateSettings { it.copy(sensitivity = value.roundToInt().coerceIn(1, 5)) } },
            valueRange = 1f..5f,
            steps = 3
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("少误报", style = MaterialTheme.typography.labelMedium)
            Text("少漏报", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun LiveTranscriptCard(session: SessionState) {
    SectionCard("实时转写", session.recognizerMode) {
        if (session.transcript.isEmpty() && session.partialText.isBlank()) {
            val hint = when (session.phase) {
                SessionPhase.STOPPING -> "正在保存录音并识别最后一句…"
                SessionPhase.STARTING -> "正在准备离线模型，原始录音不会中断。"
                else -> if (session.inputLevel < 8) "当前环境较安静，请靠近手机说一句话测试。" else "已收到声音，正在等待完整语句…"
            }
            Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            SelectionContainer {
                Column {
                    session.transcript.takeLast(5).forEach { line ->
                        Text(line.text, modifier = Modifier.padding(vertical = 5.dp))
                    }
                }
            }
            AnimatedVisibility(session.partialText.isNotBlank()) {
                SelectionContainer {
                    Text(
                        session.partialText,
                        modifier = Modifier.padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            Text(
                "长按文字可选择并复制",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * The part of the service's status text that adds something to the big status title: segments that
 * only repeat "listening", "ready" or "recording" are dropped, and a leading copy of the title is cut.
 */
internal fun statusDetail(statusText: String, title: String): String? {
    val redundant = setOf("尚未开始", "正在听课", "离线转写已就绪", "原始录音已开启")
    return statusText.split(" · ")
        .map { it.trim().removePrefix("$title：").removePrefix("${title}:") }
        .filter { it.isNotEmpty() && it !in redundant }
        .joinToString(" · ")
        .ifEmpty { null }
}

@Composable
internal fun StatusCard(session: SessionState, now: Long) {
    val active = session.startedAt != null && session.phase != SessionPhase.STOPPED
    val tone = when (session.phase) {
        SessionPhase.LISTENING -> Tone.INFO
        SessionPhase.ERROR -> Tone.DANGER
        SessionPhase.STARTING, SessionPhase.STOPPING -> Tone.WARNING
        SessionPhase.STOPPED -> Tone.NEUTRAL
    }
    val (container, content) = toneColors(tone)
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        shape = MaterialTheme.shapes.large
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                when (session.phase) {
                    SessionPhase.STOPPED -> Icons.Rounded.Mic
                    SessionPhase.ERROR -> Icons.Rounded.Warning
                    else -> Icons.Rounded.GraphicEq
                },
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = content
            )
            Spacer(Modifier.height(Spacing.sm))
            val title = when (session.phase) {
                SessionPhase.STOPPED -> "准备好了"
                SessionPhase.STARTING -> "正在启动"
                SessionPhase.LISTENING -> "正在听课"
                SessionPhase.ERROR -> "部分功能需要恢复"
                SessionPhase.STOPPING -> "正在收尾"
            }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            val detail = statusDetail(session.statusText, title)
            if (detail != null) {
                Spacer(Modifier.height(Spacing.xs))
                Text(detail, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
            if (active) {
                Spacer(Modifier.height(Spacing.md))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    val elapsed = formatDuration(now - requireNotNull(session.startedAt))
                    StatusBadge(elapsed, Icons.Rounded.Timer, Tone.NEUTRAL, description = "已听课 $elapsed")
                    StatusBadge(formatBytes(session.recordingBytes), Icons.Rounded.Save, Tone.NEUTRAL, description = "录音大小 ${formatBytes(session.recordingBytes)}")
                    StatusBadge("音量 ${session.inputLevel}%", Icons.Rounded.Mic, Tone.NEUTRAL, description = "麦克风音量 ${session.inputLevel}%")
                    if (session.appliedInputGainDb > 0.1) {
                        StatusBadge(
                            "增强 +${session.appliedInputGainDb.roundToInt()} dB",
                            Icons.Rounded.AutoAwesome,
                            Tone.NEUTRAL,
                            description = "远场增强 ${session.appliedInputGainDb.roundToInt()} 分贝，送入识别的音量 ${session.enhancedInputLevel}%"
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun InterruptedSessionCard(session: InterruptedSession, onDismiss: () -> Unit) {
    val course = session.courseName.ifBlank { "未命名课程" }
    val started = if (session.startedAt > 0L) formatDate(session.startedAt) else "上次"
    val body = buildString {
        append("$started 开始的《$course》没有正常结束，可能是系统清理了后台或手机重启。")
        if (session.recoveredRecordingName != null) {
            append("已恢复约 ${formatDuration(session.recoveredDurationMs)} 的原始录音，")
        } else {
            append("没有找到可恢复的录音，")
        }
        append("中断前的课堂文字都在记录页。课醒不会自动重新开始听课。")
    }
    NoticeCard(
        icon = Icons.Rounded.Warning,
        title = "上节课意外中断",
        body = body,
        tone = Tone.WARNING,
        actionLabel = "知道了",
        onAction = onDismiss
    )
}

/** Position of the alert card in the in-class layout: after the lesson line and the status card. */
private const val ALERT_CARD_INDEX = 2
