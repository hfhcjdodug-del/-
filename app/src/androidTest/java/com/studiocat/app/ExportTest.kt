package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.transformer.ExportException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** End to end on a device: images -> MP4, then that MP4 trimmed and mixed with an image -> MP4. */
@RunWith(AndroidJUnit4::class)
class ExportTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.cacheDir, "exporttest").apply { mkdirs() }

    private fun image(name: String, color: Int) = File(dir, name).also { f ->
        val b = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun run(project: Project, name: String): File {
        val out = File(dir, name).apply { delete() }
        val done = CountDownLatch(1)
        var error: ExportException? = null
        instrumentation.runOnMainSync {
            export(context, composition(project, { File(dir, it.file) }, 640, 360), out) {
                error = it
                done.countDown()
            }
        }
        assertTrue("export timed out", done.await(3, TimeUnit.MINUTES))
        assertNull(error?.stackTraceToString(), error)
        return out
    }

    @Test fun exportsTimelineToMp4() {
        image("red.png", Color.RED)
        image("blue.png", Color.BLUE)
        val red = Clip("r", "red.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
        val blue = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 1_000)
        val first = run(Project("p", "t", listOf(red, blue)), "first.mp4")
        assertEquals(3_000.0, videoDurationMs(first).toDouble(), 300.0)

        val video = Clip("v", "first.mp4", Kind.VIDEO, videoDurationMs(first), 500, 2_500)
        val second = run(Project("p", "t", listOf(video, blue)), "second.mp4")
        assertEquals(3_000.0, videoDurationMs(second).toDouble(), 300.0)

        val r = MediaMetadataRetriever()
        r.setDataSource(context, Uri.fromFile(second))
        val start = r.getFrameAtTime(200_000, MediaMetadataRetriever.OPTION_CLOSEST)!!.getPixel(320, 180)
        val end = r.getFrameAtTime(2_700_000, MediaMetadataRetriever.OPTION_CLOSEST)!!.getPixel(320, 180)
        r.release()
        assertTrue("first frames should be red", Color.red(start) > 180 && Color.blue(start) < 80)
        assertTrue("last frames should be blue", Color.blue(end) > 180 && Color.red(end) < 80)
    }
}
