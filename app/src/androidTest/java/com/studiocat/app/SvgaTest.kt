package com.studiocat.app

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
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

/** Uses the public sample files that CI copies into the test assets. */
@RunWith(AndroidJUnit4::class)
class SvgaTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.cacheDir, "svgatest").apply { mkdirs() }

    private fun copy(name: String) = File(dir, name).also { f ->
        instrumentation.context.assets.open(name).use { input -> f.outputStream().use { input.copyTo(it) } }
    }

    private fun painted(b: Bitmap): Int {
        var n = 0
        // Every pixel: some samples draw a shape only a few pixels wide.
        for (y in 0 until b.height) for (x in 0 until b.width) if (b.getPixel(x, y) ushr 24 > 20) n++
        return n
    }

    @Test fun everySampleLoadsAndDraws() {
        val names = instrumentation.context.assets.list("")!!.filter { it.endsWith(".svga") }
        assertTrue("no samples: $names", names.size >= 10)
        val failed = names.mapNotNull { name ->
            runCatching {
                val movie = SvgaMovie.load(copy(name))
                val bitmap = Bitmap.createBitmap(movie.width, movie.height, Bitmap.Config.ARGB_8888)
                val most = (0 until movie.frames step maxOf(1, movie.frames / 8)).maxOf {
                    movie.render(it, bitmap)
                    painted(bitmap)
                }
                check(most > 20) { "drew nothing" }
            }.exceptionOrNull()?.let { "$name: $it" }
        }
        assertTrue(failed.joinToString("\n"), failed.isEmpty())
    }

    @Test fun exportsAnSvgaLayer() {
        val movie = SvgaMovie.load(copy("angel.svga"))
        val black = File(dir, "black.png")
        val b = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888).apply { eraseColor(-0x1000000) }
        black.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val clip = Clip("c", "black.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
        val layer = Layer("l", "angel.svga", Kind.SVGA, movie.width, movie.height, movie.durationMs, 0, 2_000, scale = 1f)
        val project = Project("p", "t", listOf(clip), listOf(layer), Ratio.SQUARE)

        val out = File(dir, "svga.mp4").apply { delete() }
        val done = CountDownLatch(1)
        var error: ExportException? = null
        instrumentation.runOnMainSync {
            export(context, composition(project, { File(dir, it.file) }, 720, 720) { File(dir, it.file) }, out) {
                error = it
                done.countDown()
            }
        }
        assertTrue("export timed out", done.await(3, TimeUnit.MINUTES))
        assertNull(error?.stackTraceToString(), error)
        val r = MediaMetadataRetriever()
        r.setDataSource(out.path)
        val frame = r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST)!!
        r.release()
        var lit = 0
        for (y in 0 until frame.height step 4) for (x in 0 until frame.width step 4) {
            if (frame.getPixel(x, y) and 0xFFFFFF > 0x303030) lit++
        }
        assertTrue("animation not visible: $lit", lit > 100)
    }

    /** Logs drawing cost per frame, so a regression is visible in the CI log. */
    @Test fun smallerTargetsAreCheaperToDraw() {
        val movie = SvgaMovie.load(copy("rose.svga"))
        fun time(divide: Int): Double {
            val b = Bitmap.createBitmap(movie.width / divide, movie.height / divide, Bitmap.Config.ARGB_8888)
            val count = minOf(movie.frames, 40)
            val start = System.nanoTime()
            repeat(count) { movie.render(it, b) }
            return (System.nanoTime() - start) / 1e6 / count
        }
        time(1)
        val full = time(1)
        val quarter = time(4)
        android.util.Log.i("SvgaPerf", "rose ${movie.width}x${movie.height}: full %.2f ms, quarter side %.2f ms".format(full, quarter))
        assertTrue("full=$full quarter=$quarter", quarter < full)
    }

    @Test fun engineServesFramesAndCachesWithinBudget() {
        val movie = SvgaMovie.load(copy("angel.svga"))
        val side = 256
        val oneFrame = side * side * 4L
        val engine = SvgaFrames(movie, oneFrame * 6) {}
        try {
            var got = -1
            for (wanted in 0 until minOf(movie.frames, 20)) {
                val deadline = System.currentTimeMillis() + 10_000
                do {
                    engine.request(wanted, side) { bitmap, frame ->
                        got = frame
                        assertTrue(maxOf(bitmap.width, bitmap.height) <= side)
                    }
                    if (got != wanted) Thread.sleep(5)
                } while (got != wanted && System.currentTimeMillis() < deadline)
                assertTrue("frame $wanted never arrived", got == wanted)
                assertTrue("cache too big: ${engine.cachedCount()}", engine.cachedCount() * oneFrame <= oneFrame * 12)
            }
        } finally {
            engine.release()
        }
    }

    /** An SVGA layer has to show up in the preview, not only in exports. */
    @Test fun previewShowsAnAnimation() {
        val store = Store(context)
        val created = store.create("svga-preview")
        val scenario = androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java)
        try {
            var view: LayersView? = null
            val file = copy("angel.svga")
            val movie = SvgaMovie.load(file)
            val layer = Layer("l", file.name, Kind.SVGA, movie.width, movie.height, movie.durationMs, 0, 60_000, scale = 1f)
            scenario.onActivity { activity ->
                view = LayersView(activity).also { activity.setContentView(it) }
                view!!.show(listOf(layer), { file }, 0, true)
            }
            var seen = 0
            for (attempt in 1..20) {
                Thread.sleep(500)
                scenario.onActivity { view!!.show(listOf(layer), { file }, attempt * 500L, true) }
                Thread.sleep(100)
                var shot: Bitmap? = null
                scenario.onActivity { shot = view!!.getBitmap(360, 640) }
                seen = painted(shot!!)
                if (seen > 500) break
            }
            assertTrue("preview stayed empty: $seen", seen > 500)
        } finally {
            scenario.close()
            store.delete(created.id)
        }
    }
}
