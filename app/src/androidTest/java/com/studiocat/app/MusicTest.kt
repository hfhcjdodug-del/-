package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.media3.transformer.ExportException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sin

/** Exports a song over silent pictures and measures the loudness of the result. */
@RunWith(AndroidJUnit4::class)
class MusicTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.cacheDir, "musictest").apply { mkdirs() }

    /** A mono 44.1 kHz WAV holding a loud tone. */
    private fun tone(file: File, seconds: Int) {
        val rate = 44_100
        val data = ByteBuffer.allocate(rate * seconds * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until rate * seconds) data.putShort((sin(i * 2 * Math.PI * 440 / rate) * 16_000).toInt().toShort())
        val head = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(data.capacity())
        file.writeBytes(head.array() + data.array())
    }

    private fun export(project: Project, name: String): File {
        val out = File(dir, name).apply { delete() }
        val done = CountDownLatch(1)
        var error: ExportException? = null
        instrumentation.runOnMainSync {
            val comp = composition(project, { File(dir, it.file) }, 640, 360, audioFileOf = { File(dir, it.file) })
            export(context, comp, out) {
                error = it
                done.countDown()
            }
        }
        assertTrue("export timed out", done.await(3, TimeUnit.MINUTES))
        assertNull(error?.stackTraceToString(), error)
        return out
    }

    /** Average absolute sample value in each 250 ms of the file's audio. */
    private fun loudness(file: File): List<Int> {
        val extractor = MediaExtractor().apply { setDataSource(file.path) }
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        decoder.configure(format, null, null, 0)
        decoder.start()
        val sums = HashMap<Int, Pair<Long, Int>>()
        val info = MediaCodec.BufferInfo()
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var inputDone = false
        while (true) {
            if (!inputDone) {
                val i = decoder.dequeueInputBuffer(10_000)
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
            val o = decoder.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                rate = decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = decoder.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
            if (o < 0) continue
            val samples = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
            for (k in 0 until info.size / 2) {
                val ms = info.presentationTimeUs / 1000 + (k / channels) * 1000L / rate
                val bucket = (ms / 250).toInt()
                val (sum, count) = sums[bucket] ?: (0L to 0)
                sums[bucket] = (sum + abs(samples[k].toInt())) to (count + 1)
            }
            decoder.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        decoder.release()
        extractor.release()
        return (0..(sums.keys.maxOrNull() ?: 0)).map { sums[it]?.let { s -> (s.first / s.second).toInt() } ?: 0 }
    }

    @Test fun songStartsWhereItWasPlacedAndFadesOut() {
        val b = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        File(dir, "blue.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tone(File(dir, "tone.wav"), 10)
        val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 4_000)
        // Starts at 1 s and is longer than the video, which must not grow.
        val song = AudioTrack("m", "tone.wav", "tone", 10_000, 1_000, fadeOutMs = 1_000)
        val out = export(Project("p", "t", listOf(clip), audios = listOf(song)), "music.mp4")
        assertEquals(4_000.0, videoDurationMs(out).toDouble(), 300.0)
        val level = loudness(out)
        assertTrue("silent before the song: $level", level[1] < 500)
        assertTrue("song is audible: $level", level[7] > 6_000)
        assertTrue("fades out: $level", level[15] < level[7] / 2)

        // The same song at a fifth of the volume.
        val quiet = loudness(export(Project("p", "t", listOf(clip), audios = listOf(song.copy(volume = 0.2f))), "quiet.mp4"))
        assertTrue("quieter: $quiet against $level", quiet[7] in 1_000..level[7] / 3)
    }

    @Test fun musicSurvivesSaving() {
        val store = Store(context)
        val created = store.create("music-save")
        try {
            val song = AudioTrack("m", "m.audio", "أغنية", 10_000, 500, 100, 9_000, 0.5f, 1_000, 2_000)
            val p = created.copy(audios = listOf(song), videoVolume = 0.25f)
            store.save(p)
            assertEquals(p, store.load(p.id))
        } finally {
            store.delete(created.id)
        }
    }
}
