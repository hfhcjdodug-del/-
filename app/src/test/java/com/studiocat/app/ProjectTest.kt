package com.studiocat.app

import org.junit.Assert.assertEquals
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

    @Test fun touchMapsIntoTheLayer() {
        val layer = Layer("l", "x", Kind.IMAGE, 100, 50, 1_000, 0, 1_000, scale = 0.5f)
        // On a 200 x 100 canvas the layer covers x 50..150, y 25..75.
        assertEquals(0.5f to 0.5f, layer.uvAt(200, 100, 100f, 50f))
        assertEquals(0f to 0f, layer.uvAt(200, 100, 50f, 25f))
        assertEquals(null, layer.uvAt(200, 100, 10f, 50f))
    }
}
