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
uniform float uKeyOn, uSimilarity, uSmoothness, uSpill;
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
    gl_FragColor = vec4(rgb * alpha, alpha);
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
    // Top left, top right, bottom left, bottom right.
    private val uv = floats(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f))

    private fun quad(p: Int, target: Int, texture: Int, pos: FloatArray, matrix: FloatArray, chroma: Chroma?) {
        GLES20.glUseProgram(p)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTex"), 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(p, "uTexMatrix"), 1, false, matrix, 0)
        fun f(name: String, v: Float) = GLES20.glUniform1f(GLES20.glGetUniformLocation(p, name), v)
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

    fun layer(layer: Layer, canvasW: Int, canvasH: Int, texture: Int, matrix: FloatArray) {
        val c = layer.corners(canvasW, canvasH)
        val pos = FloatArray(8) { if (it % 2 == 0) c[it] / canvasW * 2 - 1 else 1 - c[it] / canvasH * 2 }
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        val isVideo = layer.kind == Kind.VIDEO
        quad(
            if (isVideo) video else image,
            if (isVideo) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D,
            texture, pos, matrix, layer.chroma,
        )
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    fun release() {
        GLES20.glDeleteProgram(image)
        GLES20.glDeleteProgram(video)
    }
}

/** An SVGA animation as a 2D texture, redrawn only when its frame changes. */
class SvgaTexture(private val movie: SvgaMovie) {
    private val bitmap = Bitmap.createBitmap(movie.width, movie.height, Bitmap.Config.ARGB_8888)
    val texture = newTexture(GLES20.GL_TEXTURE_2D)
    private var shown = -1

    fun show(ms: Long) {
        val frame = movie.frameAt(ms)
        if (frame == shown) return
        movie.render(frame, bitmap)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        shown = frame
    }

    fun release() {
        GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
        bitmap.recycle()
    }
}
