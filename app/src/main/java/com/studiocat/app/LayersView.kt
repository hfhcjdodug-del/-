package com.studiocat.app

import android.app.ActivityManager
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
import android.os.SystemClock
import android.view.Choreographer
import android.view.Surface
import android.view.TextureView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Transparent preview of the layers, drawn above the clip player with the export shader. */
class LayersView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    private class Source {
        var texture = 0
        var input: SurfaceTexture? = null
        var surface: Surface? = null
        var player: ExoPlayer? = null
        var hasFrame = false
        var svga: SvgaFrames? = null
        var image: BitmapTexture? = null
        var shown: Pair<Int, Int>? = null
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
    private var current: Scene? = null
    private val sources = HashMap<String, Source>()

    private class Scene(val layers: List<Layer>, val files: Map<String, File>, val at: Long, val animations: Int)

    /** Pictures are opened off the drawing thread, so adding many does not freeze the preview. */
    private val decoder = Executors.newSingleThreadExecutor()
    private val decoding = HashSet<String>()

    private val latest = AtomicReference<Scene?>(null)
    private val redraw = AtomicBoolean(false)
    private val budget = (context.getSystemService(ActivityManager::class.java).memoryClass * 1024L * 1024L / 2)
        .coerceAtMost(128L * 1024 * 1024)
    private val clock = Choreographer.getInstance()
    private var shownAt = 0L

    // Main thread state, re-applied once GL is ready.
    private var layers: List<Layer> = emptyList()
    private var fileOf: (Layer) -> File = { File(it.file) }
    private var positionMs = 0L
    private var playing = false
    private val players = HashMap<String, ExoPlayer>()
    private val pending = HashSet<String>()
    private var ready = false

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun show(layers: List<Layer>, fileOf: (Layer) -> File, positionMs: Long, playing: Boolean) {
        this.layers = layers
        this.fileOf = fileOf
        this.positionMs = positionMs
        this.playing = playing
        sync()
    }

    private fun sync() {
        if (!ready) return
        // Only what is on screen or about to be is kept open, however many layers the project has.
        val near = layers.filter { positionMs >= it.startMs - SOON_MS && positionMs < it.startMs + it.durationMs }
        // A phone has few video decoders: those on screen come first.
        val videos = near.filter { it.kind == Kind.VIDEO }.sortedBy { !it.visibleAt(positionMs) }.take(MAX_VIDEOS)
        val ids = layers.map { it.id }.toSet()
        val wanted = near.map { it.id }.toSet()
        val waiting = players.keys.filter { id -> id in ids && videos.none { it.id == id } }
        // Players out of sight are kept while there is room, so scrubbing does not reopen them.
        val spare = (MAX_VIDEOS - videos.size).coerceAtLeast(0)
        val closing = players.keys.filter { it !in ids } + waiting.drop(spare)
        closing.forEach { id -> players.remove(id)?.release() }
        val videoIds = layers.filter { it.kind == Kind.VIDEO }.map { it.id }.toSet()
        gl.post {
            sources.keys.filter { it !in ids || it in closing || (it !in wanted && it !in videoIds) }.forEach { drop(it) }
        }
        layers.filter { it.kind == Kind.VIDEO && (it.id in players || videos.any { v -> v.id == it.id }) }.forEach { layer ->
            val player = players[layer.id] ?: run { create(layer); return@forEach }
            val active = layer.visibleAt(positionMs)
            val target = layer.mediaMs(positionMs).coerceIn(layer.fromMs, layer.sourceMs)
            if (!active) {
                player.pause()
                if (abs(player.currentPosition - layer.fromMs) > 100) player.seekTo(layer.fromMs)
            } else {
                if (abs(player.currentPosition - target) > if (playing) 250 else 40) player.seekTo(target)
                player.setScrubbingModeEnabled(!playing)
                player.playWhenReady = playing
            }
        }
        paint(positionMs)
        clock.removeFrameCallback(tick)
        shownAt = SystemClock.uptimeMillis()
        if (playing) clock.postFrameCallback(tick)
    }

    /**
     * The editor reports the position about 30 times a second. While playing, animations and keyframes
     * follow the display's refresh instead, so they move evenly.
     */
    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!ready || !playing) return
            val ahead = (SystemClock.uptimeMillis() - shownAt).coerceIn(0, 100)
            paint(positionMs + ahead)
            clock.postFrameCallback(this)
        }
    }

    /** Hands the newest state to the GL thread; stale states that were not drawn yet are dropped. */
    private fun paint(at: Long) {
        val now = layers.filter { it.visibleAt(at) }.map { it.posed(at) }
        val files = now.filter { it.kind != Kind.VIDEO }.associate { it.id to fileOf(it) }
        val animations = layers.count { it.kind == Kind.SVGA }
        if (latest.getAndSet(Scene(now, files, at, animations)) == null) gl.post(::apply)
    }

    private fun apply() {
        val scene = latest.getAndSet(null) ?: return
        current = scene
        draw()
    }

    /** Several reasons to redraw arriving together cause one draw. */
    private fun requestDraw() {
        if (redraw.compareAndSet(false, true)) gl.post { redraw.set(false); draw() }
    }

    /** Loads what the scene needs and refreshes animation textures. */
    private fun prepare(scene: Scene) {
        scene.layers.forEach { layer ->
            if (layer.kind == Kind.IMAGE && layer.id !in sources && decoding.add(layer.id)) {
                val file = scene.files.getValue(layer.id)
                val side = maxOf(width_, height_).coerceIn(256, 1280)
                decoder.execute {
                    val bitmap = runCatching { loadImage(file, side) }.getOrNull()
                    gl.post {
                        decoding.remove(layer.id)
                        if (bitmap == null) return@post
                        if (painter != null && current?.layers?.any { it.id == layer.id } == true) {
                            sources[layer.id] = Source().apply {
                                texture = bitmapTexture(bitmap)
                                FLIP.copyInto(matrix)
                                hasFrame = true
                            }
                            requestDraw()
                        }
                        bitmap.recycle()
                    }
                }
            }
            if (layer.kind == Kind.SVGA) {
                val source = sources[layer.id] ?: runCatching {
                    val movie = SvgaMovie.load(scene.files.getValue(layer.id))
                    val sharing = maxOf(scene.layers.count { it.kind == Kind.SVGA }, minOf(4, scene.animations), 1)
                    Source().apply {
                        svga = SvgaFrames(movie, budget / sharing, ::requestDraw)
                        image = BitmapTexture()
                        texture = image!!.id
                        FLIP.copyInto(matrix)
                    }
                }.getOrNull()?.also { sources[layer.id] = it } ?: return@forEach
                val svga = source.svga!!
                val side = SvgaFrames.previewSide(layer.drawnSide(width_, height_))
                svga.request(svga.frameAt(layer.mediaMs(scene.at)), side) { bitmap, frame ->
                    val now = frame to bitmap.width
                    if (source.shown != now) {
                        source.image!!.upload(bitmap)
                        source.shown = now
                        source.hasFrame = true
                    }
                }
            }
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
                    requestDraw()
                }
            }, gl)
            sources[layer.id] = source
            main.post {
                pending.remove(layer.id)
                if (!ready || layers.none { it.id == layer.id }) {
                    gl.post { drop(layer.id) }
                    return@post
                }
                players[layer.id] = previewPlayer(context).apply {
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
            it.svga?.release()
            GLES20.glDeleteTextures(1, intArrayOf(it.texture), 0)
        }
    }

    private fun draw() {
        val p = painter ?: return
        val scene = current ?: return
        prepare(scene)
        GLES20.glViewport(0, 0, width_, height_)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        scene.layers.forEach { layer ->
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
        clock.removeFrameCallback(tick)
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
        decoder.shutdown()
        gl.post { thread.quitSafely() }
    }
}

private const val MAX_VIDEOS = 4
private const val SOON_MS = 1_500L
