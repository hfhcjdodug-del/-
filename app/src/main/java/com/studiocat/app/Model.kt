package com.studiocat.app

const val MIN_CLIP_MS = 100L
const val MAX_ZOOM = 6f

enum class Kind { VIDEO, IMAGE, SVGA }

/** [sourceMs] is the file's full length; [startMs] and [endMs] are the used range. */
data class Clip(
    val id: String,
    val file: String,
    val kind: Kind,
    val sourceMs: Long,
    val startMs: Long,
    val endMs: Long,
    val filter: ClipFilter = ClipFilter.NONE,
    val effect: ClipEffect = ClipEffect.NONE,
    val entrance: Entrance = Entrance.NONE,
    /** How far the user has zoomed into the picture, and where its centre moved to, as a fraction of the canvas. */
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    val durationMs: Long get() = endMs - startMs

    /**
     * A two finger gesture: zoom by [factor] around the point ([cx], [cy]), measured from the canvas centre,
     * then move by ([dx], [dy]). The picture always keeps covering the canvas.
     */
    fun zoomed(factor: Float, cx: Float, cy: Float, dx: Float, dy: Float): Clip {
        val z = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        val by = z / zoom
        val limit = (z - 1) / 2
        return copy(
            zoom = z,
            panX = (cx - (cx - panX) * by + dx).coerceIn(-limit, limit),
            panY = (cy - (cy - panY) * by + dy).coerceIn(-limit, limit),
        )
    }
}

/** Chroma key settings. [color] is ARGB. */
data class Chroma(
    val enabled: Boolean = false,
    val color: Int = 0xFF00FF00.toInt(),
    val similarity: Float = 0.18f,
    val smoothness: Float = 0.08f,
    val spill: Float = 0.10f,
)

/** A keyframe: where the layer is at [t], counted from the layer's start. */
data class Key(val t: Long, val x: Float, val y: Float, val scale: Float, val rotation: Float)

/** Edits closer than this to a keyframe change that keyframe. */
const val KEY_SNAP_MS = 15L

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
    val entrance: Entrance = Entrance.NONE,
    /** Where in the file the layer begins, set by splitting. */
    val fromMs: Long = 0,
    /** Only set on the copy that is drawn; not saved. */
    val alpha: Float = 1f,
    val exit: Entrance = Entrance.NONE,
    /** Like [alpha], only set on the drawn copy. */
    val glow: Float = 0f,
    val shine: Float = -1f,
    /** The path was made by following a person, [followX], [followY] away from them. */
    val tracked: Boolean = false,
    val followX: Float = 0f,
    val followY: Float = 0f,
) {
    /** The layer as drawn at [ms]: its place plus the appearing and leaving animations. */
    fun posed(ms: Long): Layer {
        val placed = at(ms)
        val a = entrance.poseAt(ms - startMs, durationMs)
        val b = exit.poseAt(startMs + durationMs - ms, durationMs)
        return placed.copy(
            x = placed.x + a.dx + b.dx, y = placed.y + a.dy + b.dy, scale = placed.scale * a.scale * b.scale,
            rotation = placed.rotation + a.rotation + b.rotation, alpha = a.alpha * b.alpha,
            glow = maxOf(a.glow, b.glow), shine = maxOf(a.shine, b.shine),
        )
    }

    /** The position in the file shown at timeline position [ms]. */
    fun mediaMs(ms: Long): Long = ms - startMs + fromMs

    /** The layer as placed at timeline position [ms], moving smoothly between keyframes. */
    fun at(ms: Long): Layer {
        if (path.isEmpty()) return this
        val t = ms - startMs
        val next = path.indexOfFirst { it.t > t }
        fun placed(k: Key) = copy(x = k.x, y = k.y, scale = k.scale, rotation = k.rotation)
        if (next == 0) return placed(path.first())
        if (next < 0) return placed(path.last())
        val a = path[next - 1]
        val b = path[next]
        val f = (t - a.t).toFloat() / (b.t - a.t)
        fun mix(from: Float, to: Float) = from + (to - from) * f
        return copy(x = mix(a.x, b.x), y = mix(a.y, b.y), scale = mix(a.scale, b.scale), rotation = mix(a.rotation, b.rotation))
    }

    /** The keyframe at timeline position [ms], or null. */
    fun keyAt(ms: Long): Key? =
        path.filter { kotlin.math.abs(it.t - (ms - startMs)) <= KEY_SNAP_MS }
            .minByOrNull { kotlin.math.abs(it.t - (ms - startMs)) }

    private fun withKey(ms: Long, x: Float, y: Float, scale: Float, rotation: Float): Layer {
        val old = keyAt(ms)
        val key = Key(old?.t ?: (ms - startMs).coerceAtLeast(0), x, y, scale, rotation)
        return copy(path = (path.filter { it != old } + key).sortedBy { it.t })
    }

    /** Places the layer at [ms]. Once it has a keyframe, placing it at a new time adds another. */
    fun place(ms: Long, x: Float, y: Float, scale: Float, rotation: Float): Layer = when {
        path.isEmpty() -> copy(x = x, y = y, scale = scale, rotation = rotation)
        tracked -> {
            // A followed layer is moved as a whole: it keeps following, from its new place.
            val seen = at(ms)
            shifted(x - seen.x, y - seen.y, scale / seen.scale, rotation - seen.rotation)
        }
        else -> withKey(ms, x, y, scale, rotation)
    }

    /** The layer and its whole path moved, sized and turned. */
    fun shifted(dx: Float, dy: Float, by: Float = 1f, turn: Float = 0f): Layer = copy(
        x = x + dx, y = y + dy, scale = scale * by, rotation = rotation + turn,
        followX = followX + dx, followY = followY + dy,
        path = path.map { it.copy(x = it.x + dx, y = it.y + dy, scale = it.scale * by, rotation = it.rotation + turn) },
    )

    /** Forgets the path, leaving the layer where it is seen at [ms]. */
    fun still(ms: Long): Layer = at(ms).copy(path = emptyList(), tracked = false, followX = 0f, followY = 0f)

    /** Adds a keyframe at [ms], or removes the one that is there. */
    fun toggleKey(ms: Long): Layer {
        val now = at(ms)
        val old = keyAt(ms) ?: return withKey(ms, now.x, now.y, now.scale, now.rotation)
        val left = path.filter { it != old }
        // Without keyframes the layer stays where it was just seen.
        return if (left.isEmpty()) now.copy(path = left) else copy(path = left)
    }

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

/** An MP4 past 4 GB cannot be written on many phones, so long videos are given fewer bits a second. */
private const val MOST_FILE_BYTES = 3_700_000_000L
private const val SOUND_BITRATE = 128_000L

fun bitrateFor(width: Int, height: Int, durationMs: Long = 0): Int {
    val wanted = (width.toLong() * height * 30 * 14 / 100).coerceIn(4_000_000L, 60_000_000L)
    if (durationMs <= 0) return wanted.toInt()
    val fits = MOST_FILE_BYTES * 8 * 1000 / durationMs - SOUND_BITRATE
    return minOf(wanted, fits).coerceAtLeast(1_000_000L).toInt()
}

/** About how large the exported file will be. */
fun exportBytes(width: Int, height: Int, durationMs: Long): Long =
    (bitrateFor(width, height, durationMs) + SOUND_BITRATE) * durationMs / 8000

/** The file is written inside the app and then copied to the gallery, so both must fit at once. */
fun spaceForExport(width: Int, height: Int, durationMs: Long): Long =
    exportBytes(width, height, durationMs) * 2 + 200L * 1024 * 1024

/** Music placed at [startMs] on the timeline, playing the part of the file from [fromMs] to [toMs]. */
data class AudioTrack(
    val id: String,
    val file: String,
    val name: String,
    val sourceMs: Long,
    val startMs: Long,
    val fromMs: Long = 0,
    val toMs: Long = sourceMs,
    val volume: Float = 1f,
    val fadeInMs: Long = 0,
    val fadeOutMs: Long = 0,
) {
    val durationMs: Long get() = toMs - fromMs

    fun trim(from: Long, to: Long): AudioTrack {
        val f = from.coerceIn(0, maxOf(0, sourceMs - MIN_CLIP_MS))
        return copy(fromMs = f, toMs = to.coerceIn(f + MIN_CLIP_MS, maxOf(f + MIN_CLIP_MS, sourceMs)))
    }

    /** Volume at [t] milliseconds into the track. [endMs] is where it is cut short, if the video ends first. */
    fun gainAt(t: Long, endMs: Long = durationMs): Float {
        var g = volume
        if (fadeInMs > 0) g *= (t.toFloat() / fadeInMs).coerceIn(0f, 1f)
        if (fadeOutMs > 0) g *= ((endMs - t).toFloat() / fadeOutMs).coerceIn(0f, 1f)
        return g
    }
}

/** Undo and redo over whole project states, which are small immutable values. */
class History(initial: Project, private val limit: Int = 60) {
    private val past = ArrayDeque<Project>()
    private val future = ArrayDeque<Project>()
    var current = initial
        private set

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun commit(p: Project) {
        if (p == current) return
        past.addLast(current)
        if (past.size > limit) past.removeFirst()
        future.clear()
        current = p
    }

    fun undo(): Project {
        past.removeLastOrNull()?.let { future.addLast(current); current = it }
        return current
    }

    fun redo(): Project {
        future.removeLastOrNull()?.let { past.addLast(current); current = it }
        return current
    }
}

data class Project(
    val id: String,
    val name: String,
    val clips: List<Clip> = emptyList(),
    val layers: List<Layer> = emptyList(),
    val ratio: Ratio = Ratio.WIDE,
    val audios: List<AudioTrack> = emptyList(),
    val videoVolume: Float = 1f,
) {
    fun replace(track: AudioTrack) = copy(audios = audios.map { if (it.id == track.id) track else it })
    fun layer(id: String?) = layers.firstOrNull { it.id == id }
    fun replace(layer: Layer) = copy(layers = layers.map { if (it.id == layer.id) layer else it })

    /** Where each clip begins, and after the last one the total length. Kept so that 1000 clips cost nothing. */
    private val offsets: LongArray by lazy {
        LongArray(clips.size + 1).also { for (i in clips.indices) it[i + 1] = it[i] + clips[i].durationMs }
    }

    val durationMs: Long get() = offsets[clips.size]

    /** Timeline position where clip [index] begins. */
    fun offsetOf(index: Int): Long = offsets[index.coerceIn(0, clips.size)]

    /** The clip showing at [ms] (the last one past the end), or -1 without clips. */
    fun indexAt(ms: Long): Int {
        var low = 0
        var high = clips.lastIndex
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (offsets[middle] <= ms) low = middle else high = middle - 1
        }
        return if (clips.isEmpty()) -1 else low
    }

    /**
     * What the player and the exporter read: neighbouring pieces that continue each other in the file are
     * joined again, so cutting a video into many pieces does not open it many times. Times are unchanged.
     */
    val playlist: List<Clip> by lazy {
        val out = ArrayList<Clip>()
        for (c in clips) {
            val last = out.lastOrNull()
            if (last != null && c.kind == Kind.VIDEO && last.file == c.file && last.endMs == c.startMs) {
                out[out.lastIndex] = last.copy(endMs = c.endMs)
            } else {
                out.add(c)
            }
        }
        out
    }

    /** Splits clip [index] at [atMs] (relative to the clip). Returns this if a half would be too short. */
    fun split(index: Int, atMs: Long, newId: String): Project {
        val c = clips.getOrNull(index) ?: return this
        if (atMs < MIN_CLIP_MS || c.durationMs - atMs < MIN_CLIP_MS) return this
        val cut = c.startMs + atMs
        val list = clips.toMutableList()
        list[index] = c.copy(endMs = cut)
        list.add(index + 1, c.copy(id = newId, startMs = cut, entrance = Entrance.NONE))
        return copy(clips = list)
    }

    /** The clip showing at timeline position [ms], with the time into it. */
    fun clipAt(ms: Long): Pair<Clip, Long>? {
        val i = indexAt(ms)
        return if (i < 0) null else clips[i] to (ms - offsets[i]).coerceIn(0, clips[i].durationMs)
    }

    /** Cuts a layer in two at timeline position [atMs]. Returns this if a half would be too short. */
    fun splitLayer(id: String, atMs: Long, newId: String): Project {
        val l = layer(id) ?: return this
        val cut = atMs - l.startMs
        if (cut < MIN_CLIP_MS || l.durationMs - cut < MIN_CLIP_MS) return this
        var before = l.path
        var after = l.path
        if (l.path.isNotEmpty()) {
            // Both halves keep the position seen at the cut.
            val seen = l.at(atMs)
            fun key(t: Long) = Key(t, seen.x, seen.y, seen.scale, seen.rotation)
            before = l.path.filter { it.t < cut } + key(cut)
            after = listOf(key(0)) + l.path.filter { it.t > cut }.map { it.copy(t = it.t - cut) }
        }
        val first = l.copy(durationMs = cut, path = before, exit = Entrance.NONE)
        val second = l.copy(
            id = newId, startMs = atMs, durationMs = l.durationMs - cut, path = after,
            entrance = Entrance.NONE, fromMs = if (l.kind == Kind.IMAGE) 0 else l.fromMs + cut,
        )
        return copy(layers = layers.flatMap { if (it.id == id) listOf(first, second) else listOf(it) })
    }

    /** A copy of a layer, drawn above it: moved a little aside, or at [atMs] on the timeline in the same place. */
    fun duplicateLayer(id: String, newId: String, atMs: Long? = null): Project {
        val l = layer(id) ?: return this
        val copy = if (atMs == null) l.shifted(0.06f, 0.06f).copy(id = newId) else
            l.copy(id = newId, startMs = atMs.coerceIn(0, maxOf(0, durationMs - MIN_CLIP_MS)))
        return copy(layers = layers.flatMap { if (it.id == id) listOf(it, copy) else listOf(it) })
    }

    /** Cuts a song in two at timeline position [atMs]. */
    fun splitAudio(id: String, atMs: Long, newId: String): Project {
        val a = audios.firstOrNull { it.id == id } ?: return this
        val cut = atMs - a.startMs
        if (cut < MIN_CLIP_MS || a.durationMs - cut < MIN_CLIP_MS) return this
        val first = a.copy(toMs = a.fromMs + cut, fadeOutMs = 0)
        val second = a.copy(id = newId, startMs = atMs, fromMs = a.fromMs + cut, fadeInMs = 0)
        return copy(audios = audios.flatMap { if (it.id == id) listOf(first, second) else listOf(it) })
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
