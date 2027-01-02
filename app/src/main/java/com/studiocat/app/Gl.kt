package com.studiocat.app

import android.graphics.Color
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val VERTEX = """
attribute vec2 aPos;
attribute vec2 aUv;
uniform mat4 uTexMatrix;
varying vec2 vUv;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vUv = (uTexMatrix * vec4(aUv, 0.0, 1.0)).xy;
}
"""

/** Chroma key in CbCr space; near-grey key colours (white, black) are matched in RGB instead. */
private const val FRAGMENT = """
precision mediump float;
uniform SAMPLER uTex;
uniform float uKeyOn, uSimilarity, uSmoothness, uSpill, uAlpha, uGlow, uShine;
uniform vec3 uKey;
varying vec2 vUv;
vec2 cbcr(vec3 c) {
    return vec2(dot(c, vec3(-0.1687, -0.3313, 0.5)), dot(c, vec3(0.5, -0.4187, -0.0813)));
}
void main() {
    vec4 c = texture2D(uTex, vUv);
    vec3 rgb = c.rgb / max(c.a, 0.001);
    float alpha = c.a;
    if (uKeyOn > 0.5) {
        vec2 k = cbcr(uKey);
        float d;
        if (length(k) < 0.08) {
            d = distance(rgb, uKey) / 1.732;
        } else {
            // Shadows and highlights of the screen keep its hue with less or more chroma.
            vec2 p = cbcr(rgb);
            d = distance(p, k * clamp(dot(p, k) / dot(k, k), 0.55, 1.3));
        }
        alpha *= smoothstep(uSimilarity, uSimilarity + uSmoothness + 0.001, d);
        float s = (1.0 - smoothstep(uSimilarity, uSimilarity + uSpill + 0.001, d)) * step(0.001, uSpill);
        rgb = mix(rgb, vec3(dot(rgb, vec3(0.299, 0.587, 0.114))), s);
    }
    float halo = 0.0;
    if (uGlow > 0.0) {
        rgb = mix(rgb, vec3(1.0), uGlow * 0.6);
        // Around the shape too, except on keyed layers, where the removed screen would light up.
        if (uKeyOn < 0.5) {
            for (int i = 0; i < 8; i++) {
                float a = float(i) * 0.7854;
                vec2 o = vec2(cos(a), sin(a));
                halo += texture2D(uTex, vUv + o * 0.025).a + texture2D(uTex, vUv + o * 0.055).a;
            }
            halo = clamp(halo / 8.0, 0.0, 1.0) * (1.0 - alpha) * uGlow;
        }
    }
    if (uShine >= 0.0) {
        float band = 1.0 - smoothstep(0.0, 0.22, abs(vUv.x + vUv.y * 0.35 - (uShine * 1.8 - 0.22)));
        rgb = min(rgb + vec3(band * 0.85), vec3(1.0));
    }
    gl_FragColor = vec4(rgb * alpha + vec3(1.0, 0.85, 0.45) * halo, alpha + halo) * uAlpha;
}
"""

/** The clip under the layers: moved, coloured and blurred. Coordinates are canvas pixels from the top left. */
private const val FRAME = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTex;
uniform vec2 uSize, uOffset;
uniform float uScale, uAngle, uAlpha, uBlur;
uniform mat3 uColor;
varying vec2 vUv;
vec3 at(vec2 p) {
    vec2 uv = p / uSize;
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) return vec3(0.0);
    return texture2D(uTex, vec2(uv.x, 1.0 - uv.y)).rgb;
}
void main() {
    vec2 q = vec2(vUv.x, 1.0 - vUv.y) * uSize - uSize * 0.5 - uOffset;
    float c = cos(uAngle);
    float s = sin(uAngle);
    vec2 p = vec2(c * q.x + s * q.y, c * q.y - s * q.x) / uScale + uSize * 0.5;
    vec3 rgb;
    if (uBlur > 0.0) {
        vec3 sum = vec3(0.0);
        float total = 0.0;
        for (int i = -4; i <= 4; i++) {
            for (int j = -4; j <= 4; j++) {
                vec2 o = vec2(float(i), float(j)) * 0.5;
                float w = exp(-dot(o, o) * 0.5);
                sum += at(clamp(p + o * uBlur / uScale, vec2(0.5), uSize - 0.5)) * w;
                total += w;
            }
        }
        rgb = p.x < 0.0 || p.y < 0.0 || p.x > uSize.x || p.y > uSize.y ? vec3(0.0) : sum / total;
    } else {
        rgb = at(p);
    }
    gl_FragColor = vec4(clamp(uColor * rgb, 0.0, 1.0) * uAlpha, 1.0);
}
"""

private fun floats(a: FloatArray) =
    ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

private fun program(vertex: String, fragment: String): Int {
    fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also {
        GLES20.glShaderSource(it, src)
        GLES20.glCompileShader(it)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetShaderInfoLog(it) }
    }
    val p = GLES20.glCreateProgram()
    GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex))
    GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
    GLES20.glLinkProgram(p)
    val ok = IntArray(1)
    GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
    check(ok[0] != 0) { GLES20.glGetProgramInfoLog(p) }
    return p
}

fun newTexture(target: Int): Int {
    val id = IntArray(1)
    GLES20.glGenTextures(1, id, 0)
    GLES20.glBindTexture(target, id[0])
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    return id[0]
}

fun bitmapTexture(bitmap: Bitmap): Int = newTexture(GLES20.GL_TEXTURE_2D).also {
    GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
}

/** Bitmaps are uploaded top row first, SurfaceTexture content is bottom row first. */
val FLIP = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)
private val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

/** Shared by preview and export so both look the same. Create and use on one GL thread. */
class Painter {
    private val image = program(VERTEX, FRAGMENT.replace("SAMPLER", "sampler2D"))
    private val video = program(
        VERTEX,
        "#extension GL_OES_EGL_image_external : require\n" + FRAGMENT.replace("SAMPLER", "samplerExternalOES"),
    )
    private val frame by lazy { program(VERTEX, FRAME) }
    private var framed = false
    // Top left, top right, bottom left, bottom right.
    private val uv = floats(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f))

    private fun quad(p: Int, target: Int, texture: Int, pos: FloatArray, matrix: FloatArray, chroma: Chroma?, alpha: Float = 1f, glow: Float = 0f, shine: Float = -1f) {
        GLES20.glUseProgram(p)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTex"), 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(p, "uTexMatrix"), 1, false, matrix, 0)
        fun f(name: String, v: Float) = GLES20.glUniform1f(GLES20.glGetUniformLocation(p, name), v)
        f("uAlpha", alpha)
        f("uGlow", glow)
        f("uShine", shine)
        f("uKeyOn", if (chroma?.enabled == true) 1f else 0f)
        if (chroma != null) {
            f("uSimilarity", chroma.similarity)
            f("uSmoothness", chroma.smoothness)
            f("uSpill", chroma.spill)
            GLES20.glUniform3f(
                GLES20.glGetUniformLocation(p, "uKey"),
                Color.red(chroma.color) / 255f, Color.green(chroma.color) / 255f, Color.blue(chroma.color) / 255f,
            )
        }
        corners(p, pos)
    }

    private fun corners(p: Int, pos: FloatArray) {
        val aPos = GLES20.glGetAttribLocation(p, "aPos")
        val aUv = GLES20.glGetAttribLocation(p, "aUv")
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, floats(pos))
        GLES20.glEnableVertexAttribArray(aUv)
        uv.position(0)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
    }

    /** Copies a full frame. */
    fun background(texture: Int) {
        GLES20.glDisable(GLES20.GL_BLEND)
        quad(image, GLES20.GL_TEXTURE_2D, texture, floatArrayOf(-1f, 1f, 1f, 1f, -1f, -1f, 1f, -1f), IDENTITY, null)
    }

    /** Copies the clip's frame with its effects applied. */
    fun background(texture: Int, look: Look, width: Int, height: Int) {
        if (look.plain) return background(texture)
        framed = true
        val p = frame
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(p)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        fun at(name: String) = GLES20.glGetUniformLocation(p, name)
        GLES20.glUniform1i(at("uTex"), 0)
        GLES20.glUniformMatrix4fv(at("uTexMatrix"), 1, false, IDENTITY, 0)
        GLES20.glUniform2f(at("uSize"), width.toFloat(), height.toFloat())
        GLES20.glUniform2f(at("uOffset"), look.pose.dx * width, look.pose.dy * height)
        GLES20.glUniform1f(at("uScale"), look.pose.scale)
        GLES20.glUniform1f(at("uAngle"), Math.toRadians(look.pose.rotation.toDouble()).toFloat())
        GLES20.glUniform1f(at("uAlpha"), look.pose.alpha)
        GLES20.glUniform1f(at("uBlur"), look.blur * height)
        val m = look.filter.matrix()
        // Column major for GL.
        GLES20.glUniformMatrix3fv(at("uColor"), 1, false, FloatArray(9) { m[it % 3 * 5 + it / 3] }, 0)
        corners(p, floatArrayOf(-1f, 1f, 1f, 1f, -1f, -1f, 1f, -1f))
    }

    fun layer(layer: Layer, canvasW: Int, canvasH: Int, texture: Int, matrix: FloatArray) {
        val c = layer.corners(canvasW, canvasH)
        val pos = FloatArray(8) { if (it % 2 == 0) c[it] / canvasW * 2 - 1 else 1 - c[it] / canvasH * 2 }
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        val isVideo = layer.kind == Kind.VIDEO
        quad(
            if (isVideo) video else image,
            if (isVideo) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D,
            texture, pos, matrix, layer.chroma, layer.alpha, layer.glow, layer.shine,
        )
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    fun release() {
        GLES20.glDeleteProgram(image)
        GLES20.glDeleteProgram(video)
        if (framed) GLES20.glDeleteProgram(frame)
    }
}

/** A 2D texture that is refilled in place when the size is unchanged. */
class BitmapTexture {
    val id = newTexture(GLES20.GL_TEXTURE_2D)
    private var width = 0
    private var height = 0

    fun upload(bitmap: Bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        if (bitmap.width == width && bitmap.height == height) {
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        } else {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            width = bitmap.width
            height = bitmap.height
        }
    }

    fun release() = GLES20.glDeleteTextures(1, intArrayOf(id), 0)
}

/** Longer side in pixels of the layer as drawn on a canvas. */
fun Layer.drawnSide(canvasW: Int, canvasH: Int): Float {
    val c = corners(canvasW, canvasH)
    return maxOf(kotlin.math.hypot(c[2] - c[0], c[3] - c[1]), kotlin.math.hypot(c[4] - c[0], c[5] - c[1]))
}

/** Export side: every frame is drawn exactly, at the size it appears in the output. */
class SvgaExport(private val movie: SvgaMovie) {
    val texture = BitmapTexture()
    private var bitmap: Bitmap? = null
    private var shown = -1

    fun show(ms: Long, drawnSide: Float) {
        // Stepped by 128 px, and capped so one frame stays within 16 MB.
        val side = ((drawnSide.toInt() + 127) / 128 * 128).coerceIn(128, 2048)
        val scale = side.toFloat() / maxOf(movie.width, movie.height)
        val w = maxOf(1, (movie.width * scale).toInt())
        val h = maxOf(1, (movie.height * scale).toInt())
        val old = bitmap?.takeIf { it.width == w && it.height == h }
        val frame = movie.frameAt(ms)
        if (old != null && frame == shown) return
        val target = old ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            bitmap?.recycle()
            bitmap = it
        }
        movie.render(frame, target)
        texture.upload(target)
        shown = frame
    }

    fun release() {
        texture.release()
        bitmap?.recycle()
    }
}
