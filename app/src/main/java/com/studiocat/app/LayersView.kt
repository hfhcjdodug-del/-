package com.studiocat.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import kotlin.math.abs

/** Transparent preview of the layers, drawn above the clip player with the export shader. */
class LayersView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    private class Source {
        var texture = 0
        var input: SurfaceTexture? = null
        var surface: Surface? = null
        var player: ExoPlayer? = null
        var hasFrame = false
        var svga: SvgaTexture? = null
        val matrix = FloatArray(16)
    }

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("layers-preview").apply { start() }
    private val gl = Handler(thread.looper)

    // GL thread state.
    private var display = EGL14.EGL_NO_DISPLAY
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var window = EGL14.EGL_NO_SURFACE
    private var painter: Painter? = null
    private var width_ = 0
    private var height_ = 0
    private var visible: List<Layer> = emptyList()
    private val sources = HashMap<String, Source>()

    // Main thread state, re-applied once GL is ready.
    private var layers: List<Layer> = emptyList()
    private var fileOf: (Layer) -> File = { File(it.file) }
    private var positionMs = 0L
    private var playing = false
    private var speed = 1f
    private val players = HashMap<String, ExoPlayer>()
    private val pending = HashSet<String>()
    private var ready = false

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun show(layers: List<Layer>, fileOf: (Layer) -> File, positionMs: Long, playing: Boolean, speed: Float = 1f) {
        this.speed = speed
        this.layers = layers
        this.fileOf = fileOf
        this.positionMs = positionMs
        this.playing = playing
        sync()
    }

    private fun sync() {
        if (!ready) return
        val ids = layers.map { it.id }.toSet()
        players.keys.filter { it !in ids }.forEach { id -> players.remove(id)?.release() }
        gl.post { sources.keys.filter { it !in ids }.forEach { drop(it) } }
        layers.filter { it.kind == Kind.VIDEO }.forEach { layer ->
            val player = players[layer.id] ?: run { create(layer); return@forEach }
            val active = layer.visibleAt(positionMs)
            val target = (positionMs - layer.startMs).coerceIn(0, layer.sourceMs)
            if (!active) {
                player.pause()
                if (player.currentPosition > 100) player.seekTo(0)
            } else {
                if (abs(player.currentPosition - target) > if (playing) 250 else 40) player.seekTo(target)
                player.setPlaybackSpeed(speed)
                player.playWhenReady = playing
            }
        }
        val now = layers.filter { it.visibleAt(positionMs) }.map { it.at(positionMs) }
        val files = now.filter { it.kind == Kind.IMAGE }.associate { it.id to fileOf(it) }
        val animations = now.filter { it.kind == Kind.SVGA }.associateWith { fileOf(it) }
        val at = positionMs
        gl.post {
            visible = now
            files.forEach { (id, file) ->
                if (id !in sources) {
                    val bitmap = runCatching { loadImage(file) }.getOrNull() ?: return@forEach
                    sources[id] = Source().apply {
                        texture = bitmapTexture(bitmap)
                        FLIP.copyInto(matrix)
                        hasFrame = true
                    }
                    bitmap.recycle()
                }
            }
            animations.forEach { (layer, file) ->
                val source = sources[layer.id] ?: runCatching {
                    Source().apply {
                        val animation = SvgaTexture(SvgaMovie.load(file))
                        svga = animation
                        texture = animation.texture
                        FLIP.copyInto(matrix)
                        hasFrame = true
                    }
                }.getOrNull()?.also { sources[layer.id] = it } ?: return@forEach
                source.svga?.show(at - layer.startMs)
            }
            draw()
        }
    }

    private fun create(layer: Layer) {
        if (!pending.add(layer.id)) return
        val uri = Uri.fromFile(fileOf(layer))
        gl.post {
            val source = Source()
            source.texture = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
            val input = SurfaceTexture(source.texture)
            source.input = input
            source.surface = Surface(input)
            input.setOnFrameAvailableListener({
                if (sources[layer.id] === source) {
                    input.updateTexImage()
                    input.getTransformMatrix(source.matrix)
                    source.hasFrame = true
                    draw()
                }
            }, gl)
            sources[layer.id] = source
            main.post {
                pending.remove(layer.id)
                if (!ready || layers.none { it.id == layer.id }) return@post
                players[layer.id] = ExoPlayer.Builder(context).build().apply {
                    volume = 0f
                    setVideoSurface(source.surface)
                    setMediaItem(MediaItem.fromUri(uri))
                    prepare()
                }
                sync()
            }
        }
    }

    private fun drop(id: String) {
        sources.remove(id)?.let {
            it.surface?.release()
            it.input?.release()
            it.svga?.release() ?: GLES20.glDeleteTextures(1, intArrayOf(it.texture), 0)
        }
    }

    private fun draw() {
        val p = painter ?: return
        GLES20.glViewport(0, 0, width_, height_)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        visible.forEach { layer ->
            val s = sources[layer.id] ?: return@forEach
            if (s.hasFrame) p.layer(layer, width_, height_, s.texture, s.matrix)
        }
        EGL14.eglSwapBuffers(display, window)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, w: Int, h: Int) {
        gl.post {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 1)
            val configs = arrayOfNulls<EGLConfig>(1)
            val attrs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE,
            )
            EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, IntArray(1), 0)
            eglContext = EGL14.eglCreateContext(
                display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(display, window, window, eglContext)
            painter = Painter()
            width_ = w
            height_ = h
            main.post { ready = true; sync() }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, w: Int, h: Int) {
        gl.post { width_ = w; height_ = h; draw() }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        ready = false
        players.values.forEach { it.release() }
        players.clear()
        gl.post {
            sources.keys.toList().forEach { drop(it) }
            painter?.release()
            painter = null
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, window)
            EGL14.eglDestroyContext(display, eglContext)
            surface.release()
        }
        return false
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        gl.post { thread.quitSafely() }
    }
}
