package com.classcue.kexing.engine

/** What an alert says at a glance, the same in the notification, in the app and on the watch. */
object CueTitles {
    /** [reason] tells a roll call that has only started from one that reached the student. */
    fun of(type: CueType, reason: String): String = when (type) {
        CueType.ROLL_CALL -> when {
            // Judged by its wording alone, so it does not sound certain.
            reason == CueClassifier.REASON_LIKELY_OPENING -> "可能正在点名"
            reason.startsWith(CueClassifier.REASON_ROLL_CALL_OPENING) -> "老师开始点名了"
            "姓名" in reason || "称呼" in reason -> "老师可能叫到你了"
            else -> "可能正在点名"
        }
        CueType.DIRECT_QUESTION -> "老师可能在问你"
        CueType.GENERAL_QUESTION -> "老师提出了问题"
        CueType.NONE -> "课堂记录"
    }
}
