package com.studiocat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectTest {
    private val clip = Clip("a", "a.mp4", Kind.VIDEO, 10_000, 1_000, 9_000)
    private val project = Project("p", "test", listOf(clip))

    @Test fun splitKeepsDuration() {
        val s = project.split(0, 3_000, "b")
        assertEquals(listOf(1_000L to 4_000L, 4_000L to 9_000L), s.clips.map { it.startMs to it.endMs })
        assertEquals(project.durationMs, s.durationMs)
    }

    @Test fun splitAtEdgeIsIgnored() {
        assertEquals(project, project.split(0, 0, "b"))
        assertEquals(project, project.split(0, 7_999, "b"))
    }

    @Test fun trimIsClamped() {
        val t = project.trim(0, -5, 99_000).clips[0]
        assertEquals(0L to 10_000L, t.startMs to t.endMs)
    }

    @Test fun moveAndRemove() {
        val two = project.split(0, 3_000, "b")
        assertEquals(listOf("b", "a"), two.move(0, 1).clips.map { it.id })
        assertEquals(listOf("b"), two.remove(0).clips.map { it.id })
        assertEquals(two, two.move(0, -1))
    }

    private val still = Layer("l", "x", Kind.IMAGE, 100, 50, 1_000, 1_000, 2_000)

    @Test fun layerMovesSmoothlyBetweenKeyframes() {
        val layer = still.copy(path = listOf(Key(0, 0.2f, 0.2f, 0.5f, 0f), Key(1_000, 0.6f, 0.4f, 1f, 90f)))
        val mid = layer.at(1_500)
        assertEquals(0.4f, mid.x, 0.001f)
        assertEquals(0.3f, mid.y, 0.001f)
        assertEquals(0.75f, mid.scale, 0.001f)
        assertEquals(45f, mid.rotation, 0.001f)
        assertEquals(0.2f, layer.at(0).x, 0.001f)
        assertEquals(0.6f, layer.at(2_900).x, 0.001f)
    }

    @Test fun placingAfterTheFirstKeyframeAddsAnother() {
        assertEquals(0, still.place(1_200, 0.1f, 0.1f, 1f, 0f).path.size)
        val one = still.toggleKey(1_000)
        val two = one.place(1_500, 0.9f, 0.5f, 0.6f, 0f)
        assertEquals(listOf(0L, 500L), two.path.map { it.t })
        // Close to a keyframe changes it instead of adding one.
        assertEquals(listOf(0L, 500L), two.place(1_510, 0.8f, 0.5f, 0.6f, 0f).path.map { it.t })
        assertEquals(listOf(0L), two.toggleKey(1_500).path.map { it.t })
        // Removing the last one keeps the layer where it was.
        val none = two.toggleKey(1_000).toggleKey(1_500)
        assertEquals(0, none.path.size)
        assertEquals(0.9f, none.x, 0.001f)
    }

    @Test fun oneFrameLaterIsANewKeyframe() {
        val one = still.toggleKey(1_000)
        assertEquals(2, one.place(1_000 + FRAME_MS, 0.6f, 0.5f, 0.6f, 0f).path.size)
    }

    @Test fun layerAppearsAndLeavesWithItsEffects() {
        val layer = still.copy(entrance = Entrance.FLASH, exit = Entrance.FADE)
        assertEquals(1f, layer.posed(1_000).glow, 0.001f)
        assertEquals(0f, layer.posed(2_000).glow, 0.001f)
        assertEquals(1f, layer.posed(2_000).alpha, 0.001f)
        assertEquals(0.5f, layer.posed(2_700).alpha, 0.001f)
    }

    @Test fun exportSizesFollowTheRatio() {
        assertEquals(3840 to 2160, canvasSize(Ratio.WIDE, 2160))
        assertEquals(1440 to 2560, canvasSize(Ratio.TALL, 1440))
        assertEquals(1080 to 1080, canvasSize(Ratio.SQUARE, 1080))
    }

    @Test fun touchMapsIntoTheLayer() {
        val layer = Layer("l", "x", Kind.IMAGE, 100, 50, 1_000, 0, 1_000, scale = 0.5f)
        // On a 200 x 100 canvas the layer covers x 50..150, y 25..75.
        assertEquals(0.5f to 0.5f, layer.uvAt(200, 100, 100f, 50f))
        assertEquals(0f to 0f, layer.uvAt(200, 100, 50f, 25f))
        assertEquals(null, layer.uvAt(200, 100, 10f, 50f))
    }

    @Test fun musicFadesAndTrims() {
        val a = AudioTrack("m", "m", "song", 10_000, 0, volume = 0.8f, fadeInMs = 1_000, fadeOutMs = 2_000)
        assertEquals(0.4f, a.gainAt(500), 0.001f)
        assertEquals(0.8f, a.gainAt(5_000), 0.001f)
        assertEquals(0.4f, a.gainAt(9_000), 0.001f)
        // Cut short by the end of the video: the fade moves with it.
        assertEquals(0.4f, a.gainAt(3_000, 4_000), 0.001f)
        assertEquals(9_900L to 10_000L, a.trim(99_000, 1).let { it.fromMs to it.toMs })
    }

    @Test fun undoAndRedo() {
        val h = History(project)
        val a = project.copy(name = "a")
        h.commit(a)
        h.commit(a)
        assertEquals(project, h.undo())
        assertEquals(a, h.redo())
        h.undo()
        h.commit(project.copy(name = "b"))
        assertEquals(false, h.canRedo)
    }

    @Test fun splittingALayerAndASong() {
        val layer = Layer("l", "f", Kind.VIDEO, 10, 10, 10_000, 1_000, 4_000, entrance = Entrance.FADE,
            path = listOf(Key(0, 0f, 0f, 1f, 0f), Key(4_000, 1f, 1f, 1f, 0f)))
        val song = AudioTrack("m", "m", "s", 10_000, 500, fadeInMs = 100, fadeOutMs = 200)
        val p = project.copy(layers = listOf(layer), audios = listOf(song))
        val (a, b) = p.splitLayer("l", 2_000, "n").layers
        assertEquals(1_000L, a.durationMs)
        assertEquals(2_000L, b.startMs)
        assertEquals(1_000L, b.fromMs)
        assertEquals(Entrance.NONE, b.entrance)
        // Nothing jumps at the cut, and the end is where it was.
        assertEquals(0.25f, b.at(2_000).x, 0.001f)
        assertEquals(1f, b.at(5_000).x, 0.001f)
        val (c, d) = p.splitAudio("m", 1_500, "n").audios
        assertEquals(1_000L, c.toMs)
        assertEquals(1_000L, d.fromMs)
        assertEquals(0L, c.fadeOutMs)
        assertEquals(p, p.splitLayer("l", 1_000, "n"))
    }

    @Test fun entrancesEndAtRest() {
        Entrance.entries.forEach { assertEquals(Pose(), it.poseAt(it.ms, 5_000)) }
        assertEquals(1f, Entrance.FROM_RIGHT.poseAt(0, 5_000).dx, 0.001f)
        assertEquals(0f, Entrance.FADE.poseAt(0, 5_000).alpha, 0.001f)
    }

    @Test fun pinchingZoomsTowardsTheFingersAndStaysCovered() {
        val clip = Clip("a", "a", Kind.IMAGE, 1_000, 0, 1_000)
        // Pinching at the right edge keeps that edge under the fingers.
        val z = clip.zoomed(2f, 0.5f, 0f, 0f, 0f)
        assertEquals(2f, z.zoom, 0.001f)
        assertEquals(-0.5f, z.panX, 0.001f)
        assertEquals(0.5f, z.zoomed(1f, 0f, 0f, 9f, 0f).panX, 0.001f)
        assertEquals(clip, z.zoomed(0.1f, 0.5f, 0f, 0f, 0f))
    }

    @Test fun manyCutsPlayAsOneAndKeepTheirTimes() {
        var p = Project("p", "t", listOf(Clip("a", "f", Kind.VIDEO, 1_000_000, 0, 1_000_000)))
        for (i in 1..999) p = p.split(p.clips.lastIndex, 1_000, "c$i")
        assertEquals(1000, p.clips.size)
        assertEquals(1, p.playlist.size)
        assertEquals(1_000_000L, p.durationMs)
        assertEquals(500, p.indexAt(500_000))
        assertEquals(499, p.indexAt(499_999))
        // Removing a piece leaves a gap, so the file is read in two parts.
        val q = p.remove(10)
        assertEquals(2, q.playlist.size)
        assertEquals(11_000L, q.playlist[1].startMs)
    }

    @Test fun longVideosFitInOneFile() {
        val threeHours = 3 * 3_600_000L
        assertTrue(exportBytes(3840, 2160, threeHours) < 3_800_000_000L)
        assertEquals(bitrateFor(1280, 720), bitrateFor(1280, 720, 60_000))
        assertEquals("1:30:05.0", time(5_405_000))
        assertEquals("59:59.9", time(3_599_900))
    }
}
