package com.classcue.kexing.ui

import android.media.MediaPlayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import java.io.File

/** Minimal in-app player for one lesson recording, so a tapped transcript line can be heard. */
@Stable
internal class LessonPlayer(private val file: File) {
    private var player: MediaPlayer? = null

    var isPlaying by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var speed by mutableFloatStateOf(1f)
        private set

    private fun ensurePrepared(): MediaPlayer? {
        player?.let { return it }
        return runCatching {
            MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                setOnCompletionListener { this@LessonPlayer.isPlaying = false }
            }
        }.onSuccess {
            player = it
            durationMs = it.duration.toLong().coerceAtLeast(0L)
            error = null
        }.onFailure {
            error = "无法播放这段录音：${it.message ?: it.javaClass.simpleName}"
        }.getOrNull()
    }

    fun toggle() {
        val p = ensurePrepared() ?: return
        if (p.isPlaying) {
            p.pause()
            isPlaying = false
        } else {
            start(p)
        }
    }

    /** Steps through 1×, 1.25×, 1.5×, 2× and back. */
    fun cycleSpeed() {
        speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]
        // Setting a speed on a paused MediaPlayer starts it, so only apply it while playing.
        player?.takeIf { isPlaying }?.let(::applySpeed)
    }

    private fun start(p: MediaPlayer) {
        p.start()
        isPlaying = true
        if (speed != 1f) applySpeed(p)
    }

    private fun applySpeed(p: MediaPlayer) {
        runCatching { p.playbackParams = p.playbackParams.setSpeed(speed) }
    }

    fun seekTo(ms: Long, play: Boolean = true) {
        val p = ensurePrepared() ?: return
        val target = ms.coerceIn(0L, (durationMs - 1L).coerceAtLeast(0L))
        p.seekTo(target, MediaPlayer.SEEK_CLOSEST)
        positionMs = target
        if (play && !p.isPlaying) start(p)
    }

    fun skip(deltaMs: Long) = seekTo(positionMs + deltaMs, play = isPlaying)

    internal fun poll() {
        player?.let { p -> positionMs = p.currentPosition.toLong() }
    }

    fun release() {
        runCatching { player?.release() }
        player = null
        isPlaying = false
    }

    /** Loads the duration up front so the slider and seek clamps are right before playback. */
    internal fun prepareMetadata() {
        ensurePrepared()
    }

    private companion object {
        val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)
    }
}

@Composable
internal fun rememberLessonPlayer(file: File?): LessonPlayer? {
    val player = remember(file?.absolutePath) { file?.let(::LessonPlayer) }
    DisposableEffect(player) {
        player?.prepareMetadata()
        onDispose { player?.release() }
    }
    LaunchedEffect(player, player?.isPlaying) {
        while (player != null && player.isPlaying) {
            player.poll()
            delay(250)
        }
    }
    return player
}
