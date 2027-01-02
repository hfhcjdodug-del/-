package com.studiocat.app

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** An upright picture as brightness and two colour planes of the same size. */
class Picture(val width: Int, val height: Int, val y: ByteArray, val cb: ByteArray, val cr: ByteArray)

private const val COLS = 16
private const val ROWS = 24
/** Mean difference per sample above which the player is not where we think. */
private const val LOST_COST = 30f
private const val LOST_FRAMES = 15

/**
 * Follows one person through a video, starting from a few touches on them. The touches say which parts of
 * the box around them are the person (the rest is ground or crowd and counts for little). Each frame the
 * look is searched for only near where the movement so far says it should be, so the mark cannot jump to
 * somebody else across the screen; when others nearby look the same, the movement decides.
 */
class Tracker(first: Picture, points: List<Pair<Float, Float>>) {
    var x: Float
        private set
    var y: Float
        private set
    /** True once the person has been out of sight too long to go on. */
    var lost = false
        private set
    /** True while the person is where the picture says, not merely where they should be by now. */
    var sure = true
        private set

    private var vx = 0f
    private var vy = 0f
    private var size = 1f
    private var missed = 0
    private val halfW: Float
    private val halfH: Float
    private val offX = FloatArray(COLS * ROWS)
    private val offY = FloatArray(COLS * ROWS)
    private val weight = FloatArray(COLS * ROWS)
    private val original = FloatArray(COLS * ROWS * 3)
    private val recent: FloatArray
    private val seen = FloatArray(COLS * ROWS * 3)

    init {
        require(points.isNotEmpty())
        val long = max(first.width, first.height).toFloat()
        val left = points.minOf { it.first }
        val right = points.maxOf { it.first }
        val top = points.minOf { it.second }
        val bottom = points.maxOf { it.second }
        x = (left + right) / 2
        y = (top + bottom) / 2
        halfW = max((right - left) / 2 * 1.3f, long * 0.025f)
        halfH = max((bottom - top) / 2 * 1.2f, long * 0.045f)
        val reach = max(halfW * 0.6f, long * 0.015f)
        var total = 0f
        for (i in offX.indices) {
            offX[i] = ((i % COLS + 0.5f) / COLS * 2 - 1) * halfW
            offY[i] = ((i / COLS + 0.5f) / ROWS * 2 - 1) * halfH
            // Near a touch, or on the lines between touches, is surely the person.
            var near = Float.MAX_VALUE
            for (a in points.indices) {
                for (b in a until points.size) {
                    near = min(near, distanceToLine(x + offX[i], y + offY[i], points[a], points[b]))
                }
            }
            weight[i] = exp(-near * near / (2 * reach * reach)) + 0.08f
            total += weight[i]
        }
        for (i in weight.indices) weight[i] /= total
        sample(first, x, y, 1f, original)
        recent = original.copyOf()
    }

    private fun distanceToLine(px: Float, py: Float, a: Pair<Float, Float>, b: Pair<Float, Float>): Float {
        val dx = b.first - a.first
        val dy = b.second - a.second
        val len = dx * dx + dy * dy
        val t = if (len == 0f) 0f else (((px - a.first) * dx + (py - a.second) * dy) / len).coerceIn(0f, 1f)
        return hypot(px - a.first - t * dx, py - a.second - t * dy)
    }

    private fun sample(p: Picture, cx: Float, cy: Float, scale: Float, into: FloatArray) {
        var mean = 0f
        for (i in offX.indices) {
            val px = (cx + offX[i] * scale).roundToInt().coerceIn(0, p.width - 1)
            val py = (cy + offY[i] * scale).roundToInt().coerceIn(0, p.height - 1)
            val at = py * p.width + px
            val light = (p.y[at].toInt() and 255).toFloat()
            into[i * 3] = light
            into[i * 3 + 1] = (p.cb[at].toInt() and 255).toFloat()
            into[i * 3 + 2] = (p.cr[at].toInt() and 255).toFloat()
            mean += light * weight[i]
        }
        // Brightness is kept relative, so a shadow does not lose the player.
        for (i in offX.indices) into[i * 3] -= mean
    }

    private fun difference(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in offX.indices) {
            val j = i * 3
            sum += weight[i] * (abs(a[j] - b[j]) * 0.5f + abs(a[j + 1] - b[j + 1]) + abs(a[j + 2] - b[j + 2]))
        }
        return sum
    }

    private fun cost(p: Picture, cx: Float, cy: Float, scale: Float): Float {
        sample(p, cx, cy, scale, seen)
        return difference(seen, recent) * 0.6f + difference(seen, original) * 0.4f
    }

    /** Moves to the next frame. */
    fun step(p: Picture) {
        if (lost) return
        val guessX = x + vx
        val guessY = y + vy
        val long = max(p.width, p.height).toFloat()
        // Wider while searching for someone who went out of sight.
        val radius = (max(halfW * 1.2f, long * 0.035f) * (1 + missed * 0.12f)).roundToInt()
        val stride = max(2, (halfW / 6).roundToInt())
        var best = Float.MAX_VALUE
        var bestX = guessX
        var bestY = guessY
        fun consider(cx: Float, cy: Float) {
            if (cx < 0 || cy < 0 || cx >= p.width || cy >= p.height) return
            // Of two places that look alike, the one that agrees with the movement wins.
            val score = cost(p, cx, cy, size) + 14f * hypot(cx - guessX, cy - guessY) / radius
            if (score < best) {
                best = score
                bestX = cx
                bestY = cy
            }
        }
        var dy = -radius
        while (dy <= radius) {
            var dx = -radius
            while (dx <= radius) {
                consider(guessX + dx, guessY + dy)
                dx += stride
            }
            dy += stride
        }
        val coarseX = bestX
        val coarseY = bestY
        for (ry in -stride + 1 until stride) for (rx in -stride + 1 until stride) consider(coarseX + rx, coarseY + ry)

        val found = cost(p, bestX, bestY, size)
        if (found > LOST_COST) {
            sure = false
            if (++missed > LOST_FRAMES) {
                lost = true
                return
            }
            // Behind somebody: carry on the same way until seen again.
            vx *= 0.9f
            vy *= 0.9f
            x = (x + vx).coerceIn(0f, p.width - 1f)
            y = (y + vy).coerceIn(0f, p.height - 1f)
            return
        }
        sure = true
        val back = missed
        missed = 0
        if (back == 0) {
            vx = vx * 0.6f + (bestX - x) * 0.4f
            vy = vy * 0.6f + (bestY - y) * 0.4f
        }
        x = bestX
        y = bestY
        // Nearer to or farther from the camera.
        var chosen = size
        var lowest = found - 0.4f
        for (s in floatArrayOf(size * 0.97f, size * 1.03f)) {
            if (s < 0.5f || s > 2f) continue
            val c = cost(p, x, y, s)
            if (c < lowest) {
                lowest = c
                chosen = s
            }
        }
        size = chosen
        // Learn how the player looks now (turning, running), but only from clear sightings.
        if (found < LOST_COST * 0.6f) {
            sample(p, x, y, size, seen)
            for (i in recent.indices) recent[i] = recent[i] * 0.88f + seen[i] * 0.12f
        }
    }
}
