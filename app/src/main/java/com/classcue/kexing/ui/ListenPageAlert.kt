package com.classcue.kexing.ui

import com.classcue.kexing.engine.CueClassifier
import com.classcue.kexing.model.HistoryEvent

/** For this long a guess does not take the place of the alert before it. */
private const val GUESS_WAITS_MS = 3 * 60_000L

/**
 * The alert that the listening page shows during a lesson. Usually the newest since [lessonStart], but one that only sounds like a roll call does
 * not push away a question or a call that came shortly before: the student may still be reading the answer,
 * and the guess has a notification of its own. Whoever taps that notification does want to see it, so
 * [tapped] is shown until a newer alert comes.
 */
internal fun alertOnListenPage(newestFirst: List<HistoryEvent>, lessonStart: Long?, tapped: Long? = null): HistoryEvent? {
    val lesson = newestFirst.takeWhile { lessonStart != null && it.createdAt >= lessonStart }
    val newest = lesson.firstOrNull() ?: return null
    val usual = if (newest.reason != CueClassifier.REASON_LIKELY_OPENING) newest else {
        lesson.firstOrNull { it.reason != CueClassifier.REASON_LIKELY_OPENING }
            ?.takeIf { newest.createdAt - it.createdAt < GUESS_WAITS_MS } ?: newest
    }
    return lesson.firstOrNull { it.id == tapped && it.id > usual.id } ?: usual
}
