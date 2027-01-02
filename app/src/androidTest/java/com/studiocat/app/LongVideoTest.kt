package com.studiocat.app

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** A 20 minute 1080p clip, which CI puts on the emulator, and shrinking it at import. */
@RunWith(AndroidJUnit4::class)
class LongVideoTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** Read through the shell, because the app itself may not open files there. */
    private fun fetch(to: File, name: String = "long.mp4") {
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input -> to.outputStream().use { input.copyTo(it) } }
    }

    private fun run(seconds: Int) = repeat(seconds * 5) {
        compose.mainClock.advanceTimeBy(200)
        Thread.sleep(200)
    }

    @Test fun editorSurvivesATwentyMinuteClip() {
        val store = Store(context)
        val created = store.create("long-test")
        try {
            val file = File(store.dir(created.id), "long.mp4")
            fetch(file)
            assumeTrue("no long video on this device", file.length() > 1_000_000)
            val ms = videoDurationMs(file)
            assertTrue("duration $ms", ms > 1_100_000)
            store.save(created.copy(clips = listOf(Clip("v", file.name, Kind.VIDEO, ms, 0, ms))))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("long-test").performClick()
            compose.mainClock.autoAdvance = false
            run(5)
            compose.onNodeWithContentDescription("تشغيل").performClick()
            run(60)
            repeat(5) {
                compose.onNodeWithTag("timeline").performTouchInput { swipeLeft() }
                run(2)
            }
            compose.onNodeWithTag("preview").assertIsDisplayed()
            val runtime = Runtime.getRuntime()
            android.util.Log.i("TestRunner", "long clip java heap ${(runtime.totalMemory() - runtime.freeMemory()) shr 20} MB")
        } finally {
            store.delete(created.id)
        }
    }

    /**
     * The user's case and far beyond it: a long video cut into 1000 pieces, some of them removed, then opened,
     * scrolled, zoomed out, played and cut again.
     */
    @Test fun editorSurvivesAThousandPieces() {
        val store = Store(context)
        val created = store.create("pieces-test")
        try {
            val file = File(store.dir(created.id), "long.mp4")
            fetch(file)
            assumeTrue("no long video on this device", file.length() > 1_000_000)
            val ms = videoDurationMs(file)
            val piece = ms / 1_200
            val clips = (0 until 1_200).filter { it % 6 != 5 }.map { i ->
                Clip("c$i", file.name, Kind.VIDEO, ms, i * piece, (i + 1) * piece)
            }
            store.save(created.copy(clips = clips))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("pieces-test").performClick()
            compose.mainClock.autoAdvance = false
            run(8)
            repeat(6) {
                compose.onNodeWithTag("timeline").performTouchInput { swipeLeft() }
                run(2)
            }
            // Fingers together: zoomed out, many more pieces are on screen at once.
            repeat(2) {
                compose.onNodeWithTag("timeline").performTouchInput {
                    down(0, center + androidx.compose.ui.geometry.Offset(-width * 0.4f, 0f))
                    down(1, center + androidx.compose.ui.geometry.Offset(width * 0.4f, 0f))
                    repeat(8) {
                        moveBy(0, androidx.compose.ui.geometry.Offset(width * 0.04f, 0f))
                        moveBy(1, androidx.compose.ui.geometry.Offset(-width * 0.04f, 0f))
                    }
                    up(0)
                    up(1)
                }
                run(3)
            }
            compose.onNodeWithContentDescription("تشغيل").performClick()
            run(30)
            compose.onNodeWithContentDescription("إيقاف").performClick()
            run(2)
            compose.onNodeWithText("تقسيم").performClick()
            run(3)
            compose.onNodeWithTag("preview").assertIsDisplayed()
            assertTrue("cut again", store.load(created.id)!!.clips.size >= clips.size)
            android.util.Log.i("TestRunner", "pieces test: ${store.load(created.id)!!.clips.size} clips, still running")
        } finally {
            store.delete(created.id)
        }
    }

    /** Ninety minutes: the timeline at its widest, things placed near the end, and an export from there. */
    @Test fun editorHandlesAnHourAndAHalf() {
        val store = Store(context)
        val created = store.create("hours-test")
        try {
            val file = File(store.dir(created.id), "hours.mp4")
            fetch(file, "hours.mp4")
            assumeTrue("no 90 minute video on this device", file.length() > 1_000_000)
            val ms = videoDurationMs(file)
            assertTrue("duration $ms", ms > 5_300_000)
            val end = 5_300_000L
            val bitmap = android.graphics.Bitmap.createBitmap(64, 36, android.graphics.Bitmap.Config.ARGB_8888)
            File(store.dir(created.id), "dot.png").outputStream().use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            val clips = listOf(Clip("a", file.name, Kind.VIDEO, ms, 0, end), Clip("b", file.name, Kind.VIDEO, ms, end, ms))
            val late = Layer("l", "dot.png", Kind.IMAGE, 64, 36, IMAGE_MAX_MS, end, 5_000)
            store.save(created.copy(clips = clips, layers = listOf(late)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("hours-test").performClick()
            compose.mainClock.autoAdvance = false
            run(8)
            // Fingers apart, as far as the timeline goes.
            repeat(3) {
                compose.onNodeWithTag("timeline").performTouchInput {
                    down(0, center + androidx.compose.ui.geometry.Offset(-width * 0.05f, 0f))
                    down(1, center + androidx.compose.ui.geometry.Offset(width * 0.05f, 0f))
                    repeat(8) {
                        moveBy(0, androidx.compose.ui.geometry.Offset(-width * 0.05f, 0f))
                        moveBy(1, androidx.compose.ui.geometry.Offset(width * 0.05f, 0f))
                    }
                    up(0)
                    up(1)
                }
                run(2)
            }
            repeat(4) {
                compose.onNodeWithTag("timeline").performTouchInput { swipeLeft() }
                run(2)
            }
            compose.onNodeWithContentDescription("تشغيل").performClick()
            run(15)
            compose.onNodeWithContentDescription("إيقاف").performClick()
            run(2)
            compose.onNodeWithText("تقسيم").performClick()
            run(3)
            compose.onNodeWithTag("preview").assertIsDisplayed()
            assertEquals(3, store.load(created.id)!!.clips.size)

            // Three seconds from past the 88th minute come out as a real file.
            val out = File(context.cacheDir, "end.mp4").apply { delete() }
            val done = java.util.concurrent.CountDownLatch(1)
            var failed: Throwable? = null
            instrumentation.runOnMainSync {
                val tail = Project("p", "t", listOf(Clip("v", file.name, Kind.VIDEO, ms, end, end + 3_000)))
                export(context, composition(tail, { file }, 640, 360), out) {
                    failed = it
                    done.countDown()
                }
            }
            assertTrue(done.await(3, java.util.concurrent.TimeUnit.MINUTES))
            assertEquals(null, failed)
            assertTrue("length ${videoDurationMs(out)}", videoDurationMs(out) in 2_500..3_600)
        } finally {
            store.delete(created.id)
        }
    }

    @Test fun shrinkingMakesASmallerCopy() {
        val dir = File(context.cacheDir, "shrink").apply { mkdirs() }
        val source = File(dir, "source.mp4")
        fetch(source)
        assumeTrue("no long video on this device", source.length() > 1_000_000)
        // Only the first seconds are needed.
        val short = File(dir, "short.mp4").apply { delete() }
        val done = java.util.concurrent.CountDownLatch(1)
        instrumentation.runOnMainSync {
            val clip = Clip("v", source.name, Kind.VIDEO, 1_200_000, 0, 3_000)
            export(context, composition(Project("p", "t", listOf(clip)), { source }, 1920, 1080), short) { done.countDown() }
        }
        assertTrue(done.await(3, java.util.concurrent.TimeUnit.MINUTES))
        source.delete()
        val uri = Uri.fromFile(short)
        val size = videoSize(context, uri)!!
        assertEquals(1920 to 1080, size)
        val out = File(dir, "small.mp4").apply { delete() }
        var last = 0
        runBlocking(Dispatchers.Main) { shrink(context, uri, size, 480, out) { last = it } }
        val small = videoSize(context, Uri.fromFile(out))!!
        assertTrue("size $small", small.second == 480 && small.first in 848..854)
    }

    @Test fun timeLeftIsRoughlyRight() {
        assertEquals("باقي تقريباً 30 ثانية", timeLeft(25, 10_000))
        assertEquals("باقي تقريباً 1 دقيقة و 30 ثانية", timeLeft(10, 10_000))
    }
}
