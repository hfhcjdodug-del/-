@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

/**
 * Plays the cuts of a timeline with a player that only ever holds ONE file. The player is not given the
 * list of pieces: with hundreds of them it ran out of memory and crashed inside its own playlist code.
 * Instead the whole file is open, and at the end of a piece we jump to where the next one begins.
 * Call everything on the main thread.
 */
class TimelinePlayer(val player: ExoPlayer) {
    private var pieces: List<Clip> = emptyList()
    private var starts = LongArray(1)
    private var fileOf: (Clip) -> File = { File(it.file) }
    private var index = 0
    private var loaded: Any? = null

    /** Wants to play; stays true while the next file is being opened. */
    val playing: Boolean get() = player.playWhenReady && pieces.isNotEmpty()

    val positionMs: Long
        get() {
            val piece = pieces.getOrNull(index) ?: return 0
            val inside = if (piece.kind == Kind.IMAGE) player.currentPosition else player.currentPosition - piece.startMs
            return starts[index] + inside.coerceIn(0, piece.durationMs)
        }

    /** New pieces (the [Project.playlist]); the moment [atMs] stays on screen. */
    fun set(playlist: List<Clip>, files: (Clip) -> File, atMs: Long) {
        pieces = playlist
        fileOf = files
        starts = LongArray(pieces.size + 1)
        pieces.forEachIndexed { i, c -> starts[i + 1] = starts[i] + c.durationMs }
        if (pieces.isEmpty()) {
            player.playWhenReady = false
            player.clearMediaItems()
            loaded = null
        } else {
            seek(atMs.coerceIn(0, maxOf(0, starts.last() - 1)))
        }
    }

    fun seek(ms: Long) {
        if (pieces.isEmpty()) return
        var low = 0
        var high = pieces.lastIndex
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (starts[middle] <= ms) low = middle else high = middle - 1
        }
        show(low, (ms - starts[low]).coerceIn(0, pieces[low].durationMs))
    }

    private fun show(i: Int, inside: Long) {
        index = i
        val piece = pieces[i]
        val file = fileOf(piece)
        val image = piece.kind == Kind.IMAGE
        val wanted: Any = if (image) file to piece.durationMs else file
        val position = if (image) inside else piece.startMs + inside
        if (wanted == loaded) {
            player.seekTo(position)
        } else {
            loaded = wanted
            val item = MediaItem.Builder().setUri(Uri.fromFile(file))
            if (image) item.setImageDurationMs(piece.durationMs)
            player.setMediaItem(item.build(), position)
            player.prepare()
        }
    }

    fun play() {
        if (pieces.isEmpty()) return
        if (positionMs >= starts.last() - END_MS) seek(0)
        player.play()
    }

    fun pause() = player.pause()

    /** Moves on when the current piece is over. Returns how soon to look again. */
    fun tick(): Long {
        val piece = pieces.getOrNull(index) ?: return IDLE_MS
        if (!player.playWhenReady) return IDLE_MS
        val inside = if (piece.kind == Kind.IMAGE) player.currentPosition else player.currentPosition - piece.startMs
        val left = piece.durationMs - inside
        val ended = player.playbackState == Player.STATE_ENDED
        if (left > 8 && !ended) return left.coerceIn(8, IDLE_MS)
        if (index < pieces.lastIndex) show(index + 1, 0) else {
            player.pause()
            if (!ended) player.seekTo(if (piece.kind == Kind.IMAGE) piece.durationMs else piece.endMs)
        }
        return IDLE_MS
    }

    private companion object {
        const val IDLE_MS = 33L
        const val END_MS = 40L
    }
}
