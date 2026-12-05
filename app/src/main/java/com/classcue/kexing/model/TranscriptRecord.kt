package com.classcue.kexing.model

data class TranscriptRecord(
    val id: Long = 0,
    val createdAt: Long,
    val text: String,
    val recordingName: String?,
    val courseName: String = "",
    /**
     * Where the sentence starts in the lesson recording, measured on the audio itself (samples
     * fed to the recognizer). Null for lines saved before database version 5 and when unknown.
     */
    val audioOffsetMs: Long? = null,
    /** The student marked this line as one that called them but raised no alert. */
    val missedCall: Boolean = false
)
