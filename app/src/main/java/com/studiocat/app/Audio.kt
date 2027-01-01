@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/** Scales 16 bit audio by [gain] of the time since the item started, used for volume and fades. */
class GainProcessor(private val gain: (Long) -> Float) : BaseAudioProcessor() {
    private var frames = 0L

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw UnhandledAudioFormatException(inputAudioFormat)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val output = replaceOutputBuffer(inputBuffer.remaining())
        val channels = inputAudioFormat.channelCount
        while (inputBuffer.remaining() >= 2 * channels) {
            val g = gain(frames * 1000 / inputAudioFormat.sampleRate)
            repeat(channels) {
                output.putShort((inputBuffer.short * g).toInt().coerceIn(-32768, 32767).toShort())
            }
            frames++
        }
        output.flip()
    }

    override fun onFlush() {
        frames = 0
    }

    override fun onReset() {
        frames = 0
    }
}

/** One silent-until-needed player per music track, kept in step with the timeline. */
@Composable
fun AudioPreview(tracks: List<AudioTrack>, fileOf: (AudioTrack) -> File, positionMs: Long, playing: Boolean) {
    val context = LocalContext.current
    val players = remember { HashMap<String, ExoPlayer>() }
    DisposableEffect(Unit) { onDispose { players.values.forEach { it.release() }; players.clear() } }
    SideEffect {
        val ids = tracks.map { it.id }.toSet()
        players.keys.filter { it !in ids }.forEach { players.remove(it)?.release() }
        tracks.forEach { track ->
            val player = players.getOrPut(track.id) {
                ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(fileOf(track))))
                    prepare()
                }
            }
            val t = positionMs - track.startMs
            if (playing && t >= 0 && t < track.durationMs) {
                val target = track.fromMs + t
                if (!player.playWhenReady || abs(player.currentPosition - target) > 300) player.seekTo(target)
                player.volume = track.gainAt(t)
                player.playWhenReady = true
            } else {
                player.playWhenReady = false
            }
        }
    }
}

@Composable
fun AudioPanel(
    project: Project,
    selectedId: String?,
    positionMs: Long,
    busy: Boolean,
    onChange: (Project) -> Unit,
) {
    val track = project.audios.firstOrNull { it.id == selectedId } ?: return
    fun set(t: AudioTrack) = onChange(project.replace(t))

    Text("🎵 ${track.name}", maxLines = 1)
    Text(
        "من " + ltr("${time(track.startMs)} – ${time(track.startMs + track.durationMs)}") + " · اسحب شريطها لتحريكها",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { set(track.copy(startMs = positionMs)) }, enabled = !busy) { Text("ابدأ هنا") }
        TextButton(
            onClick = { set(track.copy(toMs = track.fromMs + positionMs - track.startMs)) },
            enabled = !busy && positionMs - track.startMs in MIN_CLIP_MS..track.sourceMs - track.fromMs,
        ) { Text("انهِ هنا") }
        TextButton(
            onClick = { onChange(project.copy(audios = project.audios.filter { it.id != track.id })) },
            enabled = !busy,
        ) { Text("حذف الموسيقى") }
    }
    var range by remember(track) { mutableStateOf(track.fromMs.toFloat()..track.toMs.toFloat()) }
    Text("قص الأغنية: " + ltr("${time(range.start.toLong())} – ${time(range.endInclusive.toLong())}"), style = MaterialTheme.typography.bodySmall)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        RangeSlider(
            value = range,
            onValueChange = { range = it },
            valueRange = 0f..track.sourceMs.toFloat(),
            onValueChangeFinished = { set(track.trim(range.start.toLong(), range.endInclusive.toLong())) },
            enabled = !busy,
        )
    }

    @Composable
    fun control(label: String, value: Float, max: Float, tag: String, apply: (Float) -> Unit) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Slider(value = value, onValueChange = apply, valueRange = 0f..max, enabled = !busy, modifier = Modifier.testTag(tag))
    }
    control("صوت الموسيقى ${(track.volume * 100).toInt()}%", track.volume, 1f, "volume") { set(track.copy(volume = it)) }
    control("صوت الفيديو ${(project.videoVolume * 100).toInt()}%", project.videoVolume, 1f, "videoVolume") {
        onChange(project.copy(videoVolume = it))
    }
    control("تلاشي البداية " + ltr("%.1f".format(java.util.Locale.US, track.fadeInMs / 1000f)) + " ث", track.fadeInMs / 1000f, 5f, "fadeIn") {
        set(track.copy(fadeInMs = (it * 1000).toLong()))
    }
    control("تلاشي النهاية " + ltr("%.1f".format(java.util.Locale.US, track.fadeOutMs / 1000f)) + " ث", track.fadeOutMs / 1000f, 5f, "fadeOut") {
        set(track.copy(fadeOutMs = (it * 1000).toLong()))
    }
}
