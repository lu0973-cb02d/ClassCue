package com.classcue.kexing.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                issues.forEach { issue ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(issue.title, fontWeight = FontWeight.SemiBold)
                        Text(
                            issue.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = { onFix(issue.fix) }) { Text(issue.fixLabel) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = dontAskAgain, onCheckedChange = { dontAskAgain = it })
                    Text("以后不再提示这几项", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onStart(dontAskAgain) }) { Text("仍然开始") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
