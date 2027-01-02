package com.studiocat.app

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

const val IMAGE_DEFAULT_MS = 3_000L
const val IMAGE_MAX_MS = 30_000L
/** Left free after importing, for saving and exporting. */
private const val SPARE_BYTES = 200L * 1024 * 1024

class NoSpaceException : Exception()

/** Projects and their media live in app-private storage, so they survive offline and source deletion. */
class Store(private val context: Context) {
    private val root = File(context.filesDir, "projects").apply { mkdirs() }

    fun dir(id: String) = File(root, id).apply { mkdirs() }
    fun media(projectId: String, clip: Clip) = File(dir(projectId), clip.file)
    fun media(projectId: String, layer: Layer) = File(dir(projectId), layer.file)

    fun list(): List<Project> = root.listFiles().orEmpty()
        .sortedByDescending { File(it, "project.json").lastModified() }
        .mapNotNull { load(it.name) }

    fun create(name: String) = Project(UUID.randomUUID().toString(), name).also { save(it) }

    fun delete(id: String) {
        File(root, id).deleteRecursively()
    }

    fun save(p: Project) {
        val clips = JSONArray()
        p.clips.forEach {
            clips.put(
                JSONObject().put("id", it.id).put("file", it.file).put("kind", it.kind.name)
                    .put("source", it.sourceMs).put("start", it.startMs).put("end", it.endMs)
                    .put("filter", it.filter.name).put("effect", it.effect.name).put("entrance", it.entrance.name)
                    .put("zoom", it.zoom.toDouble()).put("panX", it.panX.toDouble()).put("panY", it.panY.toDouble()),
            )
        }
        val layers = JSONArray()
        p.layers.forEach {
            layers.put(
                JSONObject().put("id", it.id).put("file", it.file).put("kind", it.kind.name)
                    .put("w", it.width).put("h", it.height).put("source", it.sourceMs)
                    .put("start", it.startMs).put("duration", it.durationMs)
                    .put("x", it.x.toDouble()).put("y", it.y.toDouble())
                    .put("scale", it.scale.toDouble()).put("rotation", it.rotation.toDouble())
                    .put("key", it.chroma.enabled).put("color", it.chroma.color)
                    .put("similarity", it.chroma.similarity.toDouble())
                    .put("smoothness", it.chroma.smoothness.toDouble())
                    .put("spill", it.chroma.spill.toDouble())
                    .put("entrance", it.entrance.name).put("exit", it.exit.name).put("from", it.fromMs)
                    .put("tracked", it.tracked).put("followX", it.followX.toDouble()).put("followY", it.followY.toDouble())
                    .put("path", JSONArray().also { a ->
                        it.path.forEach { k -> a.put(JSONArray().put(k.t).put(k.x.toDouble()).put(k.y.toDouble()).put(k.scale.toDouble()).put(k.rotation.toDouble())) }
                    }),
            )
        }
        val audios = JSONArray()
        p.audios.forEach {
            audios.put(
                JSONObject().put("id", it.id).put("file", it.file).put("name", it.name)
                    .put("source", it.sourceMs).put("start", it.startMs).put("from", it.fromMs).put("to", it.toMs)
                    .put("volume", it.volume.toDouble()).put("fadeIn", it.fadeInMs).put("fadeOut", it.fadeOutMs),
            )
        }
        val bytes = JSONObject().put("name", p.name).put("ratio", p.ratio.name)
            .put("audios", audios).put("videoVolume", p.videoVolume.toDouble())
            .put("clips", clips).put("layers", layers).toString().toByteArray()
        val atomic = AtomicFile(File(dir(p.id), "project.json"))
        val out = atomic.startWrite()
        try {
            out.write(bytes)
            atomic.finishWrite(out)
        } catch (e: Exception) {
            atomic.failWrite(out)
            throw e
        }
    }

    fun load(id: String): Project? = runCatching {
        val json = JSONObject(AtomicFile(File(File(root, id), "project.json")).readFully().decodeToString())
        val a = json.getJSONArray("clips")
        val clips = (0 until a.length()).map { i ->
            val c = a.getJSONObject(i)
            Clip(
                c.getString("id"), c.getString("file"), Kind.valueOf(c.getString("kind")),
                c.getLong("source"), c.getLong("start"), c.getLong("end"),
                ClipFilter.valueOf(c.optString("filter", "NONE")), ClipEffect.valueOf(c.optString("effect", "NONE")),
                Entrance.valueOf(c.optString("entrance", "NONE")),
                c.optDouble("zoom", 1.0).toFloat(), c.optDouble("panX", 0.0).toFloat(), c.optDouble("panY", 0.0).toFloat(),
            )
        }
        val l = json.optJSONArray("layers") ?: JSONArray()
        val layers = (0 until l.length()).map { i ->
            val o = l.getJSONObject(i)
            fun f(key: String) = o.getDouble(key).toFloat()
            Layer(
                o.getString("id"), o.getString("file"), Kind.valueOf(o.getString("kind")),
                o.getInt("w"), o.getInt("h"), o.getLong("source"), o.getLong("start"), o.getLong("duration"),
                f("x"), f("y"), f("scale"), f("rotation"),
                Chroma(o.getBoolean("key"), o.getInt("color"), f("similarity"), f("smoothness"), f("spill")),
                o.optJSONArray("path")?.let { a ->
                    (0 until a.length()).map { j ->
                        val k = a.getJSONArray(j)
                        Key(
                            k.getLong(0), k.getDouble(1).toFloat(), k.getDouble(2).toFloat(),
                            k.optDouble(3, f("scale").toDouble()).toFloat(), k.optDouble(4, f("rotation").toDouble()).toFloat(),
                        )
                    }
                }.orEmpty(),
                Entrance.valueOf(o.optString("entrance", "NONE")), o.optLong("from"),
                exit = Entrance.valueOf(o.optString("exit", "NONE")),
                tracked = o.optBoolean("tracked"),
                followX = o.optDouble("followX", 0.0).toFloat(), followY = o.optDouble("followY", 0.0).toFloat(),
            )
        }
        val m = json.optJSONArray("audios") ?: JSONArray()
        val audios = (0 until m.length()).map { i ->
            val o = m.getJSONObject(i)
            AudioTrack(
                o.getString("id"), o.getString("file"), o.getString("name"), o.getLong("source"),
                o.getLong("start"), o.getLong("from"), o.getLong("to"), o.getDouble("volume").toFloat(),
                o.getLong("fadeIn"), o.getLong("fadeOut"),
            )
        }
        Project(
            id, json.getString("name"), clips, layers, Ratio.valueOf(json.optString("ratio", Ratio.WIDE.name)),
            audios, json.optDouble("videoVolume", 1.0).toFloat(),
        )
    }.getOrNull()

    /** Copies a picked video or image into the project. Returns null if it cannot be read. */
    fun import(projectId: String, uri: Uri, onProgress: (Int) -> Unit = {}): Clip? {
        val mime = context.contentResolver.getType(uri) ?: return null
        val kind = when {
            mime.startsWith("video/") -> Kind.VIDEO
            mime.startsWith("image/") -> Kind.IMAGE
            else -> return null
        }
        val id = UUID.randomUUID().toString()
        val ext = mime.substringAfter('/').filter { it.isLetterOrDigit() }.take(5)
        val file = File(dir(projectId), "$id.$ext")
        val size = runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")!!.use { it.statSize }
        }.getOrDefault(-1)
        if (size > dir(projectId).usableSpace - SPARE_BYTES) throw NoSpaceException()
        return runCatching {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 20)
                    var done = 0L
                    var shown = -1
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        val percent = if (size > 0) (done * 100 / size).toInt().coerceAtMost(100) else 0
                        if (percent != shown) { shown = percent; onProgress(percent) }
                    }
                }
            }
            clipOf(file, id, kind)
        }.onFailure { file.delete() }.getOrNull()
    }
}

private fun clipOf(file: File, id: String, kind: Kind): Clip = if (kind == Kind.IMAGE) {
    Clip(id, file.name, kind, IMAGE_MAX_MS, 0, IMAGE_DEFAULT_MS)
} else {
    val ms = videoDurationMs(file)
    require(ms >= MIN_CLIP_MS)
    Clip(id, file.name, kind, ms, 0, ms)
}

/** A video that was written straight into the project folder, named after its id. */
fun Store.adopt(file: File): Clip? =
    runCatching { clipOf(file, file.nameWithoutExtension, Kind.VIDEO) }.onFailure { file.delete() }.getOrNull()

/** The shorter side of the sharpest clip on the main track, for "original quality" export. */
fun Store.sourceSide(project: Project): Int {
    val sides = project.clips.distinctBy { it.file }.mapNotNull { clip ->
        runCatching {
            val file = media(project.id, clip)
            if (clip.kind == Kind.IMAGE) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                minOf(bounds.outWidth, bounds.outHeight)
            } else {
                mediaSize(file, clip.kind).let { (w, h) -> minOf(w, h) }
            }
        }.getOrNull()
    }
    return (sides.maxOrNull() ?: 1080).coerceIn(360, 2160)
}

/** Turns an imported file into a layer starting at [atMs]. */
fun Store.layerOf(projectId: String, clip: Clip, atMs: Long): Layer? {
    val file = media(projectId, clip)
    return runCatching {
        val (w, h) = mediaSize(file, clip.kind)
        require(w > 0 && h > 0)
        val duration = if (clip.kind == Kind.IMAGE) IMAGE_DEFAULT_MS else clip.sourceMs
        Layer(clip.id, clip.file, clip.kind, w, h, clip.sourceMs, atMs, duration)
    }.onFailure { file.delete() }.getOrNull()
}

/** Copies an SVGA animation into the project as a layer. Returns null if it cannot be read. */
fun Store.importSvga(projectId: String, uri: Uri, atMs: Long, resolver: ContentResolver): Layer? {
    val id = UUID.randomUUID().toString()
    val file = File(dir(projectId), "$id.svga")
    return runCatching {
        resolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        val movie = SvgaMovie.load(file)
        Layer(id, file.name, Kind.SVGA, movie.width, movie.height, movie.durationMs, atMs, movie.durationMs, scale = 1f)
    }.onFailure { file.delete() }.getOrNull()
}

fun Store.media(projectId: String, track: AudioTrack) = File(dir(projectId), track.file)

/** Copies a song into the project. Returns null if it has no readable audio. */
fun Store.importAudio(projectId: String, uri: Uri, atMs: Long, resolver: ContentResolver): AudioTrack? {
    val id = UUID.randomUUID().toString()
    val file = File(dir(projectId), "$id.audio")
    return runCatching {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "موسيقى"
        resolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        val ms = videoDurationMs(file)
        require(ms >= MIN_CLIP_MS)
        AudioTrack(id, file.name, name, ms, atMs)
    }.onFailure { file.delete() }.getOrNull()
}

/** The layer's own picture at [atMs] into it, used by the eyedropper. */
fun layerFrame(file: File, kind: Kind, atMs: Long): Bitmap? = when (kind) {
    Kind.IMAGE -> loadImage(file, 720)
    Kind.SVGA -> SvgaMovie.load(file).let { movie ->
        Bitmap.createBitmap(movie.width, movie.height, Bitmap.Config.ARGB_8888)
            .also { movie.render(movie.frameAt(atMs), it) }
    }
    Kind.VIDEO -> {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.path)
            r.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
        } finally {
            r.release()
        }
    }
}

/** Upright decoding (honours EXIF), capped so a large photo does not exhaust memory. */
fun loadImage(file: File, maxSide: Int = 1280): Bitmap {
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val side = maxOf(info.size.width, info.size.height)
            if (side > maxSide) {
                decoder.setTargetSize(info.size.width * maxSide / side, info.size.height * maxSide / side)
            }
        }
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })!!
}

private fun mediaSize(file: File, kind: Kind): Pair<Int, Int> {
    if (kind == Kind.IMAGE) return loadImage(file).let { it.width to it.height }
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(file.path)
        fun meta(key: Int) = r.extractMetadata(key)?.toInt() ?: 0
        val w = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val h = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        if (meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0) h to w else w to h
    } finally {
        r.release()
    }
}

fun videoDurationMs(file: File): Long {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(file.path)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0
    } finally {
        r.release()
    }
}
