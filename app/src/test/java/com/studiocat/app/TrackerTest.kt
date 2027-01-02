package com.studiocat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TrackerTest {
    /** Grass with players on it: a skin head, a shirt of the given colour and dark legs. */
    private fun scene(vararg players: Pair<Int, Int>): Picture {
        val w = 640
        val h = 360
        val y = ByteArray(w * h) { (100 + (it % 7) * 3).toByte() }
        val cb = ByteArray(w * h) { 90.toByte() }
        val cr = ByteArray(w * h) { 100.toByte() }
        fun box(x0: Int, y0: Int, x1: Int, y1: Int, l: Int, u: Int, v: Int) {
            for (py in maxOf(0, y0) until minOf(h, y1)) for (px in maxOf(0, x0) until minOf(w, x1)) {
                val at = py * w + px
                y[at] = l.toByte(); cb[at] = u.toByte(); cr[at] = v.toByte()
            }
        }
        for ((x, top) in players) {
            box(x - 5, top, x + 5, top + 10, 160, 110, 155)
            box(x - 9, top + 10, x + 9, top + 34, 80, 100, 220)
            box(x - 7, top + 34, x - 1, top + 54, 40, 128, 128)
            box(x + 1, top + 34, x + 7, top + 54, 40, 128, 128)
        }
        return Picture(w, h, y, cb, cr)
    }

    private fun touches(x: Int, top: Int) = listOf(x.toFloat() to top + 5f, x.toFloat() to top + 22f, x.toFloat() to top + 45f)

    @Test fun followsTheTouchedPlayerPastATwin() {
        // Two players in the same kit cross; the touched one runs right, the other left and a bit lower.
        fun mine(i: Int) = 100 + i * 6 to 150
        fun other(i: Int) = 460 - i * 6 to 172
        val tracker = Tracker(scene(mine(0), other(0)), touches(100, 150))
        for (i in 1..60) {
            tracker.step(scene(other(i), mine(i)))
            assertFalse("lost at $i", tracker.lost)
        }
        assertTrue("x ${tracker.x}", abs(tracker.x - mine(60).first) < 12)
    }

    @Test fun saysSoWhenThePlayerIsGone() {
        val tracker = Tracker(scene(100 to 150), touches(100, 150))
        repeat(40) { tracker.step(scene()) }
        assertTrue(tracker.lost)
    }

    @Test fun touchesMapThroughTheClipAndBack() {
        val clip = Clip("c", "f", Kind.VIDEO, 5_000, 0, 5_000, zoom = 2f, panX = 0.1f, panY = -0.2f)
        val (x, y) = clip.videoToCanvas(100, 0.3f, 0.7f, 1080, 1920, Ratio.WIDE)
        val (u, v) = clip.canvasToVideo(100, x, y, 1080, 1920, Ratio.WIDE)
        assertEquals(0.3f, u, 0.001f)
        assertEquals(0.7f, v, 0.001f)
    }

    @Test fun duplicatesAndMovesAFollowedLayerWhole() {
        val layer = Layer(
            "l", "f", Kind.IMAGE, 10, 10, 10_000, 0, 4_000, tracked = true,
            path = listOf(Key(0, 0.2f, 0.5f, 0.3f, 0f), Key(1_000, 0.4f, 0.5f, 0.3f, 0f)),
        )
        val moved = layer.place(1_000, 0.5f, 0.6f, 0.3f, 0f)
        assertEquals(2, moved.path.size)
        assertEquals(0.3f, moved.path[0].x, 0.001f)
        assertEquals(0.6f, moved.path[0].y, 0.001f)
        val two = Project("p", "t", listOf(Clip("c", "f", Kind.IMAGE, 30_000, 0, 5_000)), listOf(layer)).duplicateLayer("l", "m")
        assertEquals(listOf("l", "m"), two.layers.map { it.id })
        assertEquals(0.26f, two.layers[1].path[0].x, 0.001f)
    }
}
