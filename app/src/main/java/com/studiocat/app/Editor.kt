@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
fun Editor(store: Store, initial: Project, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var project by remember { mutableStateOf(initial) }
    var selected by remember { mutableIntStateOf(0) }
    var selectedLayer by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var exporter by remember { mutableStateOf<Transformer?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }

    val player = remember { ExoPlayer.Builder(context).build() }
    DisposableEffect(Unit) { onDispose { player.release(); exporter?.cancel() } }
    DisposableEffect(exporter != null) {
        val window = (context as? ComponentActivity)?.window
        if (exporter != null) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    fun update(p: Project) {
        project = p
        selected = selected.coerceIn(0, maxOf(0, p.clips.lastIndex))
        if (p.layer(selectedLayer) == null) selectedLayer = null
    }
    // Debounced, because dragging a layer changes the project on every touch event.
    LaunchedEffect(project) { delay(300); store.save(project) }
    val latest by rememberUpdatedState(project)
    DisposableEffect(Unit) { onDispose { store.save(latest) } }

    // Rebuild the preview playlist whenever the clips change.
    LaunchedEffect(project.clips) {
        player.setMediaItems(project.clips.map { mediaItem(store.media(project.id, it), it) })
        player.prepare()
        if (selected in project.clips.indices) player.seekTo(selected, 0)
    }
    LaunchedEffect(player) {
        while (true) {
            if (player.mediaItemCount > 0) {
                val i = player.currentMediaItemIndex
                positionMs = project.offsetOf(i) + player.currentPosition
                if (player.isPlaying) selected = i
                playing = player.isPlaying
            }
            delay(50)
        }
    }
    LaunchedEffect(exporter) {
        val holder = ProgressHolder()
        while (exporter != null) {
            if (exporter?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress = holder.progress
            delay(200)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val clips = withContext(Dispatchers.IO) { uris.mapNotNull { store.import(project.id, it) } }
            update(project.copy(clips = project.clips + clips))
            val failed = uris.size - clips.size
            if (failed > 0) message = "تعذر استيراد $failed ملف"
            importing = false
        }
    }

    val layerPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        val at = positionMs.coerceIn(0, maxOf(0, project.durationMs - MIN_CLIP_MS))
        scope.launch {
            val layer = withContext(Dispatchers.IO) { store.importLayer(project.id, uri, at) }
            if (layer == null) message = "تعذر استيراد الملف" else {
                project = project.copy(layers = project.layers + layer)
                selectedLayer = layer.id
            }
            importing = false
        }
    }

    val svgaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        val at = positionMs.coerceIn(0, maxOf(0, project.durationMs - MIN_CLIP_MS))
        scope.launch {
            val layer = withContext(Dispatchers.IO) {
                store.importSvga(project.id, uri, at, context.contentResolver)
            }
            if (layer == null) message = "تعذر قراءة ملف SVGA" else {
                project = project.copy(layers = project.layers + layer)
                selectedLayer = layer.id
                picking = false
            }
            importing = false
        }
    }

    fun startExport() {
        player.pause()
        val out = File(context.cacheDir, "StudioCat_${System.currentTimeMillis()}.mp4")
        progress = 0
        try {
            val comp = composition(
                project, { store.media(project.id, it) }, project.ratio.width, project.ratio.height,
                { store.media(project.id, it) },
            )
            exporter = export(context.applicationContext, comp, out) { error ->
                exporter = null
                if (error != null) {
                    out.delete()
                    message = "فشل التصدير: ${error.errorCodeName}"
                } else {
                    saving = true
                    scope.launch {
                        message = withContext(Dispatchers.IO) {
                            runCatching { "تم الحفظ: " + saveToGallery(context, out) }
                                .getOrElse { "تعذر الحفظ: ${it.message}" }
                                .also { out.delete() }
                        }
                        saving = false
                    }
                }
            }
        } catch (e: Exception) {
            message = "فشل التصدير: ${e.message}"
        }
    }

    val busy = importing || saving || exporter != null
    val hasClip = selected in project.clips.indices

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row {
            TextButton(onClick = onClose, enabled = !busy) { Text("رجوع") }
            Spacer(Modifier.weight(1f))
            Button(onClick = { startExport() }, enabled = !busy && project.clips.isNotEmpty()) { Text("تصدير MP4") }
        }
        Preview(
            player, project, { store.media(project.id, it) }, positionMs, playing, selectedLayer,
            onTransform = { layer -> project = project.replace(layer) },
            picking = picking,
            onPicked = { picking = false },
            fileOfPicked = { store.media(project.id, it) },
            modifier = Modifier.fillMaxWidth().weight(1f),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = {
                    if (player.isPlaying) player.pause() else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0, 0)
                        player.play()
                    }
                },
                enabled = !busy && project.clips.isNotEmpty(),
            ) { Text(if (playing) "إيقاف" else "تشغيل") }
            Text(ltr("${time(positionMs)} / ${time(project.durationMs)}"))
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = { update(project.copy(ratio = Ratio.entries[(project.ratio.ordinal + 1) % Ratio.entries.size])) },
                enabled = !busy,
            ) { Text(ltr(project.ratio.label)) }
        }
        Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
        // Timelines run left to right even in an Arabic interface.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).height(72.dp)) {
                project.clips.forEachIndexed { i, clip ->
                    Thumbnail(
                        store.media(project.id, clip), clip,
                        Modifier
                            .width((clip.durationMs / 1000f * 24).coerceIn(48f, 600f).dp)
                            .fillMaxHeight()
                            .padding(horizontal = 1.dp)
                            .then(
                                if (i == selected) Modifier.border(BorderStroke(3.dp, MaterialTheme.colorScheme.primary))
                                else Modifier,
                            )
                            .clickable { selected = i; selectedLayer = null; player.seekTo(i, 0) },
                    )
                }
            }
        }
        LayerPanel(
            project = project,
            selectedId = selectedLayer,
            positionMs = positionMs,
            busy = busy,
            fileOf = { store.media(project.id, it) },
            onSelect = { selectedLayer = it; picking = false },
            onAdd = { layerPicker.launch(arrayOf("video/*", "image/*")) },
            onAddSvga = { svgaPicker.launch(arrayOf("*/*")) },
            picking = picking,
            onPicking = { on ->
                picking = on
                val layer = project.layer(selectedLayer)
                if (on && layer != null) {
                    player.pause()
                    // The layer must be on screen to be touched.
                    if (!layer.visibleAt(positionMs)) {
                        var offset = 0L
                        val i = project.clips.indexOfFirst { c ->
                            (layer.startMs < offset + c.durationMs).also { hit -> if (!hit) offset += c.durationMs }
                        }
                        if (i >= 0) player.seekTo(i, layer.startMs - offset)
                    }
                }
            },
            onChange = { update(it) },
        )
        if (hasClip && selectedLayer == null) {
            val clip = project.clips[selected]
            var range by remember(clip) { mutableStateOf(clip.startMs.toFloat()..clip.endMs.toFloat()) }
            Text("قص: " + ltr("${time(range.start.toLong())} – ${time(range.endInclusive.toLong())}"))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                RangeSlider(
                    value = range,
                    onValueChange = { range = it },
                    valueRange = 0f..clip.sourceMs.toFloat(),
                    onValueChangeFinished = { update(project.trim(selected, range.start.toLong(), range.endInclusive.toLong())) },
                    enabled = !busy,
                )
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { picker.launch(arrayOf("video/*", "image/*")) }, enabled = !busy) { Text("+ استيراد") }
            TextButton(
                onClick = {
                    val i = player.currentMediaItemIndex
                    val next = project.split(i, player.currentPosition, UUID.randomUUID().toString())
                    if (next == project) message = "ضع المؤشر داخل المقطع للتقسيم" else { selected = i; update(next) }
                },
                enabled = !busy && hasClip,
            ) { Text("تقسيم") }
            TextButton(onClick = { val i = selected; selected = (i - 1).coerceAtLeast(0); update(project.move(i, -1)) }, enabled = !busy && selected > 0) { Text("تقديم") }
            TextButton(onClick = { val i = selected; selected = (i + 1).coerceAtMost(project.clips.lastIndex); update(project.move(i, 1)) }, enabled = !busy && selected < project.clips.lastIndex) { Text("تأخير") }
            TextButton(onClick = { update(project.remove(selected)) }, enabled = !busy && hasClip) { Text("حذف المقطع") }
        }
        }
        if (importing || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
    }

    if (exporter != null) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("جاري التصدير… $progress%") },
            text = { LinearProgressIndicator(progress = { progress / 100f }) },
            confirmButton = { TextButton(onClick = { exporter?.cancel(); exporter = null }) { Text("إلغاء") } },
        )
    }
    message?.let {
        AlertDialog(
            onDismissRequest = { message = null },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("حسناً") } },
        )
    }
}

@Composable
private fun Thumbnail(file: File, clip: Clip, modifier: Modifier) {
    val bitmap by produceState<Bitmap?>(null, file, clip.startMs) {
        value = withContext(Dispatchers.IO) { runCatching { thumbnail(file, clip) }.getOrNull() }
    }
    val b = bitmap
    if (b == null) Surface(modifier, color = MaterialTheme.colorScheme.surfaceVariant) {}
    else Image(b.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop)
}

/** Decodes small previews only, to keep memory low on long timelines. */
private fun thumbnail(file: File, clip: Clip): Bitmap? {
    if (clip.kind == Kind.IMAGE) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outHeight / (sample * 2) >= 144) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(file.path)
        r.getFrameAtTime(clip.startMs * 1000)?.let {
            Bitmap.createScaledBitmap(it, maxOf(1, it.width * 144 / it.height), 144, true)
        }
    } finally {
        r.release()
    }
}
