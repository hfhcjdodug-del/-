package com.studiocat.app

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Longer side of the pictures the tracker looks at. */
private const val TRACK_SIDE = 640

/** Where the point ([u], [v]) of a video lands on the canvas, [t] milliseconds into the clip. All in 0..1. */
fun Clip.videoToCanvas(t: Long, u: Float, v: Float, videoW: Int, videoH: Int, ratio: Ratio): Pair<Float, Float> {
    val cw = ratio.width.toFloat()
    val ch = ratio.height.toFloat()
    val fit = minOf(cw / videoW, ch / videoH)
    val pose = lookAt(t).pose
    val x = (u - 0.5f) * videoW * fit * pose.scale
    val y = (v - 0.5f) * videoH * fit * pose.scale
    val a = Math.toRadians(pose.rotation.toDouble()).toFloat()
    return (0.5f + pose.dx + (x * cos(a) - y * sin(a)) / cw) to (0.5f + pose.dy + (x * sin(a) + y * cos(a)) / ch)
}

/** The opposite of [videoToCanvas]. */
fun Clip.canvasToVideo(t: Long, px: Float, py: Float, videoW: Int, videoH: Int, ratio: Ratio): Pair<Float, Float> {
    val cw = ratio.width.toFloat()
    val ch = ratio.height.toFloat()
    val fit = minOf(cw / videoW, ch / videoH)
    val pose = lookAt(t).pose
    val x = (px - 0.5f - pose.dx) * cw
    val y = (py - 0.5f - pose.dy) * ch
    val a = Math.toRadians(pose.rotation.toDouble()).toFloat()
    return (0.5f + (x * cos(a) + y * sin(a)) / pose.scale / (videoW * fit)) to
        (0.5f + (-x * sin(a) + y * cos(a)) / pose.scale / (videoH * fit))
}

/** The stretch of one shot that can be followed from [atMs]: where it ends on the timeline. */
fun Project.shotEnd(atMs: Long): Long {
    val first = indexAt(atMs)
    if (first < 0) return atMs
    var last = first
    // Pieces that continue each other in the same file are still one shot.
    while (last < clips.lastIndex && clips[last + 1].file == clips[last].file && clips[last + 1].startMs == clips[last].endMs) last++
    return offsetOf(last + 1)
}

class FollowResult(val layer: Layer, /** Where the player was lost, or null if followed to the end. */ val lostAtMs: Long?)

/**
 * Follows the person touched at [points] (canvas fractions) from [fromMs] and makes the layer move with
 * them. [onProgress] gets 0..100; it may throw to stop. Runs for a while: not for the main thread.
 */
fun follow(
    project: Project, layerId: String, file: (Clip) -> File, points: List<Pair<Float, Float>>,
    fromMs: Long, onProgress: (Int) -> Unit,
): FollowResult {
    val layer = requireNotNull(project.layer(layerId))
    val (clip, into) = requireNotNull(project.clipAt(fromMs))
    require(clip.kind == Kind.VIDEO) { "not a video" }
    val endMs = minOf(project.shotEnd(fromMs), layer.startMs + layer.durationMs)
    val sourceFrom = clip.startMs + into
    val sourceTo = sourceFrom + (endMs - fromMs)
    var tracker: Tracker? = null
    var offsetX = layer.followX
    var offsetY = layer.followY
    val keys = ArrayList<Key>()
    val now = layer.at(fromMs)
    var lostAt: Long? = null

    decode(file(clip), sourceFrom, sourceTo) { sourceMs, picture ->
        val t = (fromMs + sourceMs - sourceFrom).coerceIn(fromMs, endMs)
        val (piece, inside) = project.clipAt(t)!!
        val w = picture.width
        val h = picture.height
        var current = tracker
        if (current == null) {
            val touched = points.map { (px, py) ->
                val (u, v) = piece.canvasToVideo(inside, px, py, w, h, project.ratio)
                u * w to v * h
            }
            current = Tracker(picture, touched)
            tracker = current
        } else {
            current.step(picture)
        }
        if (current.lost) {
            lostAt = t
            return@decode false
        }
        val (cx, cy) = piece.videoToCanvas(inside, current.x / w, current.y / h, w, h, project.ratio)
        // The first time, the layer keeps the place it has beside the player; later it keeps that same place.
        if (keys.isEmpty() && !layer.tracked) {
            offsetX = now.x - cx
            offsetY = now.y - cy
        }
        keys.add(Key(t - layer.startMs, cx + offsetX, cy + offsetY, now.scale, now.rotation))
        onProgress(((t - fromMs) * 100 / max(1, endMs - fromMs)).toInt().coerceIn(0, 100))
        true
    }
    check(keys.isNotEmpty()) { "no frames" }
    // Takes the tremble out without lagging behind: the average of each point and its neighbours.
    val smooth = keys.indices.map { i ->
        val r = minOf(2, i, keys.lastIndex - i)
        val group = keys.subList(i - r, i + r + 1)
        keys[i].copy(x = group.sumOf { it.x.toDouble() }.toFloat() / group.size, y = group.sumOf { it.y.toDouble() }.toFloat() / group.size)
    }
    // What was followed before this moment stays.
    val before = if (layer.tracked) layer.path.filter { it.t < smooth.first().t } else emptyList()
    return FollowResult(
        layer.copy(path = before + smooth, tracked = true, followX = offsetX, followY = offsetY),
        lostAt,
    )
}

/** Decodes the video between [fromMs] and [toMs], upright and small, about 30 pictures a second. */
internal fun decode(file: File, fromMs: Long, toMs: Long, each: (Long, Picture) -> Boolean) {
    val rotation = MediaMetadataRetriever().let { r ->
        try {
            r.setDataSource(file.path)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
        } finally {
            r.release()
        }
    }
    val extractor = MediaExtractor()
    var decoder: MediaCodec? = null
    try {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/")
        }
        extractor.selectTrack(track)
        val firstUs = max(0L, extractor.sampleTime)
        // Not near the start: on Android 7 a seek there lost the first whole picture, and every one after it
        // was built on nothing until the next whole one.
        if (fromMs >= 1_000) {
            extractor.seekTo(firstUs + fromMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC == 0) {
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }
        }
        val format = extractor.getTrackFormat(track)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        // The picture is turned here, not by the decoder.
        format.setInteger("rotation-degrees", 0)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        decoder = codec
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var lastMs = Long.MIN_VALUE / 2
        var idle = 0
        while (true) {
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(0)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val out = codec.dequeueOutputBuffer(info, 10_000)
            if (out < 0) {
                check(++idle < 800) { "decoder stalled" }
                continue
            }
            idle = 0
            val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            val ms = (info.presentationTimeUs - firstUs) / 1000
            var goOn = !end && ms <= toMs
            // A little early counts as the frame on screen at the start.
            if (goOn && ms >= fromMs - 20 && ms - lastMs >= 25) {
                codec.getOutputImage(out)?.let { image ->
                    val picture = image.use { picture(it, rotation) }
                    lastMs = ms
                    goOn = each(ms, picture)
                }
            }
            codec.releaseOutputBuffer(out, false)
            if (!goOn) break
        }
    } finally {
        decoder?.let { runCatching { it.stop() }; it.release() }
        extractor.release()
    }
}

private fun picture(image: Image, rotation: Int): Picture {
    val crop = image.cropRect
    val scale = minOf(1f, TRACK_SIDE.toFloat() / maxOf(crop.width(), crop.height()))
    val sw = maxOf(1, (crop.width() * scale).toInt())
    val sh = maxOf(1, (crop.height() * scale).toInt())
    val turned = rotation % 180 != 0
    val w = if (turned) sh else sw
    val h = if (turned) sw else sh
    val planes = image.planes
    val bytes = Array(3) { n -> ByteArray(planes[n].buffer.limit()).also { planes[n].buffer.duplicate().get(it) } }
    val out = Array(3) { ByteArray(w * h) }
    for (y in 0 until h) {
        for (x in 0 until w) {
            // The same spot before turning.
            val (ax, ay) = when ((rotation + 360) % 360) {
                90 -> y to sh - 1 - x
                180 -> sw - 1 - x to sh - 1 - y
                270 -> sw - 1 - y to x
                else -> x to y
            }
            val px = crop.left + ax * crop.width() / sw
            val py = crop.top + ay * crop.height() / sh
            val at = y * w + x
            for (n in 0..2) {
                val half = if (n == 0) 0 else 1
                out[n][at] = bytes[n][(py shr half) * planes[n].rowStride + (px shr half) * planes[n].pixelStride]
            }
        }
    }
    return Picture(w, h, out[0], out[1], out[2])
}
