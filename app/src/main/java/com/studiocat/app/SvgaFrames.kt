package com.studiocat.app

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Process

/**
 * Preview engine: rasterises frames ahead of time on its own thread and keeps as many as the budget
 * allows. A short animation ends up fully cached (no more drawing); a long or large one keeps a window
 * ahead of the playhead. The caller never waits: it gets the newest frame that is ready.
 */
class SvgaFrames(private val movie: SvgaMovie, private val budgetBytes: Long, private val onReady: () -> Unit) {
    private val lock = Any()
    private val cache = HashMap<Int, Bitmap>()
    private var spare: Bitmap? = null
    private var wanted = 0
    private var side = 0
    private var busy = false
    private var closed = false
    private val thread = HandlerThread("svga-raster", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)

    val frames get() = movie.frames
    fun frameAt(ms: Long) = movie.frameAt(ms)
    fun cachedCount() = synchronized(lock) { cache.size }

    /** How many frames of the current size fit in the budget. */
    private fun capacity(w: Int, h: Int) = (budgetBytes / (w * h * 4L)).toInt().coerceIn(2, movie.frames.coerceAtLeast(2))

    private fun sizeFor(side: Int): Pair<Int, Int> {
        val f = side.toFloat() / maxOf(movie.width, movie.height)
        val scale = minOf(1f, f)
        return maxOf(1, (movie.width * scale).toInt()) to maxOf(1, (movie.height * scale).toInt())
    }

    /**
     * Asks for [frame] with its longer side about [maxSide] pixels and passes the best ready one to
     * [use]. The bitmap is only valid inside [use].
     */
    fun request(frame: Int, maxSide: Int, use: (Bitmap, Int) -> Unit) {
        synchronized(lock) {
            if (closed) return
            if (maxSide != side) {
                // Old sizes stay visible until the new ones arrive.
                val keep = best(frame)?.let { it to cache.getValue(it) }
                cache.clear()
                spare = null
                keep?.let { cache[it.first] = it.second }
                side = maxSide
            }
            wanted = frame
            best(frame)?.let { use(cache.getValue(it), it) }
            if (!busy) {
                busy = true
                handler.post(::work)
            }
        }
    }

    /** The cached frame at or just before [frame], going round the loop. */
    private fun best(frame: Int): Int? =
        if (frame in cache) frame else cache.keys.minByOrNull { Math.floorMod(frame - it, movie.frames) }

    private fun work() {
        val frame: Int
        val target: Bitmap
        synchronized(lock) {
            if (closed) return
            val (w, h) = sizeFor(side)
            val capacity = capacity(w, h)
            val next = (0 until capacity).map { (wanted + it) % movie.frames }
                .firstOrNull { cache[it].let { b -> b == null || b.width != w || b.height != h } }
            if (next == null) {
                busy = false
                return
            }
            frame = next
            // Evict the frame that will be needed again last: the one furthest ahead of the playhead.
            var reuse = spare
            spare = null
            cache.remove(frame)
            while (cache.size >= capacity) {
                val victim = cache.keys.maxByOrNull { Math.floorMod(it - wanted, movie.frames) } ?: break
                reuse = cache.remove(victim)
            }
            target = reuse?.takeIf { it.width == w && it.height == h }
                ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        movie.render(frame, target)
        var notify = false
        synchronized(lock) {
            if (closed) return
            if (target.width == sizeFor(side).first) {
                cache[frame] = target
                // Redraw when the frame on screen was still missing.
                notify = frame == wanted
            }
            handler.post(::work)
        }
        if (notify) onReady()
    }

    fun release() {
        synchronized(lock) {
            closed = true
            cache.clear()
            spare = null
        }
        thread.quitSafely()
    }

    companion object {
        /** Render sizes are stepped so that pinching does not redo the cache on every pixel. */
        fun previewSide(drawnPixels: Float): Int = intArrayOf(256, 384, 512, 640).firstOrNull { it >= drawnPixels * 0.9f } ?: 768
    }
}
