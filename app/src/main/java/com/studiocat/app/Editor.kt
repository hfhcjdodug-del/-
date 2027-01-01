@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import android.os.SystemClock
import android.net.Uri
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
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

private const val NO_SPACE = "ماكو مساحة كافية بالتلفون لهذا المقطع"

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
    var trimming by remember { mutableStateOf(false) }
    var styling by remember { mutableStateOf(false) }
    var importPercent by remember { mutableStateOf<Int?>(null) }
    var importTitle by remember { mutableStateOf("") }
    var importJob by remember { mutableStateOf<Job?>(null) }
    var startedAt by remember { mutableLongStateOf(0) }
    // Picked videos waiting for the user to choose a quality; the flag says they become a layer.
    var pending by remember { mutableStateOf<Pair<List<Uri>, Boolean>?>(null) }
    var choosingQuality by remember { mutableStateOf(false) }
    var savedSize by remember { mutableStateOf("") }
    var selectedAudio by remember { mutableStateOf<String?>(null) }
    val history = remember { History(initial) }
    var historyTick by remember { mutableIntStateOf(0) }

    val player = remember { previewPlayer(context) }
    DisposableEffect(Unit) { onDispose { player.release(); exporter?.cancel() } }
    val working = exporter != null || importJob != null
    DisposableEffect(working) {
        val window = (context as? ComponentActivity)?.window
        if (working) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    fun update(p: Project) {
        project = p
        selected = selected.coerceIn(0, maxOf(0, p.clips.lastIndex))
        if (p.layer(selectedLayer) == null) selectedLayer = null
    }
    // Debounced, because dragging a layer changes the project on every touch event.
    LaunchedEffect(project) {
        delay(300)
        history.commit(project)
        historyTick++
        store.save(project)
    }
    fun step(back: Boolean) {
        history.commit(project)
        val p = if (back) history.undo() else history.redo()
        if (p.layer(selectedLayer) == null) selectedLayer = null
        picking = false
        update(p)
        historyTick++
    }
    LaunchedEffect(project.videoVolume) { player.volume = project.videoVolume }
    AudioPreview(project.audios, { store.media(project.id, it) }, positionMs, playing)
    val latest by rememberUpdatedState(project)
    DisposableEffect(Unit) { onDispose { store.save(latest) } }

    // Rebuild the preview playlist when what plays changes (not for effects or zoom), staying at the same moment.
    val playlist = project.clips.map { listOf(it.file, it.startMs, it.endMs) }
    LaunchedEffect(playlist) {
        val items = project.clips.map { mediaItem(store.media(project.id, it), it) }
        val spot = project.clipAt(positionMs.coerceIn(0, maxOf(0, project.durationMs - 1)))
        if (spot == null) player.setMediaItems(items) else {
            val index = project.clips.indexOfFirst { it.id == spot.first.id }
            player.setMediaItems(items, index, spot.second)
        }
        player.prepare()
    }
    LaunchedEffect(player) {
        while (true) {
            if (player.mediaItemCount > 0) {
                val i = player.currentMediaItemIndex
                positionMs = project.offsetOf(i) + player.currentPosition
                if (player.isPlaying) selected = i
                playing = player.isPlaying
            }
            delay(33)
        }
    }
    LaunchedEffect(exporter) {
        val holder = ProgressHolder()
        while (exporter != null) {
            if (exporter?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress = holder.progress
            delay(200)
        }
    }

    fun runImport(uris: List<Uri>, asLayer: Boolean, quality: ImportQuality) {
        importing = true
        val at = positionMs.coerceIn(0, maxOf(0, project.durationMs - MIN_CLIP_MS))
        importJob = scope.launch {
            var failed = 0
            var full = false
            try {
                uris.forEachIndexed { n, uri ->
                    importTitle = if (uris.size > 1) "جاري إضافة المقطع ${n + 1} من ${uris.size}" else "جاري إضافة المقطع"
                    importPercent = 0
                    startedAt = SystemClock.elapsedRealtime()
                    val size = withContext(Dispatchers.IO) { videoSize(context, uri) }
                    val side = quality.side
                    val clip = try {
                        if (side != null && size != null && minOf(size.first, size.second) > side) {
                            val out = File(store.dir(project.id), "${UUID.randomUUID()}.mp4")
                            shrink(context, uri, size, side, out) { importPercent = it }
                            withContext(Dispatchers.IO) { store.adopt(out) }
                        } else {
                            withContext(Dispatchers.IO) {
                                // ensureActive stops a long copy as soon as it is cancelled.
                                store.import(project.id, uri) { ensureActive(); importPercent = it }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: NoSpaceException) {
                        full = true
                        null
                    } catch (e: Exception) {
                        null
                    }
                    ensureActive()
                    if (!asLayer) {
                        if (clip != null) update(project.copy(clips = project.clips + clip)) else failed++
                    } else {
                        val layer = clip?.let { c -> withContext(Dispatchers.IO) { store.layerOf(project.id, c, at) } }
                        if (layer == null) failed++ else {
                            project = project.copy(layers = project.layers + layer)
                            selectedLayer = layer.id
                        }
                    }
                }
                if (failed > 0) message = if (full) NO_SPACE else "تعذر استيراد $failed ملف"
            } finally {
                importPercent = null
                importJob = null
                importing = false
            }
        }
    }

    /** Videos first ask how sharp they should be kept; pictures go straight in. */
    fun picked(uris: List<Uri>, asLayer: Boolean) {
        if (uris.isEmpty()) return
        scope.launch {
            val video = withContext(Dispatchers.IO) {
                uris.any { uri -> videoSize(context, uri)?.let { minOf(it.first, it.second) > 480 } == true }
            }
            if (video) pending = uris to asLayer else runImport(uris, asLayer, ImportQuality.ORIGINAL)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        picked(uris, false)
    }

    val layerPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        picked(listOfNotNull(uri), true)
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

    /** The exact position, read from the player rather than the last poll. */
    fun now(): Long =
        if (player.mediaItemCount == 0) 0 else project.offsetOf(player.currentMediaItemIndex) + player.currentPosition

    fun seekTimeline(ms: Long) {
        if (project.clips.isEmpty()) return
        var offset = 0L
        var i = 0
        while (i < project.clips.lastIndex && ms >= offset + project.clips[i].durationMs) {
            offset += project.clips[i].durationMs
            i++
        }
        selected = i
        positionMs = ms.coerceIn(0, project.durationMs)
        player.seekTo(i, (ms - offset).coerceIn(0, project.clips[i].durationMs))
    }

    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        val at = positionMs.coerceIn(0, maxOf(0, project.durationMs - MIN_CLIP_MS))
        scope.launch {
            val track = withContext(Dispatchers.IO) { store.importAudio(project.id, uri, at, context.contentResolver) }
            if (track == null) message = "تعذر قراءة ملف الصوت" else {
                project = project.copy(audios = project.audios + track)
                selectedLayer = null
                selectedAudio = track.id
            }
            importing = false
        }
    }

    fun selectLayer(id: String?) {
        selectedAudio = null
        picking = false
        selectedLayer = id
    }

    fun startExport(quality: Quality) {
        player.pause()
        val out = File(context.cacheDir, "StudioCat_${System.currentTimeMillis()}.mp4")
        progress = 0
        startedAt = SystemClock.elapsedRealtime()
        try {
            val (width, height) = canvasSize(project.ratio, quality.side ?: store.sourceSide(project))
            val comp = composition(
                project, { store.media(project.id, it) }, width, height,
                { store.media(project.id, it) },
                { store.media(project.id, it) },
            )
            savedSize = ""
            exporter = export(
                context.applicationContext, comp, out, bitrateFor(width, height),
                onSize = { w, h -> savedSize = "\n" + ltr("$w × $h") },
            ) { error ->
                exporter = null
                if (error != null) {
                    out.delete()
                    message = "فشل التصدير: ${error.errorCodeName}"
                } else {
                    saving = true
                    scope.launch {
                        message = withContext(Dispatchers.IO) {
                            runCatching { "تم الحفظ: " + saveToGallery(context, out) + savedSize }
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

    val trackedLayer = project.layer(selectedLayer)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose, enabled = !busy) { Icon(Icons.back, "رجوع") }
            Text(project.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            AssistChip(
                onClick = { update(project.copy(ratio = Ratio.entries[(project.ratio.ordinal + 1) % Ratio.entries.size])) },
                label = { Text(ltr(project.ratio.label)) },
                enabled = !busy,
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { choosingQuality = true },
                enabled = !busy && project.clips.isNotEmpty(),
                shape = RoundedCornerShape(12.dp),
            ) { Text("تصدير") }
        }
        Preview(
            player, project, { store.media(project.id, it) }, positionMs, playing, selectedLayer,
            onTransform = { layer -> project = project.replace(layer) },
            picking = picking,
            onPicked = { picking = false },
            fileOfPicked = { store.media(project.id, it) },
            modifier = Modifier.fillMaxWidth().weight(1f),
            onEditStart = { if (player.isPlaying) player.pause() },
            now = { now() },
            onZoom = { i, clip ->
                if (!busy && i in project.clips.indices) {
                    project = project.copy(clips = project.clips.toMutableList().also { it[i] = clip })
                }
            },
        )
        trackedLayer?.let { layer ->
            // Keyframe controls; left to right like the timeline below them.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    val t = positionMs - layer.startMs
                    val before = layer.path.lastOrNull { it.t < t - KEY_SNAP_MS }
                    val after = layer.path.firstOrNull { it.t > t + KEY_SNAP_MS }
                    TextButton(
                        onClick = { before?.let { player.pause(); seekTimeline(layer.startMs + it.t) } },
                        enabled = !busy && before != null,
                    ) { Text("◀ ◆") }
                    FilledTonalButton(
                        onClick = {
                            player.pause()
                            val at = now()
                            if (layer.visibleAt(at)) project = project.replace(layer.toggleKey(at))
                            else message = "قدّم المؤشر إلى داخل وقت الطبقة"
                        },
                        enabled = !busy,
                        modifier = Modifier.testTag("key"),
                    ) { Text(if (layer.keyAt(positionMs) == null) "◇+ نقطة" else "◇− حذف النقطة") }
                    TextButton(
                        onClick = { after?.let { player.pause(); seekTimeline(layer.startMs + it.t) } },
                        enabled = !busy && after != null,
                    ) { Text("◆ ▶") }
                }
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(ltr("${time(positionMs)} / ${time(project.durationMs)}"), Modifier.weight(1f))
            FilledIconButton(
                onClick = {
                    if (player.isPlaying) player.pause() else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0, 0)
                        player.play()
                    }
                },
                enabled = !busy && project.clips.isNotEmpty(),
            ) { Icon(if (playing) Icons.pause else Icons.play, if (playing) "إيقاف" else "تشغيل") }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                // Reading the tick redraws these when the history changes.
                historyTick.let {}
                val pending = history.current != project
                IconButton(onClick = { step(true) }, enabled = !busy && (history.canUndo || pending)) {
                    Icon(Icons.undo, "تراجع")
                }
                IconButton(onClick = { step(false) }, enabled = !busy && history.canRedo && !pending) {
                    Icon(Icons.redo, "إعادة")
                }
            }
        }
        Timeline(
            project, { store.media(project.id, it) }, positionMs, selected, selectedLayer,
            onScrub = { player.pause(); seekTimeline(it) },
            // Lets the player draw frames while seeks keep arriving.
            onScrubbing = { player.setScrubbingModeEnabled(it) },
            onClip = { i, at ->
                selectLayer(null)
                // Choosing the clip under the playhead leaves it where it is.
                val from = project.offsetOf(i)
                if (positionMs >= from && positionMs < from + project.clips[i].durationMs) selected = i else {
                    player.pause()
                    seekTimeline(from + at)
                }
            },
            onLayer = { selectLayer(if (it == selectedLayer) null else it) },
            selectedAudio = selectedAudio,
            onAudio = { id ->
                val next = if (id == selectedAudio) null else id
                selectLayer(null)
                trimming = false
                selectedAudio = next
            },
            onMoveAudio = { id, start ->
                val track = project.audios.firstOrNull { it.id == id }
                if (track != null && !busy) {
                    selectedLayer = null
                    selectedAudio = id
                    project = project.replace(track.copy(startMs = start))
                }
            },
            onMoveLayer = { id, start ->
                if (id != selectedLayer) selectLayer(id)
                val layer = project.layer(id)
                // The recorded path counts from the layer's start, so it moves along.
                if (layer != null && !busy) project = project.replace(layer.copy(startMs = start))
            },
        )
        if (trackedLayer != null) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 190.dp).verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
            ) {
                LayerPanel(
                    project = project,
                    selectedId = selectedLayer,
                    positionMs = positionMs,
                    busy = busy,
                    picking = picking,
                    onPicking = { on ->
                        picking = on
                        val layer = project.layer(selectedLayer)
                        if (on && layer != null) {
                            player.pause()
                            // The layer must be on screen to be touched.
                            if (!layer.visibleAt(positionMs)) seekTimeline(layer.startMs)
                        }
                    },
                    onChange = { update(it) },
                )
            }
        } else if (project.audios.any { it.id == selectedAudio }) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 190.dp).verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
            ) {
                AudioPanel(project, selectedAudio, positionMs, busy) { update(it) }
            }
        } else if (styling && hasClip) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 190.dp).verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
            ) {
                ClipFxPanel(project, selected, busy) { update(it) }
            }
        } else if (trimming && hasClip) {
            val clip = project.clips[selected]
            var range by remember(clip) { mutableStateOf(clip.startMs.toFloat()..clip.endMs.toFloat()) }
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("قص المقطع ${selected + 1}: " + ltr("${time(range.start.toLong())} – ${time(range.endInclusive.toLong())}"))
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
        }
        Row(
            Modifier.fillMaxWidth().testTag("toolbar").background(Panel).horizontalScroll(rememberScrollState()).padding(4.dp),
        ) {
            ToolButton(Icons.add, "استيراد", !busy) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
            val song = selectedAudio?.takeIf { id -> project.audios.any { it.id == id } }
            ToolButton(Icons.split, "تقسيم", !busy && (hasClip || trackedLayer != null || song != null)) {
                player.pause()
                val newId = UUID.randomUUID().toString()
                val layerId = selectedLayer
                val i = player.currentMediaItemIndex
                val next = when {
                    layerId != null -> project.splitLayer(layerId, now(), newId)
                    song != null -> project.splitAudio(song, now(), newId)
                    else -> project.split(i, player.currentPosition, newId)
                }
                if (next == project) message = "ضع المؤشر داخل ما تريد تقسيمه" else {
                    if (layerId == null && song == null) selected = i
                    update(next)
                }
            }
            ToolButton(Icons.effects, "مؤثرات", !busy && hasClip) {
                selectLayer(null)
                trimming = false
                styling = !styling
            }
            ToolButton(Icons.layers, "تركيب", !busy && project.clips.isNotEmpty()) {
                selectLayer(null)
                layerPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            ToolButton(Icons.star, "SVGA", !busy && project.clips.isNotEmpty()) {
                selectLayer(null)
                svgaPicker.launch(arrayOf("*/*"))
            }
            ToolButton(Icons.music, "موسيقى", !busy && project.clips.isNotEmpty()) {
                selectLayer(null)
                audioPicker.launch(arrayOf("audio/*"))
            }
            ToolButton(Icons.mute, if (project.videoVolume > 0f) "كتم الفيديو" else "صوت الفيديو", !busy && project.clips.isNotEmpty()) {
                update(project.copy(videoVolume = if (project.videoVolume > 0f) 0f else 1f))
            }
            ToolButton(Icons.trim, "قص", !busy && hasClip) { selectLayer(null); styling = false; trimming = !trimming }
            ToolButton(Icons.earlier, "تقديم", !busy && selected > 0) {
                val i = selected
                selected = (i - 1).coerceAtLeast(0)
                update(project.move(i, -1))
            }
            ToolButton(Icons.later, "تأخير", !busy && selected < project.clips.lastIndex) {
                val i = selected
                selected = (i + 1).coerceAtMost(project.clips.lastIndex)
                update(project.move(i, 1))
            }
            ToolButton(Icons.delete, "حذف المقطع", !busy && hasClip) { update(project.remove(selected)) }
        }
        if (importing || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
    }

    if (choosingQuality) {
        val original by produceState<Int?>(null) {
            value = withContext(Dispatchers.IO) { store.sourceSide(project) }
        }
        AlertDialog(
            onDismissRequest = { choosingQuality = false },
            title = { Text("جودة التصدير") },
            text = {
                Column {
                    Quality.entries.forEach { q ->
                        val side = q.side ?: original
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
                                .background(Tile).clickable(enabled = side != null) {
                                    choosingQuality = false
                                    startExport(q)
                                }.padding(12.dp),
                        ) {
                            Text(q.label)
                            if (side != null) {
                                val (w, h) = canvasSize(project.ratio, side)
                                Text(ltr("$w × $h"), style = MaterialTheme.typography.bodySmall, color = Accent)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingQuality = false }) { Text("إلغاء") } },
        )
    }

    importPercent?.let { percent ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("$importTitle… " + ltr("$percent%")) },
            text = {
                Column {
                    LinearProgressIndicator(progress = { percent / 100f }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text(timeLeft(percent, SystemClock.elapsedRealtime() - startedAt))
                }
            },
            confirmButton = { TextButton(onClick = { importJob?.cancel() }) { Text("إلغاء") } },
        )
    }
    pending?.let { (uris, asLayer) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("دقة المقطع") },
            text = {
                Column {
                    ImportQuality.entries.forEach { q ->
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
                                .background(Tile).clickable { pending = null; runImport(uris, asLayer, q) }.padding(12.dp),
                        ) {
                            Text(q.label)
                            Text(q.detail, style = MaterialTheme.typography.bodySmall, color = Accent)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pending = null }) { Text("إلغاء") } },
        )
    }

    if (exporter != null) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("جاري التصدير… $progress%") },
            text = {
                Column {
                    LinearProgressIndicator(progress = { progress / 100f }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text(timeLeft(progress, SystemClock.elapsedRealtime() - startedAt))
                    Text("خلي التطبيق مفتوح لحد ما يخلص", style = MaterialTheme.typography.bodySmall)
                }
            },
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

