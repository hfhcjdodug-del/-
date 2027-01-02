@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

/**
 * Plays the cuts of a timeline with players that only ever hold ONE file each. A player is not given the
 * list of pieces: with hundreds of them it ran out of memory and crashed inside its own playlist code.
 * While one player shows a piece, the other one opens the next piece and waits on its first frame, and
 * at the cut they change places. Opening or seeking at the cut itself showed a black screen.
 * Call everything on the main thread.
 */
class TimelinePlayer(first: ExoPlayer, second: ExoPlayer) {
    val players = listOf(first, second)
    /** Which of [players] is on screen. Compose redraws the preview when it changes. */
    var active by mutableIntStateOf(0)
        private set
    val player: ExoPlayer get() = players[active]
    private val spare: ExoPlayer get() = players[1 - active]

    private var pieces: List<Clip> = emptyList()
    private var starts = LongArray(1)
    private var fileOf: (Clip) -> File = { File(it.file) }
    private var index = 0
    private val loaded = arrayOfNulls<Any>(2)
    /** The piece the spare player is waiting on, or -1. */
    private var ready = -1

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
        ready = -1
        starts = LongArray(pieces.size + 1)
        pieces.forEachIndexed { i, c -> starts[i + 1] = starts[i] + c.durationMs }
        if (pieces.isEmpty()) {
            players.forEach { it.playWhenReady = false; it.clearMediaItems() }
            loaded.fill(null)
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
        open(active, pieces[i], inside)
    }

    /** Puts [piece] into player [n]; a file that is already open there is only sought. */
    private fun open(n: Int, piece: Clip, inside: Long) {
        val file = fileOf(piece)
        val image = piece.kind == Kind.IMAGE
        val wanted: Any = if (image) file to piece.durationMs else file
        val position = if (image) inside else piece.startMs + inside
        val target = players[n]
        if (wanted == loaded[n]) {
            target.seekTo(position)
        } else {
            loaded[n] = wanted
            val item = MediaItem.Builder().setUri(Uri.fromFile(file))
            if (image) item.setImageDurationMs(piece.durationMs)
            target.setMediaItem(item.build(), position)
            target.prepare()
        }
    }

    /** Goes on to the next piece, on the spare player if it already has it. */
    private fun advance() {
        val next = index + 1
        if (ready != next || spare.playbackState != Player.STATE_READY) {
            show(next, 0)
            return
        }
        val old = player
        spare.playWhenReady = true
        old.playWhenReady = false
        active = 1 - active
        index = next
        ready = -1
    }

    fun play() {
        if (pieces.isEmpty()) return
        if (positionMs >= starts.last() - END_MS) seek(0)
        player.play()
    }

    fun pause() = players.forEach { it.pause() }

    /** Moves on when the current piece is over. Returns how soon to look again. */
    fun tick(): Long {
        val piece = pieces.getOrNull(index) ?: return IDLE_MS
        if (!player.playWhenReady) return IDLE_MS
        val inside = if (piece.kind == Kind.IMAGE) player.currentPosition else player.currentPosition - piece.startMs
        val left = piece.durationMs - inside
        val ended = player.playbackState == Player.STATE_ENDED
        if (left > 8 && !ended) {
            // Not in the first moments after a change, while the spare may still be on screen.
            if (inside > PREPARE_AFTER_MS && index < pieces.lastIndex && ready != index + 1) {
                ready = index + 1
                spare.playWhenReady = false
                open(1 - active, pieces[ready], 0)
            }
            return left.coerceIn(8, IDLE_MS)
        }
        if (index < pieces.lastIndex) advance() else {
            player.pause()
            if (!ended) player.seekTo(if (piece.kind == Kind.IMAGE) piece.durationMs else piece.endMs)
        }
        return IDLE_MS
    }

    private companion object {
        const val IDLE_MS = 33L
        const val END_MS = 40L
        const val PREPARE_AFTER_MS = 100L
    }
}
