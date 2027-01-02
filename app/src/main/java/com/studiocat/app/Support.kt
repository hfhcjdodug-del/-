@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import java.io.File

/**
 * A player for local files. The default one keeps up to 50 seconds of video in memory, which with large
 * clips runs the app out of memory about half a minute after opening them.
 */
fun previewPlayer(context: Context): ExoPlayer = ExoPlayer.Builder(context)
    .setLoadControl(
        DefaultLoadControl.Builder()
            .setBufferDurationsMs(1_500, 5_000, 500, 1_000)
            .setTargetBufferBytes(24 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build(),
    )
    .build()

enum class ImportQuality(val label: String, val detail: String, val side: Int?) {
    ORIGINAL("نفس الدقة", "بدون تغيير، وتضاف أسرع", null),
    MEDIUM("متوسطة 720p", "أخف على التطبيق", 720),
    LOW("منخفضة 480p", "الأخف، للتلفون الضعيف أو المقاطع الطويلة", 480),
}

/** Width and height of a picked video as it is displayed, or null if it is not a readable video. */
fun videoSize(context: Context, uri: Uri): Pair<Int, Int>? {
    if (context.contentResolver.getType(uri)?.startsWith("image/") == true) return null
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(context, uri)
        fun meta(key: Int) = r.extractMetadata(key)?.toInt() ?: 0
        val w = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val h = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        if (w <= 0 || h <= 0) null
        else if (meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0) h to w else w to h
    } catch (e: Exception) {
        null
    } finally {
        r.release()
    }
}

/** Re-encodes a video so that its shorter side is [side]. Call on the main thread. */
suspend fun shrink(context: Context, uri: Uri, size: Pair<Int, Int>, side: Int, out: File, onProgress: (Int) -> Unit) {
    val scale = side.toFloat() / minOf(size.first, size.second)
    fun even(v: Int) = (v * scale).toInt() / 2 * 2
    val frame = Presentation.createForWidthAndHeight(even(size.first), even(size.second), Presentation.LAYOUT_SCALE_TO_FIT)
    val done = CompletableDeferred<ExportException?>()
    val transformer = Transformer.Builder(context.applicationContext)
        .setVideoMimeType(MimeTypes.VIDEO_H264)
        .setAudioMimeType(MimeTypes.AUDIO_AAC)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                done.complete(null)
            }
            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                done.complete(exportException)
            }
        })
        .build()
    transformer.start(
        EditedMediaItem.Builder(MediaItem.fromUri(uri)).setEffects(Effects(emptyList(), listOf(frame))).build(),
        out.path,
    )
    try {
        val holder = ProgressHolder()
        while (!done.isCompleted) {
            if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
            delay(300)
        }
        done.await()?.let { throw it }
    } catch (e: Throwable) {
        transformer.cancel()
        out.delete()
        throw e
    }
}

/** "About this much left", judged from how long the finished part took. */
fun timeLeft(percent: Int, elapsedMs: Long): String {
    if (percent < 2 || elapsedMs < 2_000) return "دنحسب الوقت الباقي…"
    val seconds = (elapsedMs * (100 - percent) / percent / 1000).coerceAtLeast(1)
    val left = if (seconds >= 3600) "${seconds / 3600} ساعة و ${seconds % 3600 / 60} دقيقة" else
        if (seconds < 60) "$seconds ثانية" else "${seconds / 60} دقيقة و ${seconds % 60} ثانية"
    return "باقي تقريباً $left"
}

/** Remembers why the app stopped, so that it can be shown and copied at the next start. */
object CrashLog {
    private var installed = false

    private fun file(context: Context) = File(context.filesDir, "crash.txt")

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { file(app).writeText(describe(error.stackTraceToString().take(4_000))) }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun describe(what: String) =
        "Studio Cat ${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}\n$what"

    /** The report of the last stop, once; null if the app closed normally. */
    fun take(context: Context): String? {
        val prefs = context.getSharedPreferences("crash", Context.MODE_PRIVATE)
        val seen = prefs.getLong("seen", 0)
        prefs.edit().putLong("seen", System.currentTimeMillis()).apply()
        val saved = file(context).takeIf { it.exists() }?.let { f -> f.readText().also { f.delete() } }
        if (saved != null) return saved
        // Crashes inside the video system or for lack of memory never reach the handler above.
        if (Build.VERSION.SDK_INT < 30 || seen == 0L) return null
        val exit = context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return null
        val name = when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
            ApplicationExitInfo.REASON_ANR -> "not responding"
            else -> return null
        }
        return if (exit.timestamp <= seen) null else describe("$name · ${exit.description} · ${exit.pss / 1024} MB")
    }
}
