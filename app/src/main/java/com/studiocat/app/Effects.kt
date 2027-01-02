package com.studiocat.app

import kotlin.math.cos
import kotlin.math.exp

enum class ClipFilter(val label: String) {
    NONE("بدون"), MONO("أبيض وأسود"), SEPIA("قديم"), WARM("دافئ"), COOL("بارد"), VIVID("زاهي");

    /** A 4x5 matrix as Android's ColorMatrix takes it. No offsets, so black borders stay black. */
    fun matrix(): FloatArray {
        val r = when (this) {
            NONE -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
            MONO -> floatArrayOf(.299f, .587f, .114f, .299f, .587f, .114f, .299f, .587f, .114f)
            SEPIA -> floatArrayOf(.393f, .769f, .189f, .349f, .686f, .168f, .272f, .534f, .131f)
            WARM -> floatArrayOf(1.18f, 0f, 0f, 0f, 1.03f, 0f, 0f, 0f, .82f)
            COOL -> floatArrayOf(.84f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1.18f)
            VIVID -> floatArrayOf(1.37f, -.31f, -.06f, -.13f, 1.19f, -.06f, -.13f, -.31f, 1.44f)
        }
        return FloatArray(20) { i -> if (i % 5 < 3 && i < 15) r[i / 5 * 3 + i % 5] else if (i == 18) 1f else 0f }
    }
}

enum class ClipEffect(val label: String) {
    NONE("بدون"), ZOOM_IN("تقريب"), ZOOM_OUT("إبعاد"), SHAKE("اهتزاز"), BLUR("ضبابية")
}

/** An animation for appearing, and played backwards for leaving. [layerOnly] ones need the layer shader. */
enum class Entrance(val label: String, val layerOnly: Boolean = false, val ms: Long = ENTRANCE_MS) {
    NONE("بدون"), ROYAL("انبثاق فخم", true, 900), FADE("ظهور"), FROM_RIGHT("من اليمين"), FROM_LEFT("من اليسار"), FROM_BOTTOM("من الأسفل"),
    ZOOM("تكبير"), SPIN("دوران"),
    POP("انبثاق", true), FLASH("انبثاق لامع", true), GLOW("توهج", true), SHINE("لمعة", true),
}

const val ENTRANCE_MS = 600L

/** How something is moved from its resting place: [dx], [dy] are fractions of the canvas, y downwards. */
data class Pose(
    val dx: Float = 0f,
    val dy: Float = 0f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val alpha: Float = 1f,
    /** Light around and over the picture, 0..1. */
    val glow: Float = 0f,
    /** Where a band of light is on its way across, 0..1, or -1 without one. */
    val shine: Float = -1f,
)

/** The entrance at [t] milliseconds into something [length] long. */
fun Entrance.poseAt(t: Long, length: Long): Pose {
    val d = minOf(ms, length / 2).coerceAtLeast(1)
    if (this == Entrance.NONE || t >= d) return Pose()
    val p = (t.toFloat() / d).coerceIn(0f, 1f)
    val rest = (1 - p) * (1 - p) * (1 - p)
    return when (this) {
        Entrance.NONE -> Pose()
        // A soft spring: rises a little, swells past its size, settles, with light passing over it.
        Entrance.ROYAL -> Pose(
            dy = 0.05f * rest,
            scale = (1 - exp(-6f * p) * cos(9f * p)).coerceAtLeast(0.01f),
            alpha = minOf(1f, p * 4),
            glow = 0.9f * (1 - p) * (1 - p),
            shine = if (p < 0.35f) -1f else (p - 0.35f) / 0.65f,
        )
        Entrance.FADE -> Pose(alpha = p)
        Entrance.FROM_RIGHT -> Pose(dx = rest)
        Entrance.FROM_LEFT -> Pose(dx = -rest)
        Entrance.FROM_BOTTOM -> Pose(dy = rest)
        Entrance.ZOOM -> Pose(scale = 1 - 0.7f * rest, alpha = p)
        Entrance.SPIN -> Pose(scale = 1 - 0.7f * rest, rotation = -180f * rest, alpha = p)
        Entrance.POP -> Pose(scale = overshoot(p), alpha = minOf(1f, p * 3))
        Entrance.FLASH -> Pose(scale = overshoot(p), alpha = minOf(1f, p * 3), glow = 1 - p)
        Entrance.GLOW -> Pose(alpha = p, glow = kotlin.math.sin(p * Math.PI.toFloat()))
        Entrance.SHINE -> Pose(alpha = minOf(1f, p * 2), shine = p)
    }
}

/** Grows from nothing, past full size, and settles. */
private fun overshoot(p: Float): Float {
    val q = p - 1
    return (1 + 2.7f * q * q * q + 1.7f * q * q).coerceAtLeast(0.01f)
}

/** The clip's picture at [t] milliseconds into it. [blur] is a radius as a fraction of the canvas height. */
data class Look(val pose: Pose, val filter: ClipFilter, val blur: Float) {
    val plain: Boolean get() = pose == Pose() && filter == ClipFilter.NONE && blur == 0f
}

fun Clip.lookAt(t: Long): Look {
    val enter = entrance.poseAt(t, durationMs)
    val progress = (t.toFloat() / durationMs).coerceIn(0f, 1f)
    val move = when (effect) {
        ClipEffect.ZOOM_IN -> Pose(scale = 1 + 0.25f * progress)
        ClipEffect.ZOOM_OUT -> Pose(scale = 1.25f - 0.25f * progress)
        // Two unrelated speeds, so the shake does not look like a circle. Enlarged to hide the edges.
        ClipEffect.SHAKE -> Pose(
            dx = 0.012f * kotlin.math.sin(t * 0.071f), dy = 0.012f * kotlin.math.sin(t * 0.053f + 1f), scale = 1.05f,
        )
        else -> Pose()
    }
    val pose = enter.copy(
        dx = enter.dx + move.dx + panX, dy = enter.dy + move.dy + panY, scale = enter.scale * move.scale * zoom,
    )
    return Look(pose, filter, if (effect == ClipEffect.BLUR) 0.008f else 0f)
}
