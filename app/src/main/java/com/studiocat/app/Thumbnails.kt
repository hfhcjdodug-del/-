package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The small pictures along the timeline. However many clips there are, ONE decoder makes them, one at a
 * time: a decoder for every clip is more than a phone can give, and the app is closed by the system.
 * All pieces of a file share its pictures, and the memory they may take is fixed.
 */
class Thumbnails {
    private val cache = object : LruCache<String, ImageBitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val turn = Mutex()
    private var open: Pair<File, MediaMetadataRetriever>? = null

    /** Changes when a picture arrives, so that whoever draws them draws again. */
    var version by mutableIntStateOf(0)
        private set

    fun get(file: File, atMs: Long): ImageBitmap? = cache.get("${file.path}@$atMs")

    /** Call from the main thread. Cancelling stops after the picture being decoded. */
    suspend fun load(file: File, kind: Kind, times: List<Long>, long: Boolean) {
        for (at in times) {
            if (get(file, at) != null) continue
            turn.withLock {
                if (get(file, at) == null) {
                    val picture = withContext(Dispatchers.IO) {
                        runCatching { if (kind == Kind.VIDEO) frame(file, at, long) else image(file) }.getOrNull()
                    }
                    if (picture != null) {
                        cache.put("${file.path}@$at", picture.asImageBitmap())
                        version++
                    }
                }
            }
        }
    }

    private fun retriever(file: File): MediaMetadataRetriever {
        open?.let { (f, r) -> if (f == file) return r else r.release() }
        open = null
        return MediaMetadataRetriever().also {
            it.setDataSource(file.path)
            open = file to it
        }
    }

    private fun frame(file: File, atMs: Long, long: Boolean): Bitmap? {
        val r = retriever(file)
        // On long files the nearest key frame is enough and many times faster than the exact one.
        val option = if (long) MediaMetadataRetriever.OPTION_CLOSEST_SYNC else MediaMetadataRetriever.OPTION_CLOSEST
        // Ask for a small frame, so a full size one is never held in memory.
        if (Build.VERSION.SDK_INT >= 27) return r.getScaledFrameAtTime(atMs * 1000, option, 224, 112)
        return r.getFrameAtTime(atMs * 1000, option)?.let { full ->
            Bitmap.createScaledBitmap(full, maxOf(1, full.width * 112 / full.height), 112, true)
                .also { if (it !== full) full.recycle() }
        }
    }

    private fun image(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outHeight / (sample * 2) >= 112) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun close() {
        // A picture may still be decoding; then the retriever is left to the garbage collector.
        if (turn.tryLock()) {
            open?.second?.release()
            open = null
            turn.unlock()
        }
    }
}
