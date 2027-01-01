package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.transformer.ExportException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class LayersTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** Solid [back] with a [front] square in the middle. */
    private fun image(file: File, back: Int, front: Int = back) {
        val b = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(back) }
        Canvas(b).drawRect(240f, 100f, 400f, 260f, Paint().apply { color = front })
        file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun export(project: Project, dir: File, name: String): File {
        val out = File(dir, name).apply { delete() }
        val done = CountDownLatch(1)
        var error: ExportException? = null
        instrumentation.runOnMainSync {
            export(context, composition(project, { File(dir, it.file) }, 640, 360) { File(dir, it.file) }, out) {
                error = it
                done.countDown()
            }
        }
        assertTrue("export timed out", done.await(3, TimeUnit.MINUTES))
        assertNull(error?.stackTraceToString(), error)
        return out
    }

    private fun pixel(video: File, ms: Long, x: Int, y: Int): Int {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(video.path)
            r.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST)!!.getPixel(x, y)
        } finally {
            r.release()
        }
    }

    private fun isRed(c: Int) = Color.red(c) > 170 && Color.green(c) < 90 && Color.blue(c) < 90
    private fun isBlue(c: Int) = Color.blue(c) > 170 && Color.red(c) < 90 && Color.green(c) < 90
    private fun name(c: Int) = "#%06X".format(c and 0xFFFFFF)

    private val key = Chroma(enabled = true)

    @Test fun exportKeysOutGreenFromImageAndVideoLayers() {
        val dir = File(context.cacheDir, "layertest").apply { mkdirs() }
        image(File(dir, "blue.png"), Color.BLUE)
        image(File(dir, "green.png"), Color.GREEN, Color.RED)
        val blue = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 1_000)
        // Two clips, so that a layer timed on the timeline (not per clip) is checked.
        val base = Project("p", "t", listOf(blue, blue.copy(id = "b2")))
        val still = Layer("l", "green.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 1_200, 800, scale = 1f, chroma = key)
        val first = export(base.copy(layers = listOf(still)), dir, "image-layer.mp4")
        pixel(first, 500, 320, 180).let { assertTrue("before the layer: ${name(it)}", isBlue(it)) }
        pixel(first, 1_600, 320, 180).let { assertTrue("layer centre: ${name(it)}", isRed(it)) }
        pixel(first, 1_600, 40, 40).let { assertTrue("keyed area: ${name(it)}", isBlue(it)) }

        // The result (blue, blue, then red on blue) as a video layer, keying out its blue.
        val video = Layer(
            "v", "image-layer.mp4", Kind.VIDEO, 640, 360, 2_000, 0, 2_000, scale = 1f,
            chroma = key.copy(color = Color.BLUE),
        )
        image(File(dir, "white.png"), Color.WHITE)
        val white = Clip("w", "white.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
        val second = export(Project("p", "t", listOf(white), listOf(video)), dir, "video-layer.mp4")
        pixel(second, 1_600, 320, 180).let { assertTrue("video layer centre: ${name(it)}", isRed(it)) }
        pixel(second, 1_600, 40, 40).let {
            assertTrue("video layer keyed area: ${name(it)}", Color.red(it) > 200 && Color.green(it) > 200)
        }
    }

    @Test fun previewShowsKeyedLayer() {
        val store = Store(context)
        val created = store.create("preview-test")
        try {
            image(File(store.dir(created.id), "blue.png"), Color.BLUE)
            image(File(store.dir(created.id), "green.png"), Color.GREEN, Color.RED)
            val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 5_000)
            val layer = Layer("l", "green.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 5_000, scale = 1f, chroma = key)
            store.save(created.copy(clips = listOf(clip), layers = listOf(layer)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("preview-test").performClick()
            // The editor polls the player forever, so drive the Compose clock by hand.
            compose.mainClock.autoAdvance = false

            var red = 0
            var blue = 0
            var green = 0
            for (attempt in 1..20) {
                repeat(10) {
                    compose.mainClock.advanceTimeBy(100)
                    Thread.sleep(100)
                }
                val shot = instrumentation.uiAutomation.takeScreenshot()
                red = 0
                blue = 0
                green = 0
                for (y in 0 until shot.height step 4) for (x in 0 until shot.width step 4) {
                    val c = shot.getPixel(x, y)
                    if (isRed(c)) red++
                    if (isBlue(c)) blue++
                    if (Color.green(c) > 200 && Color.red(c) < 60 && Color.blue(c) < 60) green++
                }
                if (red > 100 && blue > 500 && green < 50) break
            }
            assertTrue("red=$red blue=$blue green=$green", red > 100 && blue > 500 && green < 50)
        } finally {
            store.delete(created.id)
        }
    }
}
