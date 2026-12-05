package com.classcue.kexing.engine

import android.content.Context
import android.os.VibrationEffect
import android.os.VibratorManager

/** The app-controlled vibration patterns used for classroom alerts. */
object AlertVibration {
    fun vibrate(context: Context, risk: RiskLevel, strength: Int) {
        val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        val level = strength.coerceIn(1, 5)
        val durationScale = 0.72 + level * 0.12
        val base = when (risk) {
            RiskLevel.HIGH -> longArrayOf(0, 360, 150, 520, 150, 360)
            RiskLevel.MEDIUM -> longArrayOf(0, 290, 170, 420)
            RiskLevel.LOW -> longArrayOf(0, 240, 150, 240)
        }
        val timings = LongArray(base.size) { index ->
            if (index == 0) 0L else (base[index] * durationScale).toLong()
        }
        if (vibrator.hasAmplitudeControl()) {
            val amplitude = (35 + level * 44).coerceAtMost(255)
            val amplitudes = IntArray(timings.size) { index -> if (index % 2 == 1) amplitude else 0 }
            vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
        } else {
            vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
        }
    }
}
