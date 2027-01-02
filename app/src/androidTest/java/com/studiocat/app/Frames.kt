package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File

/** The picture at [ms]. Before Android 8.1 the system's reader may answer with the first frame, so decode up to it. */
fun frameAt(video: File, ms: Long): Bitmap {
    if (Build.VERSION.SDK_INT >= 27) {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(video.path)
            r.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST)!!
        } finally {
            r.release()
        }
    }
    val extractor = MediaExtractor().apply { setDataSource(video.path) }
    val track = (0 until extractor.trackCount).first {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/")
    }
    extractor.selectTrack(track)
    val format = extractor.getTrackFormat(track)
    format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
    val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
    decoder.configure(format, null, null, 0)
    decoder.start()
    try {
        val info = MediaCodec.BufferInfo()
        var last: Bitmap? = null
        var inputDone = false
        repeat(20_000) {
            if (!inputDone) {
                val i = decoder.dequeueInputBuffer(0)
                if (i >= 0) {
                    val n = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val out = decoder.dequeueOutputBuffer(info, 10_000)
            if (out >= 0) {
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val reached = info.presentationTimeUs >= ms * 1000
                val image = if (reached || (!end && info.presentationTimeUs >= ms * 1000 - 500_000)) decoder.getOutputImage(out) else null
                if (image != null) {
                    val crop = image.cropRect
                    val (y, u, v) = image.planes
                    val colors = IntArray(crop.width() * crop.height()) { at ->
                        val px = crop.left + at % crop.width()
                        val py = crop.top + at / crop.width()
                        fun read(p: android.media.Image.Plane, x: Int, row: Int) =
                            p.buffer.get(row * p.rowStride + x * p.pixelStride).toInt() and 0xFF
                        val l = 1.164f * (read(y, px, py) - 16)
                        val cb = read(u, px / 2, py / 2) - 128
                        val cr = read(v, px / 2, py / 2) - 128
                        Color.rgb(
                            (l + 1.596f * cr).toInt().coerceIn(0, 255),
                            (l - 0.392f * cb - 0.813f * cr).toInt().coerceIn(0, 255),
                            (l + 2.017f * cb).toInt().coerceIn(0, 255),
                        )
                    }
                    last = Bitmap.createBitmap(colors, crop.width(), crop.height(), Bitmap.Config.ARGB_8888)
                    image.close()
                }
                decoder.releaseOutputBuffer(out, false)
                if (reached || end) return last!!
            }
        }
        error("no frame at $ms ms")
    } finally {
        decoder.stop()
        decoder.release()
        extractor.release()
    }
}
