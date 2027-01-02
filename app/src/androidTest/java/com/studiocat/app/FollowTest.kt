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
        // A head, a shirt and legs: a flat colour would give nothing to hold on to.
        save("player.png") {
            fun part(l: Float, t: Float, r: Float, b: Float, c: Int) = it.drawRect(l, t, r, b, Paint().apply { color = c })
            it.drawColor(Color.rgb(40, 140, 60))
            part(230f, 0f, 410f, 70f, Color.rgb(230, 180, 140))
            part(140f, 70f, 500f, 220f, Color.RED)
            part(180f, 220f, 280f, 360f, Color.BLACK)
            part(360f, 220f, 460f, 360f, Color.BLACK)
        }
        // A video of a red square crossing the grass from x 25% to 75%, made with the exporter.
        val grass = Clip("g", "grass.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
        val square = Layer(
            "s", "player.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 2_000, scale = 0.2f,
            path = listOf(Key(0, 0.25f, 0.5f, 0.2f, 0f), Key(2_000, 0.75f, 0.5f, 0.2f, 0f)),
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
        val arrow = Layer("a", "player.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, ms, y = 0.2f, x = 0.25f, scale = 0.05f)
        val result = follow(
            Project("p", "t", listOf(clip), listOf(arrow)), "a", { File(dir, it.file) },
            listOf(0.25f to 0.43f, 0.25f to 0.5f, 0.25f to 0.57f), 0, {},
        )
        // What the tracker was given: where the red shirt is in every fifth picture.
        var n = 0
        val shirt = StringBuilder()
        decode(video, 0, ms) { at, p ->
            if (n++ % 5 == 0) {
                var count = 0
                var sumX = 0L
                var sumY = 0L
                for (i in p.cr.indices) if ((p.cr[i].toInt() and 255) > 190) { count++; sumX += i % p.width; sumY += i / p.width }
                val top = p.cr.maxOf { it.toInt() and 255 }
                var light = 0
                var lx = 0L
                for (i in p.y.indices) if ((p.y[i].toInt() and 255) < 40) { light++; lx += i % p.width }
                shirt.append("maxCr$top dark$light@${lx / maxOf(1, light)} ")
                shirt.append("$at ${p.width}x${p.height} n$count x${sumX / maxOf(1, count)} y${sumY / maxOf(1, count)}; ")
            }
            true
        }
        for (at in listOf(0L, 200L, 500L, 800L, 1_200L)) {
            val x = (640 * (0.25 + 0.5 * at / 2_000)).toInt()
            shirt.append("[frameAt $at: #%06X] ".format(frameAt(video, at).getPixel(x, 177) and 0xFFFFFF))
        }
        // Starting in the middle, which seeks: the first picture given must already be a good one.
        var first = -1
        decode(video, 1_300, ms) { _, p ->
            first = p.cr.count { (it.toInt() and 255) > 190 }
            false
        }
        assertTrue("shirt samples after seeking: $first", first > 1_000)
        val path = result.layer.path.joinToString { "${it.t}:${"%.2f".format(it.x)},${"%.2f".format(it.y)}" }
        assertNull("lost, shirt $shirt path $path", result.lostAtMs)
        val end = result.layer.at(1_800)
        // The arrow stays above the square: same sideways place, same height as before.
        assertTrue("x ${end.x}, path $path", abs(end.x - 0.70f) < 0.04f)
        assertTrue("y ${end.y}", abs(end.y - 0.2f) < 0.04f)
    }
}
