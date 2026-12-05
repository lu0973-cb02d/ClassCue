@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.classcue.kexing.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import com.classcue.kexing.model.CueFeedback
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material3.FilterChip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.classcue.kexing.model.HistoryEvent
import com.classcue.kexing.model.LessonArchive
import com.classcue.kexing.model.LessonSummary
import com.classcue.kexing.model.PlaybackPosition
import com.classcue.kexing.model.RecordingInfo
import com.classcue.kexing.model.TranscriptRecord
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed interface TimelineItem {
    val createdAt: Long
    val key: String

    data class Line(val record: TranscriptRecord) : TimelineItem {
        override val createdAt get() = record.createdAt
        override val key get() = "t${record.id}"
    }

    data class Alert(val event: HistoryEvent) : TimelineItem {
        override val createdAt get() = event.createdAt
        override val key get() = "e${event.id}"
    }
}

/** One lesson as a timeline of transcript lines and alerts, with the recording beside it. */
@Composable
internal fun LessonDetailScreen(
    summary: LessonSummary,
    focusAt: Long?,
    recording: RecordingInfo?,
    loadLesson: suspend (LessonSummary) -> LessonArchive?,
    aiEnabled: Boolean,
    onBack: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onRetryEvent: (HistoryEvent) -> Unit,
    onEventFeedback: (HistoryEvent, CueFeedback) -> Unit = { _, _ -> },
    onMarkMissed: (TranscriptRecord, Boolean) -> Unit = { _, _ -> }
) {
    BackHandler(onBack = onBack)
    // The lesson is loaded once; marks made on this page are kept here so they show at once.
    val feedback = remember(summary) { mutableStateMapOf<Long, CueFeedback>() }
    val missed = remember(summary) { mutableStateMapOf<Long, Boolean>() }
    var markingMissed by rememberSaveable { mutableStateOf(false) }
    val load by produceState(LessonLoad(null, done = false), summary) {
        value = LessonLoad(loadLesson(summary), done = true)
    }
    val lesson = load.lesson
    val loaded = load.done
    val items = remember(lesson) {
        val archive = lesson ?: return@remember emptyList()
        (archive.transcripts.map { TimelineItem.Line(it) } + archive.events.map { TimelineItem.Alert(it) })
            .sortedWith(compareBy<TimelineItem> { it.createdAt }.thenBy { it is TimelineItem.Alert })
    }
    val player = rememberLessonPlayer(recording?.file)
    val recordingStart = recording?.startedAt ?: PlaybackPosition.recordingStartedAt(summary.recordingName)
    var alertsOnly by rememberSaveable { mutableStateOf(false) }
    val alertCount = remember(items) { items.count { it is TimelineItem.Alert } }
    val visible = remember(items, alertsOnly) { if (alertsOnly) items.filter { it is TimelineItem.Alert } else items }
    val listState = rememberLazyListState()
    LaunchedEffect(visible, focusAt) {
        if (focusAt != null && visible.isNotEmpty()) {
            val index = visible.indexOfFirst { it.createdAt >= focusAt }.takeIf { it >= 0 } ?: visible.lastIndex
            listState.scrollToItem(index + HEADER_ITEMS)
        }
    }

    fun play(item: TimelineItem) {
        val start = recordingStart ?: return
        val text = when (item) {
            is TimelineItem.Line -> item.record.text
            is TimelineItem.Alert -> item.event.transcript
        }
        // An alert raised on a finished sentence shares that sentence's timestamp, so it can use
        // the sentence's measured position too.
        val audioOffsetMs = when (item) {
            is TimelineItem.Line -> item.record.audioOffsetMs
            is TimelineItem.Alert -> lesson?.transcripts
                ?.firstOrNull { it.createdAt == item.createdAt && it.audioOffsetMs != null }
                ?.audioOffsetMs
        }
        player?.seekTo(PlaybackPosition.startMs(audioOffsetMs, item.createdAt, start, text, player.durationMs))
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回") }
            Column(Modifier.weight(1f)) {
                Text(
                    summary.courseName.ifBlank { "未命名课程" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "${formatDate(summary.startedAt)} · ${summary.transcriptCount} 条转写 · ${summary.eventCount} 条提醒",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (player != null) {
            PlayerBar(player)
        } else {
            Text(
                "这节课没有找到对应的录音文件，只能查看文字。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (alertCount > 0) {
                        FilterChip(
                            selected = alertsOnly,
                            onClick = { alertsOnly = !alertsOnly },
                            label = { Text("只看提醒 $alertCount") }
                        )
                    }
                    if (items.any { it is TimelineItem.Line }) {
                        Spacer(Modifier.width(Spacing.sm))
                        FilterChip(
                            selected = markingMissed,
                            onClick = { markingMissed = !markingMissed },
                            label = { Text("标记漏报") }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onExport) { Icon(Icons.Rounded.Save, contentDescription = "导出本节 Markdown") }
                    IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, contentDescription = "删除本节文字") }
                }
                if (markingMissed) {
                    Text(
                        "点一下句子，标记为“老师其实在叫我，但没有提醒”；再点一下取消。标记会用于改进提醒，可在设置里导出。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            item {
                if (!loaded) {
                    Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) {
                        CircularProgressIndicator()
                    }
                } else if (items.isEmpty()) {
                    EmptyCard("这节课没有文字记录", "可能已被删除，或录音时没有识别到完整语句。")
                } else if (player != null && recordingStart != null) {
                    val exact = items.any { it is TimelineItem.Line && it.record.audioOffsetMs != null }
                    Text(
                        if (exact) "点任意一句，从这句开始播放。"
                        else "点任意一句，从它附近开始播放（这节课录于 0.3.0 之前，位置按识别时间估算，可能提前几秒）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(visible, key = { it.key }) { item ->
                val offset = (item as? TimelineItem.Line)?.record?.audioOffsetMs
                    ?: recordingStart?.let { item.createdAt - it }
                when (item) {
                    is TimelineItem.Line -> {
                        val isMissed = missed[item.record.id] ?: item.record.missedCall
                        TimelineLine(
                            record = item.record,
                            offsetMs = offset,
                            highlighted = focusAt != null && item.createdAt == focusAt,
                            missed = isMissed,
                            onClick = {
                                if (markingMissed) {
                                    missed[item.record.id] = !isMissed
                                    onMarkMissed(item.record, !isMissed)
                                } else {
                                    play(item)
                                }
                            }
                        )
                    }
                    is TimelineItem.Alert -> Column(Modifier.clickable { play(item) }) {
                        val event = item.event.copy(feedback = feedback[item.event.id] ?: item.event.feedback)
                        EventCard(
                            event = event,
                            canRetry = aiEnabled,
                            onRetry = { onRetryEvent(item.event) },
                            onFeedback = { value ->
                                feedback[item.event.id] = value
                                onEventFeedback(item.event, value)
                            }
                        )
                    }
                }
            }
        }
    }
}

private const val HEADER_ITEMS = 2

private data class LessonLoad(val lesson: LessonArchive?, val done: Boolean)

@Composable
private fun PlayerBar(player: LessonPlayer) {
    var dragMs by remember { mutableStateOf<Float?>(null) }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        // Not secondaryContainer: that is the Slider's inactive track colour and would hide it.
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { player.skip(-10_000L) }) { Icon(Icons.Rounded.Replay10, "后退 10 秒") }
                FilledTonalIconButton(onClick = { player.toggle() }) {
                    Icon(if (player.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (player.isPlaying) "暂停" else "播放")
                }
                IconButton(onClick = { player.skip(10_000L) }) { Icon(Icons.Rounded.Forward10, "前进 10 秒") }
                TextButton(
                    onClick = { player.cycleSpeed() },
                    modifier = Modifier.semantics { contentDescription = "播放速度 ${speedLabel(player.speed)}，点按切换" }
                ) { Text(speedLabel(player.speed)) }
                Spacer(Modifier.weight(1f))
                Text(
                    "${formatDuration(dragMs?.toLong() ?: player.positionMs)} / ${formatDuration(player.durationMs)}",
                    style = MaterialTheme.typography.labelLarge
                )
            }
            if (player.durationMs > 0L) {
                Slider(
                    value = dragMs ?: player.positionMs.toFloat(),
                    // Seek once on release: seeking on every drag step made playback stutter.
                    onValueChange = { dragMs = it },
                    onValueChangeFinished = {
                        dragMs?.let { player.seekTo(it.toLong(), play = player.isPlaying) }
                        dragMs = null
                    },
                    valueRange = 0f..player.durationMs.toFloat()
                )
            }
            player.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun TimelineLine(
    record: TranscriptRecord,
    offsetMs: Long?,
    highlighted: Boolean,
    missed: Boolean,
    onClick: () -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.small,
        colors = CardDefaults.cardColors(
            // Plain lines read as one flowing transcript; only the playing line gets a background.
            containerColor = if (highlighted) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surface,
            contentColor = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurface
        ),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.width(64.dp)) {
                Text(clockTime(record.createdAt), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                if (offsetMs != null && offsetMs >= 0L) {
                    Text(formatDuration(offsetMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            SelectionContainer(Modifier.weight(1f)) {
                Text(record.text, style = MaterialTheme.typography.bodyLarge)
            }
            if (missed) {
                Spacer(Modifier.width(Spacing.sm))
                StatusBadge("漏报", tone = Tone.WARNING, description = "已标记为漏报")
            }
        }
    }
}

private fun clockTime(time: Long): String = SimpleDateFormat("HH:mm:ss", Locale.SIMPLIFIED_CHINESE).format(Date(time))

private fun speedLabel(speed: Float): String = if (speed == 1f) "1×" else "${speed}×"
