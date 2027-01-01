package com.studiocat.app

const val MIN_CLIP_MS = 100L

enum class Kind { VIDEO, IMAGE }

/** [sourceMs] is the file's full length; [startMs] and [endMs] are the used range. */
data class Clip(
    val id: String,
    val file: String,
    val kind: Kind,
    val sourceMs: Long,
    val startMs: Long,
    val endMs: Long,
) {
    val durationMs: Long get() = endMs - startMs
}

data class Project(val id: String, val name: String, val clips: List<Clip> = emptyList()) {
    val durationMs: Long get() = clips.sumOf { it.durationMs }

    /** Timeline position where clip [index] begins. */
    fun offsetOf(index: Int): Long = clips.take(index).sumOf { it.durationMs }

    /** Splits clip [index] at [atMs] (relative to the clip). Returns this if a half would be too short. */
    fun split(index: Int, atMs: Long, newId: String): Project {
        val c = clips.getOrNull(index) ?: return this
        if (atMs < MIN_CLIP_MS || c.durationMs - atMs < MIN_CLIP_MS) return this
        val cut = c.startMs + atMs
        val list = clips.toMutableList()
        list[index] = c.copy(endMs = cut)
        list.add(index + 1, c.copy(id = newId, startMs = cut))
        return copy(clips = list)
    }

    fun trim(index: Int, startMs: Long, endMs: Long): Project {
        val c = clips.getOrNull(index) ?: return this
        val s = startMs.coerceIn(0, c.sourceMs - MIN_CLIP_MS)
        val e = endMs.coerceIn(s + MIN_CLIP_MS, c.sourceMs)
        return copy(clips = clips.toMutableList().also { it[index] = c.copy(startMs = s, endMs = e) })
    }

    fun remove(index: Int): Project =
        if (index !in clips.indices) this else copy(clips = clips.filterIndexed { i, _ -> i != index })

    fun move(index: Int, by: Int): Project {
        val to = index + by
        if (index !in clips.indices || to !in clips.indices) return this
        return copy(clips = clips.toMutableList().also { it.add(to, it.removeAt(index)) })
    }
}
