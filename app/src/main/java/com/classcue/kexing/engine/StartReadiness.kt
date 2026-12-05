package com.classcue.kexing.engine

import com.classcue.kexing.model.TranscriptionModelSize

/**
 * Things worth fixing before a lesson starts, because otherwise the lesson silently runs in a
 * worse mode or alerts may never reach the student. None of them blocks starting.
 */
object StartReadiness {
    enum class Fix { DOWNLOAD_MODEL, BATTERY_SETTINGS, DND_SETTINGS, NOTIFICATION_SETTINGS }

    data class Issue(val title: String, val detail: String, val fix: Fix, val fixLabel: String)

    data class Inputs(
        val modelSize: TranscriptionModelSize,
        val mediumModelReady: Boolean,
        val largeModelReady: Boolean,
        val ignoringBatteryOptimizations: Boolean,
        /** Do Not Disturb is on and the alert channel is not allowed to bypass it. */
        val doNotDisturbBlocksAlerts: Boolean,
        val alertBannersEnabled: Boolean
    )

    fun issues(inputs: Inputs): List<Issue> = buildList {
        val missingModel = when (inputs.modelSize) {
            TranscriptionModelSize.SMALL -> null
            TranscriptionModelSize.MEDIUM -> if (inputs.mediumModelReady) null else "中档"
            TranscriptionModelSize.LARGE -> when {
                !inputs.mediumModelReady && !inputs.largeModelReady -> "中档和大档"
                !inputs.mediumModelReady -> "中档"
                !inputs.largeModelReady -> "大档"
                else -> null
            }
        }
        if (missingModel != null) {
            add(
                Issue(
                    title = "${missingModel}识别模型还没下载",
                    detail = "本节课会自动改用内置小档，识别准确率较低。",
                    fix = Fix.DOWNLOAD_MODEL,
                    fixLabel = "去下载"
                )
            )
        }
        if (!inputs.alertBannersEnabled) {
            add(
                Issue(
                    title = "课堂提醒横幅已关闭",
                    detail = "被点名时不会弹出横幅，只能靠震动。",
                    fix = Fix.NOTIFICATION_SETTINGS,
                    fixLabel = "去开启"
                )
            )
        }
        if (inputs.doNotDisturbBlocksAlerts) {
            add(
                Issue(
                    title = "勿扰模式已开启",
                    detail = "提醒横幅和震动可能被系统拦截。可在勿扰设置里允许课醒。",
                    fix = Fix.DND_SETTINGS,
                    fixLabel = "去设置"
                )
            )
        }
        if (!inputs.ignoringBatteryOptimizations) {
            add(
                Issue(
                    title = "课醒仍受电池优化限制",
                    detail = "部分手机会在锁屏一段时间后结束听课。",
                    fix = Fix.BATTERY_SETTINGS,
                    fixLabel = "去设置"
                )
            )
        }
    }
}
