package com.studiocat.app

const val MIN_CLIP_MS = 100L

enum class Kind { VIDEO, IMAGE, SVGA }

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

/** Chroma key settings. [color] is ARGB. */
data class Chroma(
    val enabled: Boolean = false,
    val color: Int = 0xFF00FF00.toInt(),
    val similarity: Float = 0.18f,
    val smoothness: Float = 0.08f,
    val spill: Float = 0.10f,
)

/**
 * A video or image drawn above the clips. [x], [y] are the centre as a fraction of the canvas
 * (origin top left); [scale] 1 means "fits the canvas"; [startMs] is a timeline position.
 */
data class Layer(
    val id: String,
    val file: String,
    val kind: Kind,
    val width: Int,
    val height: Int,
    val sourceMs: Long,
    val startMs: Long,
    val durationMs: Long,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val scale: Float = 0.6f,
    val rotation: Float = 0f,
    val chroma: Chroma = Chroma(),
) {
    fun visibleAt(ms: Long) = ms >= startMs && ms < startMs + durationMs

    /** Where a canvas point falls inside the layer (0..1 from its top left), or null if outside. */
    fun uvAt(canvasW: Int, canvasH: Int, px: Float, py: Float): Pair<Float, Float>? {
        val c = corners(canvasW, canvasH)
        fun along(to: Int): Float {
            val ex = c[to] - c[0]
            val ey = c[to + 1] - c[1]
            return ((px - c[0]) * ex + (py - c[1]) * ey) / (ex * ex + ey * ey)
        }
        val u = along(2)
        val v = along(4)
        return if (u in 0f..1f && v in 0f..1f) u to v else null
    }

    /** Corners (top left, top right, bottom left, bottom right) as x,y pairs in canvas pixels. */
    fun corners(canvasW: Int, canvasH: Int): FloatArray {
        val fit = minOf(canvasW.toFloat() / width, canvasH.toFloat() / height) * scale
        val hw = width * fit / 2
        val hh = height * fit / 2
        val rad = Math.toRadians(rotation.toDouble())
        val c = kotlin.math.cos(rad).toFloat()
        val s = kotlin.math.sin(rad).toFloat()
        val local = floatArrayOf(-hw, -hh, hw, -hh, -hw, hh, hw, hh)
        return FloatArray(8) { i ->
            val px = local[i - i % 2]
            val py = local[i - i % 2 + 1]
            if (i % 2 == 0) x * canvasW + px * c - py * s else y * canvasH + px * s + py * c
        }
    }
}

enum class Ratio(val width: Int, val height: Int, val label: String) {
    WIDE(1280, 720, "16:9"), TALL(720, 1280, "9:16"), SQUARE(720, 720, "1:1")
}

data class Project(
    val id: String,
    val name: String,
    val clips: List<Clip> = emptyList(),
    val layers: List<Layer> = emptyList(),
    val ratio: Ratio = Ratio.WIDE,
) {
    fun layer(id: String?) = layers.firstOrNull { it.id == id }
    fun replace(layer: Layer) = copy(layers = layers.map { if (it.id == layer.id) layer else it })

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
