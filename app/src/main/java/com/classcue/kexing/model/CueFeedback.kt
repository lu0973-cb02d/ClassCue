package com.classcue.kexing.model

/** The student's verdict on one alert, stored as its [code] in `events.feedback`. */
enum class CueFeedback(val code: Int) {
    NONE(0),
    USEFUL(1),
    FALSE_ALARM(2);

    companion object {
        fun fromCode(code: Int): CueFeedback = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/** Totals shown under "提醒准确度". */
data class FeedbackStats(val useful: Int = 0, val falseAlarms: Int = 0, val missed: Int = 0) {
    val isEmpty: Boolean get() = useful == 0 && falseAlarms == 0 && missed == 0
}
