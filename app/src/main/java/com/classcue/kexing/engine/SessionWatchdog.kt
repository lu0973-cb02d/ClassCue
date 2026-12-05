package com.classcue.kexing.engine

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.classcue.kexing.ClassCueApplication
import com.classcue.kexing.MainActivity
import com.classcue.kexing.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tells the student promptly when a lesson was cut off by the system instead of only on the next
 * app start. While a lesson runs, an inexact alarm fires every few minutes. If the process was
 * killed in between, the alarm starts a new process, whose [ClassCueApplication.onCreate] finds the
 * lesson still marked active in [SessionRecovery] and records it as interrupted; this receiver
 * then posts a notification. After a reboot the boot receiver does the same.
 *
 * Inexact alarms need no special permission; in deep doze they may be delayed to about every
 * 10 minutes, which is still far better than finding out after class.
 */
object SessionWatchdog {
    private const val ACTION_CHECK = "com.classcue.kexing.SESSION_WATCHDOG"
    private const val INTERVAL_MS = 5L * 60L * 1_000L
    private const val NOTIFICATION_INTERRUPTED = 2300
    private const val PREFS = "session_watchdog"
    private const val KEY_NOTIFIED_STARTED_AT = "notified_started_at"

    /** True while this process is running a lesson. A new process always starts with false. */
    @Volatile var lessonRunning: Boolean = false

    fun start(context: Context) {
        lessonRunning = true
        schedule(context)
    }

    fun stop(context: Context) {
        lessonRunning = false
        context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent(context))
    }

    private fun schedule(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        alarms.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + INTERVAL_MS,
            pendingIntent(context)
        )
    }

    internal fun onAlarm(context: Context) {
        if (lessonRunning) {
            schedule(context)
            return
        }
        notifyIfInterrupted(context)
    }

    /** Posts one notification per interrupted lesson; safe to call repeatedly. */
    fun notifyIfInterrupted(context: Context) {
        val interrupted = SessionRecovery.interrupted.value ?: return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getLong(KEY_NOTIFIED_STARTED_AT, -1L) == interrupted.startedAt) return
        prefs.edit { putLong(KEY_NOTIFIED_STARTED_AT, interrupted.startedAt) }

        val started = if (interrupted.startedAt > 0L) {
            SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(interrupted.startedAt))
        } else ""
        val course = interrupted.courseName.ifBlank { "本节课" }
        val text = buildString {
            append("「$course」")
            if (started.isNotEmpty()) append("（$started 开始）")
            append("的听课被系统中断，现在没有在听课。")
            if (interrupted.recoveredRecordingName != null) append("中断前的录音已保存。")
            append("点此打开课醒重新开始。")
        }
        val open = PendingIntent.getActivity(
            context,
            NOTIFICATION_INTERRUPTED,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val vibration = ClassCueApplication.settingsStore.settings.value.phoneVibrationEnabled
        val notification = NotificationCompat.Builder(context, ClassCueApplication.alertChannelId(vibration))
            .setSmallIcon(R.drawable.ic_stat_alert)
            .setContentTitle("听课已中断")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setAutoCancel(true)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_INTERRUPTED, notification)
        }
        if (vibration) AlertVibration.vibrate(context, RiskLevel.HIGH, ClassCueApplication.settingsStore.settings.value.vibrationStrength)
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, SessionWatchdogReceiver::class.java).setAction(ACTION_CHECK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

class SessionWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SessionWatchdog.onAlarm(context)
    }
}
