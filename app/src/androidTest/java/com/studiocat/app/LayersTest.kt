package com.studiocat.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.swipeRight
import org.junit.Assert.assertEquals
import kotlin.math.abs
import androidx.compose.ui.test.onNodeWithContentDescription
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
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

    @Test fun exportFollowsTheRecordedPath() {
        val dir = File(context.cacheDir, "pathtest").apply { mkdirs() }
        image(File(dir, "blue.png"), Color.BLUE)
        image(File(dir, "red.png"), Color.RED)
        val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
        val layer = Layer(
            "l", "red.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 2_000, scale = 0.25f,
            path = listOf(
                Key(0, 0.25f, 0.5f, 0.25f, 0f), Key(500, 0.25f, 0.5f, 0.25f, 0f), Key(1_500, 0.75f, 0.5f, 0.25f, 0f),
            ),
        )
        val out = export(Project("p", "t", listOf(clip), listOf(layer)), dir, "path.mp4")
        pixel(out, 200, 160, 180).let { assertTrue("start, left: ${name(it)}", isRed(it)) }
        pixel(out, 1_800, 480, 180).let { assertTrue("end, right: ${name(it)}", isRed(it)) }
        pixel(out, 1_800, 160, 180).let { assertTrue("end, left: ${name(it)}", isBlue(it)) }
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

    /** A darker screen than pure green must go once its colour is picked. */
    @Test fun previewEyedropperKeysTheTouchedColour() {
        val store = Store(context)
        val created = store.create("dropper-test")
        try {
            image(File(store.dir(created.id), "blue.png"), Color.BLUE)
            image(File(store.dir(created.id), "screen.png"), Color.rgb(30, 160, 60), Color.RED)
            val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 5_000)
            val layer = Layer("l", "screen.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 5_000, scale = 1f)
            store.save(created.copy(clips = listOf(clip), layers = listOf(layer)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("dropper-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithText("⇆ طبقة 1").performClick()
            settle()
            compose.onNode(isToggleable()).performScrollTo().performClick()
            settle()
            compose.onNodeWithTag("eyedropper").performTouchInput { click(percentOffset(0.08f, 0.5f)) }
            settle()
            settle()
            val saved = store.load(created.id)!!.layers[0].chroma
            assertTrue("chroma is $saved", saved.enabled && Color.green(saved.color) in 140..180)
            val shot = instrumentation.uiAutomation.takeScreenshot()
            var screen = 0
            for (y in 0 until shot.height step 4) for (x in 0 until shot.width step 4) {
                val c = shot.getPixel(x, y)
                if (Color.green(c) in 140..180 && Color.red(c) < 60 && Color.blue(c) in 40..80) screen++
            }
            // Only the small colour swatch in the panel may still show it.
            assertTrue("$screen screen coloured samples left", screen < 200)
        } finally {
            store.delete(created.id)
        }
    }

    @Test fun draggingTheTimelineBarMovesTheLayer() {
        val store = Store(context)
        val created = store.create("drag-test")
        try {
            image(File(store.dir(created.id), "blue.png"), Color.BLUE)
            image(File(store.dir(created.id), "red.png"), Color.RED)
            val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 5_000)
            val layer = Layer("l", "red.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 2_000)
            store.save(created.copy(clips = listOf(clip), layers = listOf(layer)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("drag-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithText("⇆ طبقة 1").performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(12f, 0f)) }
                up()
            }
            settle()
            settle()
            val start = store.load(created.id)!!.layers[0].startMs
            assertTrue("start is $start", start > 200)
        } finally {
            store.delete(created.id)
        }
    }

    /** Add a keyframe, move forward in time, drag the layer: a second keyframe appears. */
    @Test fun draggingAtANewTimeAddsAKeyframe() {
        val store = Store(context)
        val created = store.create("key-test")
        try {
            image(File(store.dir(created.id), "blue.png"), Color.BLUE)
            image(File(store.dir(created.id), "red.png"), Color.RED)
            val clip = Clip("a", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 1_000)
            val layer = Layer("l", "red.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 2_000, scale = 0.3f)
            store.save(created.copy(clips = listOf(clip, clip.copy(id = "b")), layers = listOf(layer)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("key-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithText("⇆ طبقة 1").performClick()
            settle()
            compose.onNodeWithTag("key").performClick()
            settle()
            assertTrue("first key", store.load(created.id)!!.layers[0].path.size == 1)
            // Tapping the second clip moves the playhead there, and deselects the layer.
            compose.onNodeWithText("2 · ", substring = true).performClick()
            settle()
            compose.onNodeWithText("⇆ طبقة 1").performClick()
            settle()
            compose.onNodeWithTag("preview").performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(10f, 0f)) }
                up()
            }
            settle()
            settle()
            val path = store.load(created.id)!!.layers[0].path
            assertTrue("path is $path", path.size == 2 && path[1].t > 500 && path[1].x > path[0].x)
        } finally {
            store.delete(created.id)
        }
    }

    /** The preview must follow the finger while the timeline is still being dragged. */
    @Test fun previewFollowsTheTimelineWhileDragging() {
        val store = Store(context)
        val created = store.create("scrub-test")
        try {
            val dir = store.dir(created.id)
            image(File(dir, "red.png"), Color.RED)
            image(File(dir, "blue.png"), Color.BLUE)
            val red = Clip("r", "red.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
            val blue = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 4_000)
            export(Project("p", "t", listOf(red, blue)), dir, "video.mp4")
            val video = Clip("v", "video.mp4", Kind.VIDEO, 6_000, 0, 6_000)
            store.save(created.copy(clips = listOf(video)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("scrub-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithTag("timeline").performTouchInput {
                down(Offset(width * 0.95f, height * 0.25f))
                repeat(14) { moveBy(Offset(-width * 0.06f, 0f)) }
            }
            settle()
            settle()
            val at = compose.onNodeWithTag("preview").fetchSemanticsNode().boundsInWindow.center
            val seen = instrumentation.uiAutomation.takeScreenshot().getPixel(at.x.toInt(), at.y.toInt())
            compose.onNodeWithTag("timeline").performTouchInput { up() }
            assertTrue("preview while dragging: ${name(seen)}", isBlue(seen))
        } finally {
            store.delete(created.id)
        }
    }

    @Test fun musicBarDragsAndUndoBringsItBack() {
        val store = Store(context)
        val created = store.create("music-ui-test")
        try {
            image(File(store.dir(created.id), "blue.png"), Color.BLUE)
            // The bar only needs the saved lengths; the file itself may be unplayable.
            File(store.dir(created.id), "song.audio").writeBytes(ByteArray(64))
            val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 5_000)
            val song = AudioTrack("m", "song.audio", "tone", 2_000, 0)
            store.save(created.copy(clips = listOf(clip), audios = listOf(song)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("music-ui-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithText("♪ tone").performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(12f, 0f)) }
                up()
            }
            settle()
            settle()
            val moved = store.load(created.id)!!.audios[0].startMs
            assertTrue("start is $moved", moved > 200)
            compose.onNodeWithContentDescription("تراجع").performClick()
            settle()
            settle()
            assertTrue("after undo", store.load(created.id)!!.audios[0].startMs == 0L)
            compose.onNodeWithContentDescription("إعادة").performClick()
            settle()
            settle()
            assertTrue("after redo", store.load(created.id)!!.audios[0].startMs == moved)
        } finally {
            store.delete(created.id)
        }
    }

    @Test fun exportAppliesClipEffectsAndEntrances() {
        val dir = File(context.cacheDir, "fxtest").apply { mkdirs() }
        image(File(dir, "red.png"), Color.RED)
        val clip = Clip("a", "red.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000, filter = ClipFilter.MONO)
        val slide = clip.copy(id = "b", filter = ClipFilter.NONE, entrance = Entrance.FROM_RIGHT, effect = ClipEffect.BLUR)
        val out = export(Project("p", "t", listOf(clip, slide)), dir, "fx.mp4")
        pixel(out, 1_000, 320, 180).let {
            assertTrue("mono: ${name(it)}", Color.red(it) in 50..110 && abs(Color.red(it) - Color.green(it)) < 25)
        }
        // Early in the slide the left of the frame is still empty and the right is not.
        pixel(out, 2_100, 40, 180).let { assertTrue("left during entrance: ${name(it)}", Color.red(it) < 60) }
        pixel(out, 2_100, 620, 180).let { assertTrue("right during entrance: ${name(it)}", isRed(it)) }
        pixel(out, 3_500, 320, 180).let { assertTrue("after entrance: ${name(it)}", isRed(it)) }
    }

    /** The preview must colour both picture and video clips as the export does. */
    @Test fun choosingAFilterColoursAPicturePreview() = filterColoursPreview(video = false)

    @Test fun choosingAFilterColoursAVideoPreview() = filterColoursPreview(video = true)

    // One editor per test: recreating the activity under an open editor never goes idle.
    private fun filterColoursPreview(video: Boolean) {
        val store = Store(context)
        val name = if (video) "fx-video" else "fx-picture"
        val created = store.create(name)
        try {
            val dir = store.dir(created.id)
            image(File(dir, "red.png"), Color.RED)
            val still = Clip("r", "red.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
            val clip = if (!video) still else {
                export(Project("p", "t", listOf(still)), dir, "video.mp4")
                Clip("v", "video.mp4", Kind.VIDEO, 2_000, 0, 2_000)
            }
            store.save(created.copy(clips = listOf(clip)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText(name).performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithText("مؤثرات").performClick()
            settle()
            compose.onNodeWithText("أبيض وأسود").performClick()
            settle()
            settle()
            assertEquals(ClipFilter.MONO, store.load(created.id)!!.clips[0].filter)
            val at = compose.onNodeWithTag("preview").fetchSemanticsNode().boundsInWindow.center
            val seen = instrumentation.uiAutomation.takeScreenshot().getPixel(at.x.toInt(), at.y.toInt())
            assertTrue("preview: ${name(seen)}", Color.red(seen) in 50..110 && abs(Color.red(seen) - Color.green(seen)) < 25)
        } finally {
            store.delete(created.id)
        }
    }

    /** Scrolling the tools by finger must work and leave the editor responsive. */
    @Test fun swipingTheToolbarReachesTheLastTool() {
        val store = Store(context)
        val created = store.create("toolbar-test")
        try {
            image(File(store.dir(created.id), "blue.png"), Color.BLUE)
            val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
            store.save(created.copy(clips = listOf(clip, clip.copy(id = "c"))))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("toolbar-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            repeat(8) {
                compose.onNodeWithTag("toolbar").performTouchInput { swipeRight() }
                settle()
            }
            compose.onNodeWithText("حذف المقطع").assertIsDisplayed().performClick()
            settle()
            settle()
            assertEquals(1, store.load(created.id)!!.clips.size)
        } finally {
            store.delete(created.id)
        }
    }

    /** Two fingers on the preview zoom into the clip, and the export shows the same. */
    @Test fun pinchingThePreviewZoomsTheClip() {
        val store = Store(context)
        val created = store.create("zoom-test")
        try {
            val dir = store.dir(created.id)
            image(File(dir, "target.png"), Color.GREEN, Color.RED)
            val clip = Clip("b", "target.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 2_000)
            store.save(created.copy(clips = listOf(clip)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("zoom-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithTag("preview").performTouchInput {
                down(0, center + Offset(-20f, 0f))
                down(1, center + Offset(20f, 0f))
                repeat(12) {
                    moveBy(0, Offset(-9f, 0f))
                    moveBy(1, Offset(9f, 0f))
                }
                up(0)
                up(1)
            }
            settle()
            settle()
            val saved = store.load(created.id)!!
            assertTrue("zoom ${saved.clips[0].zoom}", saved.clips[0].zoom > 2.5f)
            // The red middle now fills what was green.
            val box = compose.onNodeWithTag("preview").fetchSemanticsNode().boundsInWindow
            val seen = instrumentation.uiAutomation.takeScreenshot()
                .getPixel((box.left + box.width * 0.2f).toInt(), box.center.y.toInt())
            assertTrue("preview: ${name(seen)}", isRed(seen))
            val out = export(saved, dir, "zoom.mp4")
            pixel(out, 1_000, 128, 180).let { assertTrue("export: ${name(it)}", isRed(it)) }
        } finally {
            store.delete(created.id)
        }
    }

    /** Splitting and tapping the strip must not send the playhead back to the start. */
    @Test fun splittingAndTappingKeepThePlace() {
        val store = Store(context)
        val created = store.create("place-test")
        try {
            val dir = store.dir(created.id)
            image(File(dir, "red.png"), Color.RED)
            val still = Clip("r", "red.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 6_000)
            export(Project("p", "t", listOf(still)), dir, "video.mp4")
            store.save(created.copy(clips = listOf(Clip("v", "video.mp4", Kind.VIDEO, 6_000, 0, 6_000))))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("place-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithTag("timeline").performTouchInput {
                down(center)
                // Slowly, so that the strip does not fling on after the finger lifts.
                repeat(12) { moveBy(Offset(-14f, 0f), delayMillis = 60) }
                repeat(5) { moveBy(Offset(0f, 0f), delayMillis = 60) }
                up()
            }
            settle()
            settle()
            compose.onNodeWithText("تقسيم").performClick()
            settle()
            settle()
            val first = store.load(created.id)!!.clips
            assertTrue("clips $first", first.size == 2 && first[0].durationMs in 500..5_500)
            // A second split at the same place is refused only if the playhead stayed on the cut.
            compose.onNodeWithText("تقسيم").performClick()
            settle()
            compose.onNodeWithText("ضع المؤشر داخل ما تريد تقسيمه").assertExists()
            compose.onNodeWithText("حسناً").performClick()
            settle()
            compose.onNodeWithTag("clip-1").performTouchInput { click(Offset(2f, height / 2f)) }
            settle()
            settle()
            val cut = first[0].durationMs
            compose.onNodeWithText(ltr("${time(cut)} / ${time(6_000)}")).assertExists()
        } finally {
            store.delete(created.id)
        }
    }

    /** Playback goes through cuts, removed parts and a picture, and stops at the end. */
    @Test fun playbackJumpsBetweenPieces() {
        val store = Store(context)
        val created = store.create("play-test")
        try {
            val dir = store.dir(created.id)
            image(File(dir, "red.png"), Color.RED)
            image(File(dir, "blue.png"), Color.BLUE)
            val red = Clip("r", "red.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 4_000)
            export(Project("p", "t", listOf(red)), dir, "video.mp4")
            fun piece(id: String, from: Long, to: Long) = Clip(id, "video.mp4", Kind.VIDEO, 4_000, from, to)
            val clips = listOf(
                piece("a", 0, 600), piece("b", 1_500, 2_100), Clip("c", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 1_000),
                piece("d", 3_000, 3_600),
            )
            store.save(created.copy(clips = clips))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("play-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithContentDescription("تشغيل").performClick()
            repeat(8) { settle() }
            compose.onNodeWithContentDescription("تشغيل").assertExists()
            compose.onNodeWithText(ltr("${time(2_800)} / ${time(2_800)}")).assertExists()
        } finally {
            store.delete(created.id)
        }
    }

    /** Sideways, choosing a layer and recording its path must not make the video smaller. */
    @Test fun trackingSidewaysKeepsTheVideoBig() {
        val store = Store(context)
        val created = store.create("side-key-test")
        try {
            image(File(store.dir(created.id), "blue.png"), Color.BLUE)
            image(File(store.dir(created.id), "red.png"), Color.RED)
            val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 3_000)
            val layer = Layer("l", "red.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 3_000, scale = 0.3f)
            store.save(created.copy(clips = listOf(clip), layers = listOf(layer)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("side-key-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.activityRule.scenario.onActivity {
                it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            repeat(4) { settle() }
            fun size() = compose.onNodeWithTag("preview").fetchSemanticsNode().boundsInWindow.size
            val before = size()
            compose.onNodeWithText("⇆ طبقة 1").performClick()
            settle()
            compose.onNodeWithTag("key").assertIsDisplayed().performClick()
            settle()
            compose.onNodeWithTag("preview").performTouchInput {
                down(center)
                repeat(8) { moveBy(Offset(10f, 0f)) }
                up()
            }
            settle()
            assertEquals(before, size())
            assertEquals(1, store.load(created.id)!!.layers[0].path.size)
            // The options are there when asked for, over the video rather than squeezing it.
            compose.onNodeWithText("خيارات").assertIsDisplayed().performClick()
            settle()
            compose.onNodeWithText("الكروما").assertExists()
            assertEquals(before, size())
        } finally {
            compose.activityRule.scenario.onActivity {
                it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            store.delete(created.id)
        }
    }

    @Test fun aboutShowsTheDeveloper() {
        compose.onNodeWithTag("about").performClick()
        compose.onNodeWithText("مصطفى إيهاب علي", substring = true).assertExists()
    }

    /** Turned sideways, the video takes most of the height and still shows its frame. */
    @Test fun turningThePhoneGivesTheVideoTheScreen() {
        val store = Store(context)
        val created = store.create("turn-test")
        try {
            val dir = store.dir(created.id)
            image(File(dir, "red.png"), Color.RED)
            val still = Clip("r", "red.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 3_000)
            export(Project("p", "t", listOf(still)), dir, "video.mp4")
            store.save(created.copy(clips = listOf(Clip("v", "video.mp4", Kind.VIDEO, 3_000, 0, 3_000))))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("turn-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.activityRule.scenario.onActivity {
                it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            repeat(4) { settle() }
            val shot = instrumentation.uiAutomation.takeScreenshot()
            assertTrue("screen ${shot.width}x${shot.height}", shot.width > shot.height)
            val box = compose.onNodeWithTag("preview").fetchSemanticsNode().boundsInWindow
            assertTrue("preview ${box.width}x${box.height} in ${shot.height}", box.height > shot.height * 0.6f)
            val seen = shot.getPixel(box.center.x.toInt(), box.center.y.toInt())
            assertTrue("frame after turning: ${name(seen)}", isRed(seen))
            // The tools stay usable.
            compose.onNodeWithText("تقسيم").assertIsDisplayed()
            compose.onNodeWithContentDescription("تشغيل").assertIsDisplayed()
        } finally {
            compose.activityRule.scenario.onActivity {
                it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            store.delete(created.id)
        }
    }

    @Test fun pinchingStretchesTheTimeline() {
        val store = Store(context)
        val created = store.create("pinch-test")
        try {
            image(File(store.dir(created.id), "blue.png"), Color.BLUE)
            store.save(created.copy(clips = listOf(Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 3_000))))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("pinch-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            fun width() = compose.onNodeWithTag("clip-0", useUnmergedTree = true).fetchSemanticsNode().size.width
            val before = width()
            compose.onNodeWithTag("timeline").performTouchInput {
                down(0, Offset(centerX - 30f, centerY))
                down(1, Offset(centerX + 30f, centerY))
                repeat(8) {
                    moveBy(0, Offset(-15f, 0f))
                    moveBy(1, Offset(15f, 0f))
                }
                up(0)
                up(1)
            }
            settle()
            val after = width()
            assertTrue("width $before -> $after", after > before * 2)
        } finally {
            store.delete(created.id)
        }
    }

    @Test fun arrowsMoveTheLayerAndStepTheVideo() {
        val store = Store(context)
        val created = store.create("arrow-test")
        try {
            image(File(store.dir(created.id), "blue.png"), Color.BLUE)
            image(File(store.dir(created.id), "red.png"), Color.RED)
            val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 3_000)
            val layer = Layer("l", "red.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 3_000, scale = 0.3f)
            store.save(created.copy(clips = listOf(clip), layers = listOf(layer)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("arrow-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithText("⇆ طبقة 1").performClick()
            settle()
            compose.onNodeWithTag("key").performClick()
            settle()
            compose.onNodeWithTag("frame-forward").performTouchInput { click() }
            settle()
            compose.onNodeWithTag("right").performTouchInput { click() }
            settle()
            settle()
            val path = store.load(created.id)!!.layers[0].path
            assertTrue("path is $path", path.size == 2 && path[1].t == FRAME_MS && path[1].x > path[0].x)
        } finally {
            store.delete(created.id)
        }
    }

    /** The light effects need their own shader code, so draw them on a real device. */
    @Test fun exportDrawsTheAppearingEffects() {
        val dir = File(context.cacheDir, "fxtest").apply { mkdirs() }
        image(File(dir, "blue.png"), Color.BLUE)
        image(File(dir, "red.png"), Color.RED)
        val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 3_000)
        val layer = Layer(
            "l", "red.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 3_000, scale = 0.5f,
            entrance = Entrance.FLASH, exit = Entrance.SHINE,
        )
        val out = export(Project("p", "t", listOf(clip), listOf(layer)), dir, "fx.mp4")
        pixel(out, 1_500, 320, 180).let { assertTrue("between the effects: ${name(it)}", isRed(it)) }
        pixel(out, 200, 320, 180).let { assertTrue("flashing: ${name(it)}", Color.green(it) > 60) }
    }

    private fun settle() = repeat(15) {
        compose.mainClock.advanceTimeBy(100)
        Thread.sleep(100)
    }
}
