package com.classcue.kexing.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.classcue.kexing.BuildConfig
import com.classcue.kexing.engine.UpdateChecker
import kotlinx.coroutines.launch

/** The installed version, and a look for a newer one that only happens when it is tapped. */
@Composable
internal fun AboutCard(check: suspend (String) -> UpdateChecker.Result = UpdateChecker::check) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<UpdateChecker.Result?>(null) }
    SectionCard("关于") {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                enabled = !checking,
                onClick = {
                    checking = true
                    scope.launch {
                        result = check(BuildConfig.VERSION_NAME)
                        checking = false
                    }
                }
            ) { Text(if (checking) "正在查询…" else "检查更新") }
        }
        result?.takeIf { !checking }?.let { found ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (found) {
                        is UpdateChecker.Result.Newer -> "有新版本 ${found.version}"
                        UpdateChecker.Result.UpToDate -> "已是最新版本"
                        is UpdateChecker.Result.Failed -> "没查到：${found.reason}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = when (found) {
                        is UpdateChecker.Result.Newer -> MaterialTheme.colorScheme.primary
                        is UpdateChecker.Result.Failed -> MaterialTheme.colorScheme.error
                        UpdateChecker.Result.UpToDate -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f)
                )
                if (found != UpdateChecker.Result.UpToDate) {
                    TextButton(onClick = { openDownloadPage(context) }) { Text("打开下载页") }
                }
            }
        }
        Text(
            "检查更新只在你点按钮时进行：向 GitHub 查询最新版本号，不上传任何内容。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun openDownloadPage(context: Context) {
    // Without a browser there is nothing to open; the version number is on screen anyway.
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, UpdateChecker.DOWNLOAD_PAGE.toUri())) }
}
