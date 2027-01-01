@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File

fun mediaItem(file: File, clip: Clip): MediaItem {
    val b = MediaItem.Builder().setUri(Uri.fromFile(file))
    if (clip.kind == Kind.IMAGE) {
        b.setImageDurationMs(clip.durationMs)
    } else {
        b.setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(clip.startMs)
                .setEndPositionMs(clip.endMs)
                .build(),
        )
    }
    return b.build()
}

fun composition(
    project: Project,
    fileOf: (Clip) -> File,
    width: Int,
    height: Int,
    audioFileOf: (AudioTrack) -> File = { error("no audio files") },
    // Last, so that callers can pass it as a trailing lambda.
    layerFileOf: (Layer) -> File = { error("no layer files") },
): Composition {
    val frame = Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT)
    val items = project.playlist.map { clip ->
        val b = EditedMediaItem.Builder(mediaItem(fileOf(clip), clip))
        val volume = project.videoVolume
        val audio = if (volume < 0.999f) listOf(GainProcessor { volume }) else emptyList()
        b.setEffects(Effects(audio, listOf(frame)))
        if (clip.kind == Kind.IMAGE) b.setDurationUs(clip.durationMs * 1000).setFrameRate(30)
        b.build()
    }
    val sequence = EditedMediaItemSequence.Builder(items).build()
    // Images and muted videos have no audio track, so force one to keep mixed timelines valid.
    // Each song is its own audio sequence: silence up to its start, then the chosen part.
    val total = project.durationMs
    val songs = project.audios.mapNotNull { track ->
        // Never longer than the picture, or the export would grow past the video.
        val length = minOf(track.durationMs, total - track.startMs)
        if (length < MIN_CLIP_MS) return@mapNotNull null
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(track.fromMs).setEndPositionMs(track.fromMs + length).build()
        val item = EditedMediaItem.Builder(
            MediaItem.Builder().setUri(Uri.fromFile(audioFileOf(track))).setClippingConfiguration(clipping).build(),
        )
            .setRemoveVideo(true)
            .setEffects(Effects(listOf(GainProcessor { track.gainAt(it, length) }), emptyList()))
            .build()
        val song = EditedMediaItemSequence.Builder()
        // Required for a sequence that opens with a gap.
        song.experimentalSetForceAudioTrack(true)
        if (track.startMs > 0) song.addGap(track.startMs * 1000)
        song.addItem(item).build()
    }
    val builder = Composition.Builder(listOf(sequence) + songs).experimentalSetForceAudioTrack(true)
    // Composition level effects see timeline timestamps, which is what layers are placed by.
    val styled = project.clips.any {
        it.zoom != 1f || it.filter != ClipFilter.NONE || it.effect != ClipEffect.NONE || it.entrance != Entrance.NONE
    }
    if (project.layers.isNotEmpty() || styled) {
        val overlay = LayersEffect(project, layerFileOf)
        builder.setEffects(Effects(emptyList(), listOf(overlay)))
    }
    return builder.build()
}

/** Must be called on the main thread. */
fun export(
    context: Context,
    composition: Composition,
    out: File,
    bitrate: Int? = null,
    onSize: (Int, Int) -> Unit = { _, _ -> },
    onDone: (ExportException?) -> Unit,
): Transformer {
    val builder = Transformer.Builder(context)
    if (bitrate != null) {
        // The fallback stays on, so a phone that cannot encode the size gets the nearest one it can.
        builder.setEncoderFactory(
            DefaultEncoderFactory.Builder(context)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                .build(),
        )
    }
    val transformer = builder
        .setVideoMimeType(MimeTypes.VIDEO_H264)
        .setAudioMimeType(MimeTypes.AUDIO_AAC)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                onSize(exportResult.width, exportResult.height)
                onDone(null)
            }
            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) =
                onDone(exportException)
        })
        .build()
    transformer.start(composition, out.path)
    return transformer
}

/** Publishes the finished MP4 to the gallery (Movies/StudioCat). Returns a user-facing location. */
fun saveToGallery(context: Context, file: File): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        val dest = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), file.name)
        file.copyTo(dest, overwrite = true)
        return dest.path
    }
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/StudioCat")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
    try {
        resolver.openOutputStream(uri)!!.use { o -> file.inputStream().use { it.copyTo(o) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
    return "Movies/StudioCat/${file.name}"
}
