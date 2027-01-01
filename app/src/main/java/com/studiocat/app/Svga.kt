package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Inflater
import java.util.zip.ZipFile

/*
 * SVGA reader and renderer following https://github.com/svga/SVGA-Format (movie.proto).
 * 2.x files are zlib-compressed protobuf; 1.x files are zips with movie.spec (JSON) or movie.binary.
 * The official Android player is archived, and export needs frames on demand, hence our own.
 * Audio inside SVGA files is ignored.
 */

private class Style(
    val fill: Int?, val stroke: Int?, val width: Float, val cap: Int, val join: Int,
    val miter: Float, val dash: FloatArray?,
)

private class Shape(val path: Path, val style: Style, val matrix: Matrix)

private class Frame(
    val alpha: Float, val w: Float, val h: Float, val matrix: Matrix,
    val clip: Path?, var shapes: List<Shape>, val keep: Boolean,
)

private class Sprite(val key: String, val matteKey: String, val frames: List<Frame>)

private const val MAX_SIDE = 1024
private const val MAX_BYTES = 64 * 1024 * 1024

class SvgaMovie private constructor(
    private val viewWidth: Float,
    private val viewHeight: Float,
    val fps: Int,
    val frames: Int,
    private val images: Map<String, Bitmap>,
    private val sprites: List<Sprite>,
) {
    private val scale = minOf(1f, MAX_SIDE / maxOf(viewWidth, viewHeight))
    val width = maxOf(1, (viewWidth * scale).toInt())
    val height = maxOf(1, (viewHeight * scale).toInt())
    private val mattes = sprites.filter { it.key.endsWith(".matte") }.associateBy { it.key }
    val durationMs: Long get() = maxOf(MIN_CLIP_MS, frames * 1000L / fps)

    /** Animations repeat when a layer lasts longer than one pass. */
    fun frameAt(ms: Long): Int = ((ms.coerceAtLeast(0) * fps / 1000) % frames).toInt()

    fun render(frame: Int, into: Bitmap) {
        into.eraseColor(0)
        val canvas = Canvas(into)
        // Draw at the size of the target: a small bitmap costs proportionally less.
        canvas.scale(into.width / viewWidth, into.height / viewHeight)
        val paint = Paint()
        var i = 0
        while (i < sprites.size) {
            val sprite = sprites[i]
            val matte = mattes[sprite.matteKey]
            if (sprite.key.endsWith(".matte")) {
                i++
            } else if (matte == null) {
                draw(canvas, sprite, frame, paint)
                i++
            } else {
                // Neighbouring sprites with the same matte share one mask pass.
                val layer = canvas.saveLayer(null, null)
                while (i < sprites.size && sprites[i].matteKey == sprite.matteKey) draw(canvas, sprites[i++], frame, paint)
                val mask = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
                val masked = canvas.saveLayer(null, mask)
                draw(canvas, matte, frame, paint)
                canvas.restoreToCount(masked)
                canvas.restoreToCount(layer)
            }
        }
    }

    private fun draw(canvas: Canvas, sprite: Sprite, index: Int, paint: Paint) {
        val f = sprite.frames.getOrNull(index) ?: return
        if (f.alpha <= 0f) return
        val alpha = (f.alpha.coerceAtMost(1f) * 255).toInt()
        val save = canvas.save()
        canvas.concat(f.matrix)
        f.clip?.let { canvas.clipPath(it) }
        val image = images[sprite.key.removeSuffix(".matte")] ?: images[sprite.key]
        if (image != null) {
            val dst = RectF(0f, 0f, if (f.w > 0) f.w else image.width.toFloat(), if (f.h > 0) f.h else image.height.toFloat())
            paint.reset()
            paint.flags = Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG
            paint.alpha = alpha
            canvas.drawBitmap(image, null, dst, paint)
        }
        for (shape in f.shapes) {
            val s = canvas.save()
            canvas.concat(shape.matrix)
            paint.reset()
            paint.flags = Paint.ANTI_ALIAS_FLAG
            shape.style.fill?.let {
                paint.style = Paint.Style.FILL
                paint.color = it
                paint.alpha = paint.alpha * alpha / 255
                canvas.drawPath(shape.path, paint)
            }
            shape.style.stroke?.takeIf { shape.style.width > 0 }?.let {
                paint.style = Paint.Style.STROKE
                paint.color = it
                paint.alpha = paint.alpha * alpha / 255
                paint.strokeWidth = shape.style.width
                paint.strokeCap = Paint.Cap.entries[shape.style.cap.coerceIn(0, 2)]
                paint.strokeJoin = Paint.Join.entries[shape.style.join.coerceIn(0, 2)]
                paint.strokeMiter = shape.style.miter
                paint.pathEffect = shape.style.dash?.let { d -> DashPathEffect(floatArrayOf(maxOf(d[0], 1f), maxOf(d[1], 0.1f)), d[2]) }
                canvas.drawPath(shape.path, paint)
            }
            canvas.restoreToCount(s)
        }
        canvas.restoreToCount(save)
    }

    companion object {
        /** Throws if the file is not a readable SVGA animation. */
        fun load(file: File): SvgaMovie {
            val head = file.inputStream().use { byteArrayOf(it.read().toByte(), it.read().toByte()) }
            if (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
                ZipFile(file).use { zip ->
                    fun read(name: String) = zip.getEntry(name)?.let { e ->
                        zip.getInputStream(e).use { it.readCapped() }
                    }
                    val external = { name: String -> read(name) ?: read("$name.png") }
                    read("movie.binary")?.let { return fromProto(it, external) }
                    val spec = read("movie.spec") ?: error("no movie inside the SVGA archive")
                    return fromJson(JSONObject(spec.decodeToString()), external)
                }
            }
            return fromProto(inflate(file.readBytes())) { null }
        }

        private fun java.io.InputStream.readCapped(): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(65536)
            while (true) {
                val n = read(buffer)
                if (n < 0) return out.toByteArray()
                out.write(buffer, 0, n)
                require(out.size() <= MAX_BYTES) { "SVGA too large" }
            }
        }

        private fun inflate(data: ByteArray): ByteArray {
            val inflater = Inflater()
            inflater.setInput(data)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(65536)
            try {
                while (!inflater.finished()) {
                    val n = inflater.inflate(buffer)
                    require(n > 0 || inflater.finished()) { "truncated SVGA" }
                    out.write(buffer, 0, n)
                    require(out.size() <= MAX_BYTES) { "SVGA too large" }
                }
            } finally {
                inflater.end()
            }
            return out.toByteArray()
        }

        private fun build(
            w: Float, h: Float, fps: Int, frames: Int, images: Map<String, Bitmap>, sprites: List<Sprite>,
        ): SvgaMovie {
            require(w > 0 && h > 0 && frames > 0) { "empty SVGA" }
            // A "keep" shape repeats the previous frame's shapes.
            sprites.forEach { s ->
                var last = emptyList<Shape>()
                s.frames.forEach { f -> if (f.keep) f.shapes = last else last = f.shapes }
            }
            return SvgaMovie(w, h, if (fps > 0) fps else 20, frames, images, sprites)
        }

        private fun bitmap(data: ByteArray?): Bitmap? =
            data?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }

        private fun matrix(a: Float, b: Float, c: Float, d: Float, tx: Float, ty: Float) =
            Matrix().apply { setValues(floatArrayOf(a, c, tx, b, d, ty, 0f, 0f, 1f)) }

        private fun path(d: String): Path = PathParser().parsePathString(d).toPath().asAndroidPath()

        private fun rect(x: Float, y: Float, w: Float, h: Float, r: Float) =
            Path().apply { addRoundRect(RectF(x, y, x + w, y + h), r, r, Path.Direction.CW) }

        private fun ellipse(x: Float, y: Float, rx: Float, ry: Float) =
            Path().apply { addOval(RectF(x - rx, y - ry, x + rx, y + ry), Path.Direction.CW) }

        private fun argb(r: Float, g: Float, b: Float, a: Float): Int {
            fun c(v: Float) = (v.coerceIn(0f, 1f) * 255).toInt()
            return (c(a) shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
        }

        // ---- protobuf (2.x) ----

        private fun fromProto(bytes: ByteArray, external: (String) -> ByteArray?): SvgaMovie {
            var w = 0f
            var h = 0f
            var fps = 0
            var frames = 0
            val images = HashMap<String, Bitmap>()
            val sprites = ArrayList<Sprite>()
            Proto(bytes).each { field ->
                when (field) {
                    2 -> message().each {
                        when (it) {
                            1 -> w = float()
                            2 -> h = float()
                            3 -> fps = int()
                            4 -> frames = int()
                        }
                    }
                    3 -> {
                        var key = ""
                        var value = ByteArray(0)
                        message().each { if (it == 1) key = string() else if (it == 2) value = bytes() }
                        val image = bitmap(value)
                            ?: bitmap(external(if (value.size in 1..200) value.decodeToString() else key))
                        image?.let { images[key] = it }
                    }
                    4 -> sprites.add(sprite(message()))
                }
            }
            return build(w, h, fps, frames, images, sprites)
        }

        private fun sprite(p: Proto): Sprite {
            var key = ""
            var matte = ""
            val frames = ArrayList<Frame>()
            p.each {
                when (it) {
                    1 -> key = string()
                    2 -> frames.add(frame(message()))
                    3 -> matte = string()
                }
            }
            return Sprite(key, matte, frames)
        }

        private fun transform(p: Proto): Matrix {
            val v = FloatArray(6)
            p.each { if (it in 1..6) v[it - 1] = float() }
            return matrix(v[0], v[1], v[2], v[3], v[4], v[5])
        }

        private fun frame(p: Proto): Frame {
            var alpha = 0f
            var w = 0f
            var h = 0f
            var m = Matrix()
            var clip: Path? = null
            var keep = false
            val shapes = ArrayList<Shape>()
            p.each {
                when (it) {
                    1 -> alpha = float()
                    2 -> message().each { f -> if (f == 3) w = float() else if (f == 4) h = float() }
                    3 -> m = transform(message())
                    4 -> string().let { d -> if (d.isNotEmpty()) clip = path(d) }
                    5 -> shape(message()).let { s -> if (s == null) keep = true else shapes.add(s) }
                }
            }
            return Frame(alpha, w, h, m, clip, shapes, keep)
        }

        /** Returns null for a "keep" marker. */
        private fun shape(p: Proto): Shape? {
            var type = 0
            var path = Path()
            var style = Style(null, null, 0f, 0, 0, 4f, null)
            var m = Matrix()
            p.each { field ->
                when (field) {
                    1 -> type = int()
                    2 -> message().each { if (it == 1) path = path(string()) }
                    3, 4 -> {
                        val v = FloatArray(5)
                        message().each { if (it in 1..5) v[it - 1] = float() }
                        path = if (field == 3) rect(v[0], v[1], v[2], v[3], v[4]) else ellipse(v[0], v[1], v[2], v[3])
                    }
                    10 -> style = style(message())
                    11 -> m = transform(message())
                }
            }
            return if (type == 3) null else Shape(path, style, m)
        }

        private fun style(p: Proto): Style {
            var fill: Int? = null
            var stroke: Int? = null
            var width = 0f
            var cap = 0
            var join = 0
            var miter = 4f
            val dash = FloatArray(3)
            fun color(c: Proto): Int {
                val v = FloatArray(4)
                c.each { if (it in 1..4) v[it - 1] = float() }
                return argb(v[0], v[1], v[2], v[3])
            }
            p.each {
                when (it) {
                    1 -> fill = color(message())
                    2 -> stroke = color(message())
                    3 -> width = float()
                    4 -> cap = int()
                    5 -> join = int()
                    6 -> miter = float()
                    7, 8, 9 -> dash[it - 7] = float()
                }
            }
            return Style(fill, stroke, width, cap, join, miter, dash.takeIf { d -> d[0] > 0 || d[1] > 0 })
        }

        // ---- JSON (1.x) ----

        private fun fromJson(root: JSONObject, external: (String) -> ByteArray?): SvgaMovie {
            val movie = root.getJSONObject("movie")
            val box = movie.getJSONObject("viewBox")
            val images = HashMap<String, Bitmap>()
            val declared = root.optJSONObject("images") ?: JSONObject()
            declared.keys().forEach { k -> bitmap(external(declared.getString(k)))?.let { images[k] = it } }
            val sprites = root.getJSONArray("sprites").objects().map { s ->
                val key = s.optString("imageKey")
                if (key !in images && !key.endsWith(".vector")) {
                    bitmap(external(key.removeSuffix(".matte")))?.let { images[key.removeSuffix(".matte")] = it }
                }
                Sprite(key, s.optString("matteKey"), s.getJSONArray("frames").objects().map { jsonFrame(it) })
            }
            return build(
                box.getDouble("width").toFloat(), box.getDouble("height").toFloat(),
                movie.optInt("fps"), movie.optInt("frames"), images, sprites,
            )
        }

        private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        private fun JSONObject.f(key: String, or: Double = 0.0) = optDouble(key, or).toFloat()

        private fun jsonMatrix(o: JSONObject?) =
            if (o == null) Matrix() else matrix(o.f("a", 1.0), o.f("b"), o.f("c"), o.f("d", 1.0), o.f("tx"), o.f("ty"))

        private fun jsonFrame(o: JSONObject): Frame {
            val layout = o.optJSONObject("layout")
            val all = o.optJSONArray("shapes")?.objects().orEmpty()
            return Frame(
                o.f("alpha"), layout?.f("width") ?: 0f, layout?.f("height") ?: 0f,
                jsonMatrix(o.optJSONObject("transform")),
                o.optString("clipPath").takeIf { it.isNotEmpty() }?.let { path(it) },
                all.filter { it.optString("type") != "keep" }.map { jsonShape(it) },
                all.any { it.optString("type") == "keep" },
            )
        }

        private fun jsonShape(o: JSONObject): Shape {
            val a = o.optJSONObject("args") ?: JSONObject()
            val path = when (o.optString("type")) {
                "rect" -> rect(a.f("x"), a.f("y"), a.f("width"), a.f("height"), a.f("cornerRadius"))
                "ellipse" -> ellipse(a.f("x"), a.f("y"), a.f("radiusX"), a.f("radiusY"))
                else -> path(a.optString("d"))
            }
            val s = o.optJSONObject("styles") ?: JSONObject()
            fun color(key: String) = s.optJSONArray(key)?.takeIf { it.length() == 4 }?.let {
                argb(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat(), it.getDouble(3).toFloat())
            }
            val dash = s.optJSONArray("lineDash")?.takeIf { it.length() == 3 }
                ?.let { d -> FloatArray(3) { d.getDouble(it).toFloat() } }
                ?.takeIf { it[0] > 0 || it[1] > 0 }
            val style = Style(
                color("fill"), color("stroke"), s.f("strokeWidth"),
                maxOf(0, listOf("butt", "round", "square").indexOf(s.optString("lineCap"))),
                maxOf(0, listOf("miter", "round", "bevel").indexOf(s.optString("lineJoin"))),
                s.f("miterLimit", 4.0), dash,
            )
            return Shape(path, style, jsonMatrix(o.optJSONObject("transform")))
        }
    }
}

/** Just enough of the protobuf wire format. Each value not consumed by the caller is skipped. */
private class Proto(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {
    private var wire = 0
    private var consumed = true

    private fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(pos < end && shift < 64) { "bad SVGA data" }
            val b = data[pos++].toInt()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }

    private fun span(): Int {
        val n = varint()
        require(n >= 0 && n <= end - pos) { "bad SVGA data" }
        return n.toInt()
    }

    fun each(block: Proto.(field: Int) -> Unit) {
        while (pos < end) {
            val tag = varint().toInt()
            wire = tag and 7
            consumed = false
            block(tag ushr 3)
            if (!consumed) skip()
        }
    }

    private fun skip() {
        when (wire) {
            0 -> varint()
            1 -> pos += 8
            2 -> { val n = span(); pos += n }
            5 -> pos += 4
            else -> error("bad SVGA data")
        }
    }

    fun int(): Int {
        consumed = true
        return varint().toInt()
    }

    fun float(): Float {
        consumed = true
        require(wire == 5 && end - pos >= 4) { "bad SVGA data" }
        var bits = 0
        for (i in 0..3) bits = bits or ((data[pos + i].toInt() and 0xFF) shl (8 * i))
        pos += 4
        return Float.fromBits(bits)
    }

    fun message(): Proto {
        consumed = true
        val n = span()
        return Proto(data, pos, pos + n).also { pos += n }
    }

    fun bytes(): ByteArray {
        consumed = true
        val n = span()
        return data.copyOfRange(pos, pos + n).also { pos += n }
    }

    fun string() = bytes().decodeToString()
}
