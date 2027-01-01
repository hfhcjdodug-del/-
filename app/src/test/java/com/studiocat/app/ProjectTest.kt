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
}
