@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Changing clips on the spare player, and stretching a layer with one finger. */
@RunWith(AndroidJUnit4::class)
class TransitionTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun image(file: File, color: Int) {
        val b = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun theNextClipIsReadyBeforeTheCut() {
        val dir = File(context.cacheDir, "swaptest").apply { mkdirs() }
        image(File(dir, "a.png"), Color.RED)
        image(File(dir, "b.png"), Color.BLUE)
        val a = Clip("a", "a.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 1_500)
        lateinit var timeline: TimelinePlayer
        instrumentation.runOnMainSync {
            timeline = TimelinePlayer(previewPlayer(context), previewPlayer(context))
            timeline.set(listOf(a, a.copy(id = "b", file = "b.png")), { File(dir, it.file) }, 0)
            timeline.play()
        }
        try {
            val end = System.currentTimeMillis() + 15_000
            var swapped = false
            while (!swapped && System.currentTimeMillis() < end) {
                instrumentation.runOnMainSync {
                    timeline.tick()
                    swapped = timeline.active == 1
                }
                Thread.sleep(10)
            }
            assertTrue("the spare player took over", swapped)
            instrumentation.runOnMainSync {
                assertTrue("still playing", timeline.playing)
                assertTrue("in the second clip: ${timeline.positionMs}", timeline.positionMs >= 1_500)
            }
        } finally {
            instrumentation.runOnMainSync { timeline.players.forEach { it.release() } }
        }
    }

    @Test fun draggingTheEndOfALayerMakesItLonger() {
        val store = Store(context)
        val created = store.create("resize-test")
        try {
            val dir = store.dir(created.id)
            image(File(dir, "blue.png"), Color.BLUE)
            image(File(dir, "red.png"), Color.RED)
            val clip = Clip("b", "blue.png", Kind.IMAGE, IMAGE_MAX_MS, 0, 10_000)
            val layer = Layer("l", "red.png", Kind.IMAGE, 640, 360, IMAGE_MAX_MS, 0, 2_000)
            store.save(created.copy(clips = listOf(clip), layers = listOf(layer)))
            compose.activityRule.scenario.recreate()
            compose.onNodeWithText("resize-test").performClick()
            compose.mainClock.autoAdvance = false
            settle()
            compose.onNodeWithTag("resize-0", useUnmergedTree = true).performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(12f, 0f)) }
                up()
            }
            settle()
            settle()
            val saved = store.load(created.id)!!.layers[0]
            assertEquals(0L, saved.startMs)
            assertTrue("duration ${saved.durationMs}", saved.durationMs > 2_200)
        } finally {
            store.delete(created.id)
        }
    }

    private fun settle() = repeat(15) {
        compose.mainClock.advanceTimeBy(100)
        Thread.sleep(100)
    }
}
