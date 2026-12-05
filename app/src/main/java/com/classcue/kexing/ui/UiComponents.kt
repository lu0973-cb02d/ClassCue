@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.classcue.kexing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.classcue.kexing.engine.AudioInputStrategy
import com.classcue.kexing.engine.CueType
import com.classcue.kexing.engine.RiskLevel
import com.classcue.kexing.model.DetectionMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A titled group of related content on a screen. */
@Composable
internal fun SectionCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface
        )
    ) {
        Column(Modifier.fillMaxWidth().padding(Spacing.lg)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(Spacing.md))
            content()
        }
    }
}

/** A switch with its label; the whole row is one touch target and one TalkBack item. */
@Composable
internal fun SettingSwitchRow(title: String, subtitle: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(MaterialTheme.shapes.small)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChecked)
            .padding(vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(Spacing.md))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** A permission or system state; when it is missing and [onFix] is given, a fix button is shown. */
@Composable
internal fun PermissionRow(
    label: String,
    granted: Boolean,
    onFix: (() -> Unit)? = null,
    fixLabel: String = "去开启",
    grantedLabel: String = "已允许",
    missingLabel: String = "未允许"
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
            contentDescription = null,
            tint = if (granted) ClassCueColors.extra.success else MaterialTheme.colorScheme.error
        )
        Spacer(Modifier.width(Spacing.md))
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (!granted && onFix != null) {
            TextButton(onClick = onFix) { Text(fixLabel) }
        } else {
            Text(
                if (granted) grantedLabel else missingLabel,
                style = MaterialTheme.typography.labelLarge,
                color = if (granted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
internal fun InfoRow(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(Spacing.md))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** How strongly a card asks for attention. */
internal enum class Tone { NEUTRAL, INFO, WARNING, DANGER, SUCCESS }

/** Container and content colours for a [Tone]; always a readable pair. */
@Composable
internal fun toneColors(tone: Tone): Pair<Color, Color> = when (tone) {
    Tone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainer to MaterialTheme.colorScheme.onSurface
    Tone.INFO -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    Tone.WARNING -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    Tone.DANGER -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    Tone.SUCCESS -> ClassCueColors.extra.successContainer to ClassCueColors.extra.onSuccessContainer
}

/** A short message with an icon; [action] adds a button at the end (e.g. "去设置"). */
@Composable
internal fun NoticeCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    tone: Tone = Tone.NEUTRAL,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null
) {
    val (container, content) = toneColors(tone)
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        shape = MaterialTheme.shapes.medium
    ) {
        Column(Modifier.fillMaxWidth().padding(Spacing.lg)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(icon, null, tint = content)
                Spacer(Modifier.width(Spacing.md))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(2.dp))
                    Text(body, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (actionLabel != null && onAction != null) {
                Row(Modifier.fillMaxWidth().padding(top = Spacing.sm), horizontalArrangement = Arrangement.End) {
                    if (secondaryLabel != null && onSecondary != null) {
                        TextButton(
                            onClick = onSecondary,
                            colors = ButtonDefaults.textButtonColors(contentColor = content)
                        ) { Text(secondaryLabel) }
                        Spacer(Modifier.width(Spacing.xs))
                    }
                    FilledTonalButton(
                        onClick = onAction,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = content.copy(alpha = 0.12f),
                            contentColor = content
                        )
                    ) { Text(actionLabel) }
                }
            }
        }
    }
}

@Composable
internal fun InfoCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, warning: Boolean = false) {
    NoticeCard(icon = icon, title = title, body = body, tone = if (warning) Tone.DANGER else Tone.NEUTRAL)
}

@Composable
internal fun EmptyCard(title: String, body: String) {
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.History, null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(Spacing.md))
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * A small read-only label. Unlike AssistChip it is not a button, so it neither looks tappable
 * nor swallows the click of the card it sits on.
 */
@Composable
internal fun StatusBadge(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    tone: Tone = Tone.NEUTRAL,
    description: String? = null
) {
    val (container, content) = toneColors(tone)
    Surface(
        color = container,
        contentColor = content,
        shape = MaterialTheme.shapes.extraSmall,
        modifier = if (description != null) Modifier.semantics(mergeDescendants = true) { contentDescription = description } else Modifier
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text(text, style = BadgeTextStyle)
        }
    }
}

@Composable
internal fun RiskLabel(risk: RiskLevel) {
    val (text, tone) = when (risk) {
        RiskLevel.HIGH -> "高优先级" to Tone.DANGER
        RiskLevel.MEDIUM -> "中优先级" to Tone.WARNING
        RiskLevel.LOW -> "一般" to Tone.NEUTRAL
    }
    StatusBadge(text, tone = tone)
}

@Composable
internal fun riskContainer(risk: RiskLevel): Color = toneColors(riskTone(risk)).first

internal fun riskTone(risk: RiskLevel): Tone = when (risk) {
    RiskLevel.HIGH -> Tone.DANGER
    RiskLevel.MEDIUM -> Tone.WARNING
    RiskLevel.LOW -> Tone.INFO
}

internal fun cueTitle(type: CueType): String = when (type) {
    CueType.ROLL_CALL -> "可能正在点名"
    CueType.DIRECT_QUESTION -> "老师可能在问你"
    CueType.GENERAL_QUESTION -> "老师提出了问题"
    CueType.NONE -> "课堂记录"
}

internal fun detectionModeLabel(mode: DetectionMode): String = when (mode) {
    DetectionMode.ALL -> "点名、问我、老师面向学生的提问"
    DetectionMode.NAMED_ONLY -> "只提醒点名和明确问我"
    DetectionMode.ROLL_CALL_ONLY -> "只提醒点名"
}

internal fun sensitivityLabel(value: Int): String = when (value) {
    1 -> "最稳健，误报最少"
    2 -> "偏稳健"
    3 -> "平衡（推荐）"
    4 -> "偏灵敏"
    else -> "最灵敏：讲课中的设问也会提醒，误报较多"
}

internal fun audioInputStrategyLabel(strategy: AudioInputStrategy): String = when (strategy) {
    AudioInputStrategy.AUTO -> "自动"
    AudioInputStrategy.BUILT_IN -> "手机内置"
    AudioInputStrategy.EXTERNAL -> "外置优先"
}

internal fun splitTerms(value: String): List<String> = value
    .split(',', '，', ';', '；', '\n')
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .distinctBy { it.lowercase() }
    .take(100)

internal fun formatDuration(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / 1000L)
    val hours = total / 3600
    val minutes = total % 3600 / 60
    val seconds = total % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%02d:%02d".format(minutes, seconds)
}

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}

internal fun formatDate(time: Long): String = SimpleDateFormat("MM月dd日 HH:mm", Locale.SIMPLIFIED_CHINESE).format(Date(time))
