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

/** One recorded finger position; [t] counts from the layer's start. */
data class Key(val t: Long, val x: Float, val y: Float)

/** A fresh recording replaces the part of the old path that it covers. */
fun mergePath(old: List<Key>, new: List<Key>): List<Key> =
    if (new.isEmpty()) old
    else old.filter { it.t < new.first().t } + new + old.filter { it.t > new.last().t }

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
    val path: List<Key> = emptyList(),
) {
    /** The layer as placed at timeline position [ms], following the recorded path if there is one. */
    fun at(ms: Long): Layer {
        if (path.isEmpty()) return this
        val t = ms - startMs
        val next = path.indexOfFirst { it.t > t }
        if (next == 0) return copy(x = path[0].x, y = path[0].y)
        if (next < 0) return copy(x = path.last().x, y = path.last().y)
        val a = path[next - 1]
        val b = path[next]
        val f = (t - a.t).toFloat() / (b.t - a.t)
        return copy(x = a.x + (b.x - a.x) * f, y = a.y + (b.y - a.y) * f)
    }

    /** Moves the layer together with its whole path. */
    fun moved(dx: Float, dy: Float) =
        copy(x = x + dx, y = y + dy, path = path.map { Key(it.t, it.x + dx, it.y + dy) })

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

/** Export sizes, named by the length of the shorter side. ORIGINAL follows the imported clips. */
enum class Quality(val label: String, val side: Int?) {
    ORIGINAL("نفس جودة المقطع الأساسية", null), FHD("1080p", 1080), QHD("2K", 1440), UHD("4K", 2160)
}

/** Even width and height, as video encoders require. */
fun canvasSize(ratio: Ratio, side: Int): Pair<Int, Int> {
    val short = minOf(ratio.width, ratio.height)
    fun even(v: Int) = (v * side / short) / 2 * 2
    return even(ratio.width) to even(ratio.height)
}

fun bitrateFor(width: Int, height: Int): Int =
    (width.toLong() * height * 30 * 14 / 100).coerceIn(4_000_000L, 60_000_000L).toInt()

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
