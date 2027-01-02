package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.media3.transformer.ExportException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Smart tracking on a real, decoded video. */
@RunWith(AndroidJUnit4::class)
class FollowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun theLayerMovesWithTheTouchedSquare() {
        val dir = File(context.cacheDir, "followtest").apply { mkdirs() }
        fun save(name: String, draw: (Canvas) -> Unit) {
            val b = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(40, 140, 60)) }
            draw(Canvas(b))
            File(dir, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        save("grass.png") {}
        save("player.png") { it.drawRect(0f, 0f, 640f, 360f, Paint().apply { color = Color.RED }) }
        // A video of a red square crossing the grass from x 25% to 75%, made with the exporter.
        val grass = Clip("g", "grass.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
        val square = Layer(
            "s", "player.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 2_000, scale = 0.1f,
            path = listOf(Key(0, 0.25f, 0.5f, 0.1f, 0f), Key(2_000, 0.75f, 0.5f, 0.1f, 0f)),
        )
        val video = File(dir, "run.mp4").apply { delete() }
        val done = CountDownLatch(1)
        var error: ExportException? = null
        val made = Project("p", "t", listOf(grass), listOf(square))
        instrumentation.runOnMainSync {
            export(context, composition(made, { File(dir, it.file) }, 640, 360) { File(dir, it.file) }, video) {
                error = it
                done.countDown()
            }
        }
        assertTrue(done.await(3, TimeUnit.MINUTES))
        assertNull(error?.stackTraceToString(), error)

        val ms = videoDurationMs(video)
        val clip = Clip("v", "run.mp4", Kind.VIDEO, ms, 0, ms)
        val arrow = Layer("a", "player.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, ms, y = 0.3f, x = 0.25f, scale = 0.05f)
        val result = follow(
            Project("p", "t", listOf(clip), listOf(arrow)), "a", { File(dir, it.file) },
            listOf(0.25f to 0.5f), 0, {},
        )
        assertNull("lost", result.lostAtMs)
        val end = result.layer.at(1_800)
        // The arrow stays above the square: same sideways place, same height as before.
        assertTrue("x ${end.x}", abs(end.x - 0.70f) < 0.04f)
        assertTrue("y ${end.y}", abs(end.y - 0.3f) < 0.04f)
    }
}
