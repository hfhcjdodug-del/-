@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Applies each clip's effects and draws the layers over every exported frame. */
class LayersEffect(private val project: Project, private val fileOf: (Layer) -> File) : GlEffect {
    private val layers = project.layers

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        object : BaseGlShaderProgram(useHdr, 1) {
            private var painter: Painter? = null
            private var size = Size(1, 1)
            private val images = HashMap<String, Int>()
            private val videos = HashMap<String, VideoFrames>()
            private val animations = HashMap<String, SvgaExport>()

            override fun configure(inputWidth: Int, inputHeight: Int) =
                Size(inputWidth, inputHeight).also { size = it }

            override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
                try {
                    val p = painter ?: Painter().also { painter = it }
                    val ms = presentationTimeUs / 1000
                    // A layer that is over frees its decoder and memory, so many can follow each other.
                    layers.filter { ms >= it.startMs + it.durationMs }.forEach { over ->
                        videos.remove(over.id)?.release()
                        animations.remove(over.id)?.release()
                        images.remove(over.id)?.let { GLES20.glDeleteTextures(1, intArrayOf(it), 0) }
                    }
                    // Decode first: it must not disturb the draw calls below.
                    val frames = layers.filter { it.visibleAt(ms) }.map { it.posed(ms) }.map { layer ->
                        if (layer.kind == Kind.SVGA) {
                            val svga = animations.getOrPut(layer.id) { SvgaExport(SvgaMovie.load(fileOf(layer))) }
                            svga.show(layer.mediaMs(ms), layer.drawnSide(size.width, size.height))
                            Triple(layer, svga.texture.id, FLIP)
                        } else if (layer.kind == Kind.IMAGE) {
                            val tex = images.getOrPut(layer.id) {
                                val bitmap = loadImage(fileOf(layer), maxOf(size.width, size.height))
                                bitmapTexture(bitmap).also { bitmap.recycle() }
                            }
                            Triple(layer, tex, FLIP)
                        } else {
                            val video = videos.getOrPut(layer.id) { VideoFrames(fileOf(layer)) }
                            video.advanceTo(layer.mediaMs(ms) * 1000)
                            Triple(layer, video.texture, video.matrix)
                        }
                    }
                    val look = project.clipAt(ms)?.let { (clip, t) -> clip.lookAt(t) }
                    if (look == null) p.background(inputTexId) else p.background(inputTexId, look, size.width, size.height)
                    frames.forEach { (layer, tex, matrix) -> p.layer(layer, size.width, size.height, tex, matrix) }
                } catch (e: Exception) {
                    throw VideoFrameProcessingException(e, presentationTimeUs)
                }
            }

            override fun release() {
                videos.values.forEach { it.release() }
                animations.values.forEach { it.release() }
                if (images.isNotEmpty()) GLES20.glDeleteTextures(images.size, images.values.toIntArray(), 0)
                painter?.release()
                super.release()
            }
        }
}

/** Steps forward through a video file, leaving the wanted frame in an external texture. */
private class VideoFrames(file: File) {
    val texture = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
    val matrix = FloatArray(16)
    private val available = Semaphore(0)
    private val thread = HandlerThread("layer-frames").apply { start() }
    private val surfaceTexture = SurfaceTexture(texture).apply {
        setOnFrameAvailableListener({ available.release() }, Handler(thread.looper))
    }
    private val surface = Surface(surfaceTexture)
    private val extractor = MediaExtractor().apply { setDataSource(file.path) }
    private val decoder: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    private var outputDone = false
    private var next = -1
    private var nextUs = 0L
    private var firstUs = Long.MIN_VALUE
    private var shown = false

    init {
        val track = (0 until extractor.trackCount).first {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/")
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        decoder.configure(format, surface, null, 0)
        decoder.start()
    }

    /** At most one output buffer is held at a time: some decoders stall otherwise. */
    fun advanceTo(targetUs: Long) {
        var idle = 0
        while (true) {
            if (next < 0) {
                if (outputDone) return
                if (!decodeNext()) {
                    check(++idle < 800) { "video layer decoder stalled: inputDone=$inputDone shown=$shown target=$targetUs" }
                    continue
                }
                idle = 0
                if (next < 0) return
            }
            // A frame from the future stays pending; before any frame is shown, take the first.
            if (nextUs > targetUs && shown) return
            // Frames long before a split layer's start are only decoded, not drawn.
            if (nextUs < targetUs - 500_000 && !outputDone) {
                decoder.releaseOutputBuffer(next, false)
                next = -1
                continue
            }
            render()
        }
    }

    private fun render() {
        available.drainPermits()
        decoder.releaseOutputBuffer(next, true)
        next = -1
        check(available.tryAcquire(2, TimeUnit.SECONDS)) { "video layer frame timed out" }
        surfaceTexture.updateTexImage()
        surfaceTexture.getTransformMatrix(matrix)
        shown = true
    }

    /** Feeds the decoder and fetches at most one output buffer into [next]. */
    private fun decodeNext(): Boolean {
        if (!inputDone) {
            val index = decoder.dequeueInputBuffer(0)
            if (index >= 0) {
                val n = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                if (n < 0) {
                    decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    decoder.queueInputBuffer(index, 0, n, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
        }
        val out = decoder.dequeueOutputBuffer(info, 10_000)
        if (out < 0) return false
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
        // Some decoders report size 0 for every surface frame, so only an empty end marker is skipped.
        if (info.size == 0 && outputDone) {
            decoder.releaseOutputBuffer(out, false)
            return true
        }
        if (firstUs == Long.MIN_VALUE) firstUs = info.presentationTimeUs
        next = out
        nextUs = info.presentationTimeUs - firstUs
        return true
    }

    fun release() {
        runCatching { decoder.stop() }
        decoder.release()
        extractor.release()
        surface.release()
        surfaceTexture.release()
        thread.quitSafely()
        GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
    }
}
