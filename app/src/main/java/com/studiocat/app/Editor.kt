@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import android.os.SystemClock
import android.net.Uri
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val view = LocalView.current
    // Turned sideways, the system bars step aside so the video gets the whole screen.
    DisposableEffect(landscape) {
        val bars = (context as? ComponentActivity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        if (landscape) {
            bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    var leaving by remember { mutableStateOf(false) }
    // Smart tracking: whether the user is pointing at someone, where they touched, and the work in progress.
    var aiming by remember { mutableStateOf(false) }
    var aimPoints by remember { mutableStateOf(listOf<Pair<Float, Float>>()) }
    var followJob by remember { mutableStateOf<Job?>(null) }
    var followPercent by remember { mutableIntStateOf(0) }
    val haptics = LocalHapticFeedback.current
    var layerOptions by remember { mutableStateOf(false) }
    var precision by remember { mutableStateOf(false) }
    LaunchedEffect(selectedLayer) { layerOptions = false; precision = false; aiming = false }
    // The touches belong to one frame.
    LaunchedEffect(positionMs, aiming) { aimPoints = emptyList() }
    var selectedAudio by remember { mutableStateOf<String?>(null) }
    val history = remember { History(initial) }
    var historyTick by remember { mutableIntStateOf(0) }

    val timeline = remember { TimelinePlayer(previewPlayer(context), previewPlayer(context)) }
    DisposableEffect(Unit) { onDispose { timeline.players.forEach { it.release() }; exporter?.cancel() } }
    val working = exporter != null || importJob != null || followJob != null
    DisposableEffect(working) {
        val window = (context as? ComponentActivity)?.window
        if (working) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (working) WorkService.start(context.applicationContext)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (working) WorkService.stop(context.applicationContext)
        }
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
    // Turning the phone makes new video views; seeking in place draws the frame on them.
    LaunchedEffect(landscape) {
        delay(400)
        if (!timeline.playing) timeline.players.forEach { if (it.mediaItemCount > 0) it.seekTo(it.currentPosition) }
    }
    LaunchedEffect(project.videoVolume) { timeline.players.forEach { it.volume = project.videoVolume } }
    AudioPreview(project.audios, { store.media(project.id, it) }, positionMs, playing)
    val latest by rememberUpdatedState(project)
    DisposableEffect(Unit) { onDispose { store.save(latest) } }

    // Rebuild the preview playlist when what plays changes (not for effects, zoom or cuts),
    // staying at the same moment.
    val playlist = project.playlist.map { listOf(it.file, it.startMs, it.endMs) }
    LaunchedEffect(playlist) {
        timeline.set(project.playlist, { store.media(project.id, it) }, positionMs)
    }
    LaunchedEffect(timeline) {
        while (true) {
            val wait = timeline.tick()
            if (timeline.player.mediaItemCount > 0) {
                positionMs = timeline.positionMs
                if (timeline.playing) selected = project.indexAt(positionMs)
                playing = timeline.playing
            }
            delay(wait)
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
        timeline.positionMs

    fun seekTimeline(ms: Long) {
        if (project.clips.isEmpty()) return
        selected = project.indexAt(ms)
        positionMs = ms.coerceIn(0, project.durationMs)
        timeline.seek(positionMs)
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

    fun startAim() {
        val layer = project.layer(selectedLayer) ?: return
        timeline.pause()
        val at = now()
        val clip = project.clipAt(at)?.first
        when {
            !layer.visibleAt(at) -> message = "قدّم المؤشر إلى داخل وقت الطبقة"
            clip?.kind != Kind.VIDEO -> message = "التتبع يشتغل على الفيديو، مو على الصورة"
            else -> {
                picking = false
                layerOptions = false
                precision = false
                aiming = true
            }
        }
    }

    fun startFollow() {
        val id = selectedLayer ?: return
        val points = aimPoints
        val from = now()
        val source = project
        aiming = false
        followPercent = 0
        startedAt = SystemClock.elapsedRealtime()
        followJob = scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    follow(source, id, { store.media(source.id, it) }, points, from) {
                        ensureActive()
                        followPercent = it
                    }
                }
                project = project.replace(result.layer)
                result.lostAtMs?.let {
                    seekTimeline(it)
                    message = "ضاع الشخص هنا. أشر عليه مرة ثانية (تتبع ذكي) وأكمل من هذا المكان."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "تعذر التتبع: ${e.message}"
            } finally {
                followJob = null
            }
        }
    }

    BackHandler { if (aiming) aiming = false else leaving = true }

    fun startExport(quality: Quality) {
        timeline.pause()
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
            val need = spaceForExport(width, height, project.durationMs)
            val free = context.cacheDir.usableSpace
            if (free < need) {
                message = "ماكو مساحة كافية للتصدير: يحتاج " + ltr(size(need)) + " والفاضي " + ltr(size(free)) +
                    ". فرّغ مساحة أو اختار جودة أقل."
                return
            }
            exporter = export(
                context.applicationContext, comp, out, bitrateFor(width, height, project.durationMs),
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

    val busy = importing || saving || exporter != null || followJob != null
    val hasClip = selected in project.clips.indices

    val trackedLayer = project.layer(selectedLayer)
    // Sideways, panels float over the video's side, so it never changes size. A layer's options open on request.
    val panelOpen = if (trackedLayer != null) layerOptions else
        project.audios.any { it.id == selectedAudio } || ((styling || trimming) && hasClip)

    // The same pieces are arranged one above the other when upright, and around the video when turned.
    @Composable
    fun BackButton() = IconButton(onClick = { leaving = true }, enabled = !busy) { Icon(Icons.back, "رجوع") }

    @Composable
    fun RatioChip() = AssistChip(
        onClick = { update(project.copy(ratio = Ratio.entries[(project.ratio.ordinal + 1) % Ratio.entries.size])) },
        label = { Text(ltr(project.ratio.label)) },
        enabled = !busy,
    )

    @Composable
    fun ExportButton() = Button(
        onClick = { choosingQuality = true },
        enabled = !busy && project.clips.isNotEmpty(),
        shape = RoundedCornerShape(12.dp),
    ) { Text("تصدير") }

    @Composable
    fun PlayButton() = FilledIconButton(
        onClick = {
            if (timeline.playing) timeline.pause() else timeline.play()
        },
        enabled = !busy && project.clips.isNotEmpty(),
    ) { Icon(if (playing) Icons.pause else Icons.play, if (playing) "إيقاف" else "تشغيل") }

    @Composable
    fun UndoRedo() {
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

    @Composable
    fun PreviewArea(modifier: Modifier) {
        // The arrows lie over the preview, so the video keeps its size.
        Box(modifier) {
        Preview(
            timeline.players, timeline.active, project, { store.media(project.id, it) }, positionMs, playing, selectedLayer,
            onTransform = { layer -> project = project.replace(layer) },
            picking = picking,
            onPicked = { picking = false },
            fileOfPicked = { store.media(project.id, it) },
            modifier = Modifier.fillMaxSize(),
            onEditStart = { if (timeline.playing) timeline.pause() },
            now = { now() },
            onAim = if (!aiming) null else { px, py ->
                // Felt, not seen: no marks over the picture.
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                if (aimPoints.size < 8) aimPoints = aimPoints + (px to py)
            },
            onZoom = { i, clip ->
                if (!busy && i in project.clips.indices) {
                    project = project.copy(clips = project.clips.toMutableList().also { it[i] = clip })
                }
            },
        )
        if (precision && trackedLayer != null && !picking) {
            PrecisionArrows(
                positionMs,
                onNudge = { dx, dy ->
                    timeline.pause()
                    // Read when pressed: a held arrow keeps calling this.
                    val layer = project.layer(selectedLayer)
                    val at = positionMs
                    if (layer != null && !busy && layer.visibleAt(at)) {
                        val seen = layer.at(at)
                        project = project.replace(layer.place(at, seen.x + dx, seen.y + dy, seen.scale, seen.rotation))
                    }
                },
                onStep = { by ->
                    timeline.pause()
                    seekTimeline((positionMs + by).coerceIn(0, maxOf(0, project.durationMs - 1)))
                },
                modifier = Modifier.matchParentSize(),
            )
        }
        if (aiming) {
            Surface(Modifier.align(Alignment.TopCenter).padding(6.dp), shape = RoundedCornerShape(12.dp), color = Panel.copy(alpha = 0.9f)) {
                Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (aimPoints.isEmpty()) "المس الشخص بكم مكان (راسه، صدره، رجله)" else "أشرت ${aimPoints.size} · كمّل أو ابدأ",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row {
                        TextButton(onClick = { startFollow() }, enabled = aimPoints.isNotEmpty(), modifier = Modifier.testTag("follow-start")) { Text("ابدأ التتبع") }
                        TextButton(onClick = { aiming = false }) { Text("إلغاء") }
                    }
                }
            }
        }
        }
    }

    @Composable
    fun KeyControls(upright: Boolean) {
        trackedLayer?.let { layer ->
            // Left to right like the timeline.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                val t = positionMs - layer.startMs
                val before = layer.path.lastOrNull { it.t < t - KEY_SNAP_MS }
                val after = layer.path.firstOrNull { it.t > t + KEY_SNAP_MS }
                @Composable
                fun Previous() {
                    TextButton(
                        onClick = { before?.let { timeline.pause(); seekTimeline(layer.startMs + it.t) } },
                        enabled = !busy && before != null,
                    ) { Text("◀ ◆") }
                }
                @Composable
                fun Toggle() {
                    FilledTonalButton(
                        onClick = {
                            timeline.pause()
                            val at = now()
                            if (layer.visibleAt(at)) {
                                // Adding a point opens the fine arrows.
                                if (layer.keyAt(at) == null) precision = true
                                project = project.replace(layer.toggleKey(at))
                            } else message = "قدّم المؤشر إلى داخل وقت الطبقة"
                        },
                        enabled = !busy,
                        modifier = Modifier.testTag("key"),
                    ) { Text(if (layer.keyAt(positionMs) == null) "◇+ نقطة" else "◇− حذف النقطة") }
                }
                @Composable
                fun Arrows() {
                    TextButton(onClick = { precision = !precision }, modifier = Modifier.testTag("arrows")) {
                        Text(if (precision) "✕ أسهم" else "✥ أسهم")
                    }
                }
                @Composable
                fun Next() {
                    TextButton(
                        onClick = { after?.let { timeline.pause(); seekTimeline(layer.startMs + it.t) } },
                        enabled = !busy && after != null,
                    ) { Text("◆ ▶") }
                }
                if (upright) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { Previous(); Toggle(); Next(); Arrows() }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Toggle()
                        Row { Previous(); Next() }
                        Arrows()
                    }
                }
            }
        }
    }

    @Composable
    fun Strip() {
        Timeline(
            project, { store.media(project.id, it) }, positionMs, selected, selectedLayer,
            compact = landscape,
            onScrub = { timeline.pause(); seekTimeline(it) },
            // Lets the player draw frames while seeks keep arriving.
            onScrubbing = { on -> timeline.players.forEach { it.setScrubbingModeEnabled(on) } },
            onClip = { i, at ->
                selectLayer(null)
                // Choosing the clip under the playhead leaves it where it is.
                val from = project.offsetOf(i)
                if (positionMs >= from && positionMs < from + project.clips[i].durationMs) selected = i else {
                    timeline.pause()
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
            onResizeLayer = { id, duration ->
                if (id != selectedLayer) selectLayer(id)
                val layer = project.layer(id)
                if (layer != null && !busy) {
                    // A video cannot be shown for longer than its file; nothing goes past the last clip.
                    val file = if (layer.kind == Kind.VIDEO) layer.sourceMs - layer.fromMs else Long.MAX_VALUE
                    val most = minOf(file, project.durationMs - layer.startMs).coerceAtLeast(MIN_CLIP_MS)
                    project = project.replace(layer.copy(durationMs = duration.coerceIn(MIN_CLIP_MS, most)))
                }
            },
            onMoveLayer = { id, start ->
                if (id != selectedLayer) selectLayer(id)
                val layer = project.layer(id)
                // The recorded path counts from the layer's start, so it moves along.
                if (layer != null && !busy) project = project.replace(layer.copy(startMs = start))
            },
        )
    }

    @Composable
    fun Panels(box: Modifier) {
        if (trackedLayer != null) {
            Column(
                box,
            ) {
                LayerPanel(
                    project = project,
                    selectedId = selectedLayer,
                    positionMs = positionMs,
                    busy = busy,
                    picking = picking,
                    onPicking = { on ->
                        picking = on
                        // The video must be free to be touched.
                        if (on) layerOptions = false
                        val layer = project.layer(selectedLayer)
                        if (on && layer != null) {
                            timeline.pause()
                            // The layer must be on screen to be touched.
                            if (!layer.visibleAt(positionMs)) seekTimeline(layer.startMs)
                        }
                    },
                    onChange = { update(it) },
                    onAim = { startAim() },
                    onSelect = { selectLayer(it) },
                )
            }
        } else if (project.audios.any { it.id == selectedAudio }) {
            Column(
                box,
            ) {
                AudioPanel(project, selectedAudio, positionMs, busy) { update(it) }
            }
        } else if (styling && hasClip) {
            Column(
                box,
            ) {
                ClipFxPanel(project, selected, busy) { update(it) }
            }
        } else if (trimming && hasClip) {
            val clip = project.clips[selected]
            var range by remember(clip) { mutableStateOf(clip.startMs.toFloat()..clip.endMs.toFloat()) }
            Column(box) {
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
    }

    @Composable
    fun Tools() {
        @Composable
        fun Tool(image: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) =
            ToolButton(image, label, enabled, compact = landscape, onClick = onClick)

            Tool(Icons.add, "استيراد", !busy) { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
            val song = selectedAudio?.takeIf { id -> project.audios.any { it.id == id } }
            Tool(Icons.split, "تقسيم", !busy && (hasClip || trackedLayer != null || song != null)) {
                timeline.pause()
                val newId = UUID.randomUUID().toString()
                val layerId = selectedLayer
                val at = now()
                val i = project.indexAt(at)
                val next = when {
                    layerId != null -> project.splitLayer(layerId, now(), newId)
                    song != null -> project.splitAudio(song, now(), newId)
                    else -> project.split(i, at - project.offsetOf(i), newId)
                }
                if (next == project) message = "ضع المؤشر داخل ما تريد تقسيمه" else {
                    if (layerId == null && song == null) selected = i
                    update(next)
                }
            }
            Tool(Icons.effects, "مؤثرات", !busy && hasClip) {
                selectLayer(null)
                trimming = false
                styling = !styling
            }
            Tool(Icons.layers, "تركيب", !busy && project.clips.isNotEmpty()) {
                selectLayer(null)
                layerPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }
            Tool(Icons.star, "SVGA", !busy && project.clips.isNotEmpty()) {
                selectLayer(null)
                svgaPicker.launch(arrayOf("*/*"))
            }
            Tool(Icons.music, "موسيقى", !busy && project.clips.isNotEmpty()) {
                selectLayer(null)
                audioPicker.launch(arrayOf("audio/*"))
            }
            Tool(Icons.mute, if (project.videoVolume > 0f) "كتم الفيديو" else "صوت الفيديو", !busy && project.clips.isNotEmpty()) {
                update(project.copy(videoVolume = if (project.videoVolume > 0f) 0f else 1f))
            }
            Tool(Icons.trim, "قص", !busy && hasClip) { selectLayer(null); styling = false; trimming = !trimming }
            Tool(Icons.earlier, "تقديم", !busy && selected > 0) {
                val i = selected
                selected = (i - 1).coerceAtLeast(0)
                update(project.move(i, -1))
            }
            Tool(Icons.later, "تأخير", !busy && selected < project.clips.lastIndex) {
                val i = selected
                selected = (i + 1).coerceAtMost(project.clips.lastIndex)
                update(project.move(i, 1))
            }
            Tool(Icons.delete, "حذف المقطع", !busy && hasClip) { update(project.remove(selected)) }
    }

    if (landscape) {
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(104.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                BackButton()
                ExportButton()
                if (trackedLayer == null) RatioChip()
                Spacer(Modifier.weight(1f))
                if (trackedLayer != null) {
                    KeyControls(upright = false)
                    TextButton(onClick = { layerOptions = !layerOptions }) { Text(if (layerOptions) "إغلاق" else "خيارات") }
                }
                PlayButton()
                Text(ltr(time(positionMs)), style = MaterialTheme.typography.labelMedium)
                if (trackedLayer == null) {
                    Text(ltr(time(project.durationMs)), style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                }
                Spacer(Modifier.weight(1f))
                Row { UndoRedo() }
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Column(Modifier.fillMaxSize()) {
                    PreviewArea(Modifier.fillMaxWidth().weight(1f))
                    Strip()
                    if (importing || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (panelOpen) {
                    Surface(
                        Modifier.align(Alignment.CenterEnd).width(230.dp).fillMaxHeight(),
                        color = Panel.copy(alpha = 0.95f),
                    ) {
                        Panels(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp))
                    }
                }
            }
            Column(
                Modifier.fillMaxHeight().testTag("toolbar").background(Panel).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { Tools() }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                BackButton()
                Text(project.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                RatioChip()
                Spacer(Modifier.width(8.dp))
                ExportButton()
            }
            PreviewArea(Modifier.fillMaxWidth().weight(1f))
            KeyControls(upright = true)
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(ltr("${time(positionMs)} / ${time(project.durationMs)}"), Modifier.weight(1f))
                PlayButton()
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) { UndoRedo() }
            }
            Strip()
            Panels(Modifier.fillMaxWidth().heightIn(max = 190.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp))
            Row(
                Modifier.fillMaxWidth().testTag("toolbar").background(Panel).horizontalScroll(rememberScrollState()).padding(4.dp),
            ) { Tools() }
            if (importing || saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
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
                                Text(
                                    ltr("$w × $h · ≈ " + size(exportBytes(w, h, project.durationMs))),
                                    style = MaterialTheme.typography.bodySmall, color = Accent,
                                )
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
                    Text("المقاطع الطويلة تاخذ وقت، خلي التلفون على الشاحن ولا تسد التطبيق", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { exporter?.cancel(); exporter = null }) { Text("إلغاء") } },
        )
    }
    if (followJob != null) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("جاري التتبع… " + ltr("$followPercent%")) },
            text = {
                Column {
                    LinearProgressIndicator(progress = { followPercent / 100f }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text(timeLeft(followPercent, SystemClock.elapsedRealtime() - startedAt))
                }
            },
            confirmButton = { TextButton(onClick = { followJob?.cancel() }) { Text("إلغاء") } },
        )
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text("تأكيد الخروج") },
            text = { Text("تريد تطلع من المشروع؟ شغلك محفوظ.") },
            confirmButton = {
                TextButton(onClick = { leaving = false; onClose() }, modifier = Modifier.testTag("leave")) { Text("خروج") }
            },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("البقاء") } },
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

