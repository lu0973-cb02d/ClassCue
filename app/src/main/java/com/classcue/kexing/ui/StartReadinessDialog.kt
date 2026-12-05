package com.classcue.kexing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.classcue.kexing.engine.StartReadiness

/**
 * Shown before a lesson starts when something would make it run in a worse mode or keep alerts
 * from reaching the student. Starting is never blocked.
 */
@Composable
internal fun StartReadinessDialog(
    issues: List<StartReadiness.Issue>,
    onFix: (StartReadiness.Fix) -> Unit,
    onStart: (dontAskAgain: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var dontAskAgain by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("开始前建议先处理") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                issues.forEach { issue -> IssueRow(issue, onFix = { onFix(issue.fix) }) }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(value = dontAskAgain, role = Role.Checkbox, onValueChange = { dontAskAgain = it }),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = dontAskAgain, onCheckedChange = null)
                    Spacer(Modifier.width(Spacing.sm))
                    Text("以后不再提示这几项", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { Button(onClick = { onStart(dontAskAgain) }) { Text("仍然开始") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun IssueRow(issue: StartReadiness.Issue, onFix: () -> Unit) {
    val (container, content) = toneColors(Tone.WARNING)
    Surface(color = container, contentColor = content, shape = MaterialTheme.shapes.small) {
        Column(Modifier.fillMaxWidth().padding(start = Spacing.md, top = Spacing.md, end = Spacing.sm)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Rounded.Warning, null, Modifier.size(18.dp).padding(top = 2.dp))
                Spacer(Modifier.width(Spacing.sm))
                Column(Modifier.weight(1f)) {
                    Text(issue.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(issue.detail, style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick = onFix, modifier = Modifier.align(Alignment.End)) {
                Text(issue.fixLabel, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
