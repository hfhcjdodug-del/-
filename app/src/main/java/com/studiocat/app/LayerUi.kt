@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Clip player with the layers on top. Dragging and pinching move the selected layer. */
@Composable
fun Preview(
    players: List<Player>,
    active: Int,
    project: Project,
    fileOf: (Layer) -> File,
    positionMs: Long,
    playing: Boolean,
    selectedId: String?,
    onTransform: (Layer) -> Unit,
    picking: Boolean,
    onPicked: () -> Unit,
    fileOfPicked: (Layer) -> File,
    modifier: Modifier,
    onEditStart: () -> Unit = {},
    now: () -> Long = { positionMs },
    onZoom: (Int, Clip) -> Unit = { _, _ -> },
    /** Set while the user points at a person: each touch is reported, and nothing is drawn. */
    onAim: ((Float, Float) -> Unit)? = null,
) {
    val aim by rememberUpdatedState(onAim)
    val zoomClip by rememberUpdatedState(onZoom)
    val current by rememberUpdatedState(project)
    val selected by rememberUpdatedState(selectedId)
    val change by rememberUpdatedState(onTransform)
    val clock by rememberUpdatedState(now)
    val editing by rememberUpdatedState(onEditStart)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Box(
                Modifier.aspectRatio(project.ratio.width.toFloat() / project.ratio.height)
                    .clipToBounds().background(Color.Black),
            ) {
                // TextureView players (set in XML), so that they can be moved and coloured like the export.
                players.forEachIndexed { n, player ->
                    AndroidView(
                        factory = {
                            (LayoutInflater.from(it).inflate(R.layout.player, null) as PlayerView)
                                .apply {
                                    this.player = player
                                    setKeepContentOnPlayerReset(true)
                                }
                        },
                        onRelease = { it.player = null },
                        update = { view ->
                            view.show(project.clipAt(positionMs)?.let { (clip, t) -> clip.lookAt(t) })
                            // The waiting one stays barely visible: a fully transparent view is not drawn,
                            // and would have no picture ready when its turn comes.
                            if (n != active) view.alpha = 0.004f
                        },
                        modifier = Modifier.zIndex(if (n == active) 1f else 0f).fillMaxSize(),
                    )
                }
                AndroidView(
                    factory = { LayersView(it) },
                    update = { it.show(project.layers, fileOf, positionMs, playing) },
                    modifier = Modifier.zIndex(2f).fillMaxSize(),
                )
                val target = project.layer(selectedId)
                if (onAim != null) {
                    Box(
                        Modifier.zIndex(3f).fillMaxSize().testTag("aim").pointerInput(Unit) {
                            detectTapGestures { aim?.invoke(it.x / size.width, it.y / size.height) }
                        },
                    )
                } else if (picking && target != null) {
                    Box(Modifier.zIndex(3f).fillMaxSize()) {
                        Eyedropper(target, fileOfPicked(target), positionMs, { change(it) }, onPicked)
                    }
                } else {
                    Box(
                        Modifier.zIndex(3f).fillMaxSize().testTag("preview").pointerInput(Unit) {
                            detectTransformGestures { centroid, pan, zoom, rotation ->
                                val l = current.layer(selected)
                                if (l == null) {
                                    // No layer chosen: the fingers zoom into the clip itself.
                                    val shown = current.clipAt(clock())?.first ?: return@detectTransformGestures
                                    val i = current.clips.indexOfFirst { it.id == shown.id }
                                    val next = shown.zoomed(
                                        zoom, centroid.x / size.width - 0.5f, centroid.y / size.height - 0.5f,
                                        pan.x / size.width, pan.y / size.height,
                                    )
                                    if (next != shown) { editing(); zoomClip(i, next) }
                                    return@detectTransformGestures
                                }
                                editing()
                                val at = clock()
                                if (!l.visibleAt(at)) return@detectTransformGestures
                                val seen = l.at(at)
                                change(
                                    l.place(
                                        at,
                                        (seen.x + pan.x / size.width).coerceIn(-0.5f, 1.5f),
                                        (seen.y + pan.y / size.height).coerceIn(-0.5f, 1.5f),
                                        (seen.scale * zoom).coerceIn(0.05f, 8f),
                                        seen.rotation + rotation,
                                    ),
                                )
                            }
                        },
                    )
                }
                val zoomed = if (selectedId == null) project.clipAt(positionMs)?.first?.takeIf { it.zoom > 1.01f } else null
                if (zoomed != null) {
                    AssistChip(
                        onClick = {
                            zoomClip(
                                project.clips.indexOfFirst { it.id == zoomed.id },
                                zoomed.copy(zoom = 1f, panX = 0f, panY = 0f),
                            )
                        },
                        label = { Text("إلغاء التقريب " + ltr("%.1f×".format(java.util.Locale.US, zoomed.zoom))) },
                        modifier = Modifier.align(Alignment.TopCenter),
                        colors = AssistChipDefaults.assistChipColors(containerColor = Color(0xAA000000), labelColor = Color.White),
                    )
                }
            }
        }
    }
}

/**
 * Touch or drag on the layer in the preview: the colour under the finger is keyed out at once.
 * Colours come from the layer's own picture, so already removed areas can be picked again.
 */
@Composable
private fun Eyedropper(layer: Layer, file: File, positionMs: Long, onChange: (Layer) -> Unit, onDone: () -> Unit) {
    val atMs = layer.mediaMs(positionMs).coerceIn(layer.fromMs, maxOf(layer.fromMs, layer.sourceMs))
    val frame by produceState<Bitmap?>(null, layer.id, atMs) {
        value = withContext(Dispatchers.IO) { runCatching { layerFrame(file, layer.kind, atMs) }.getOrNull() }
    }
    val current by rememberUpdatedState(layer)
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    var finger by remember { mutableStateOf<Offset?>(null) }
    val atMsNow by rememberUpdatedState(atMs)
    val bitmap = frame
    Canvas(
        Modifier.fillMaxSize().testTag("eyedropper").pointerInput(bitmap) {
            if (bitmap == null) return@pointerInput
            awaitEachGesture {
                var change1 = awaitFirstDown()
                var picked = false
                while (true) {
                    finger = change1.position
                    val uv = current.at(current.startMs + atMsNow - current.fromMs).uvAt(size.width, size.height, change1.position.x, change1.position.y)
                    val color = uv?.let { sample(bitmap, it.first, it.second) }
                    if (color != null) {
                        picked = true
                        change(current.copy(chroma = current.chroma.copy(enabled = true, color = color)))
                    }
                    change1.consume()
                    if (!change1.pressed) break
                    change1 = awaitPointerEvent().changes.firstOrNull { it.id == change1.id } ?: break
                }
                finger = null
                if (picked) done()
            }
        },
    ) {
        finger?.let {
            val at = Offset(it.x, it.y - 56.dp.toPx())
            drawCircle(Color(current.chroma.color), 24.dp.toPx(), at)
            drawCircle(Color.White, 24.dp.toPx(), at, style = Stroke(3.dp.toPx()))
        }
    }
}

/** Average of a few opaque pixels around the point, to ignore video noise. */
private fun sample(bitmap: Bitmap, u: Float, v: Float): Int? {
    val cx = (u * (bitmap.width - 1)).toInt()
    val cy = (v * (bitmap.height - 1)).toInt()
    var r = 0
    var g = 0
    var b = 0
    var n = 0
    for (y in maxOf(0, cy - 2)..minOf(bitmap.height - 1, cy + 2)) {
        for (x in maxOf(0, cx - 2)..minOf(bitmap.width - 1, cx + 2)) {
            val p = bitmap.getPixel(x, y)
            if (android.graphics.Color.alpha(p) < 128) continue
            r += android.graphics.Color.red(p)
            g += android.graphics.Color.green(p)
            b += android.graphics.Color.blue(p)
            n++
        }
    }
    return if (n == 0) null else android.graphics.Color.rgb(r / n, g / n, b / n)
}

/** The preview's version of the export shader's clip effects. */
private fun PlayerView.show(look: Look?) {
    val pose = look?.pose ?: Pose()
    translationX = pose.dx * width
    translationY = pose.dy * height
    scaleX = pose.scale
    scaleY = pose.scale
    rotation = pose.rotation
    alpha = pose.alpha
    val filter = look?.filter ?: ClipFilter.NONE
    if (tag != filter) {
        tag = filter
        if (filter == ClipFilter.NONE) setLayerType(View.LAYER_TYPE_NONE, null) else setLayerType(
            View.LAYER_TYPE_HARDWARE,
            Paint().apply { colorFilter = ColorMatrixColorFilter(filter.matrix()) },
        )
    }
    if (Build.VERSION.SDK_INT >= 31) {
        val sigma = (look?.blur ?: 0f) * height
        setRenderEffect(
            if (sigma <= 0.5f) null else ((sigma - 0.5f) / 0.57735f).let { RenderEffect.createBlurEffect(it, it, Shader.TileMode.CLAMP) },
        )
    }
}

/** A labelled row of choices. */
@Composable
fun <T> Chips(title: String, options: List<T>, chosen: T, label: (T) -> String, busy: Boolean, onChoose: (T) -> Unit) {
    Text(title, style = MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { option ->
            FilterChip(
                selected = option == chosen, onClick = { onChoose(option) }, enabled = !busy,
                label = { Text(label(option)) },
            )
        }
    }
}

@Composable
fun ClipFxPanel(project: Project, index: Int, busy: Boolean, onChange: (Project) -> Unit) {
    val clip = project.clips.getOrNull(index) ?: return
    fun set(c: Clip) = onChange(project.copy(clips = project.clips.toMutableList().also { it[index] = c }))
    Text("مؤثرات المقطع ${index + 1}")
    Chips("دخولية", Entrance.entries.filter { !it.layerOnly }, clip.entrance, { it.label }, busy) { set(clip.copy(entrance = it)) }
    Chips("فلتر", ClipFilter.entries, clip.filter, { it.label }, busy) { set(clip.copy(filter = it)) }
    Chips("تأثير", ClipEffect.entries, clip.effect, { it.label }, busy) { set(clip.copy(effect = it)) }
    TextButton(
        onClick = {
            onChange(
                project.copy(
                    clips = project.clips.map { it.copy(entrance = clip.entrance, filter = clip.filter, effect = clip.effect) },
                ),
            )
        },
        enabled = !busy && project.clips.size > 1,
    ) { Text("طبّق على كل المقاطع") }
}

private val KEY_COLORS = listOf(0xFF00FF00, 0xFF0000FF, 0xFFFFFFFF, 0xFF000000).map { it.toInt() }

@Composable
fun LayerPanel(
    project: Project,
    selectedId: String?,
    positionMs: Long,
    busy: Boolean,
    picking: Boolean,
    onPicking: (Boolean) -> Unit,
    onChange: (Project) -> Unit,
    onAim: () -> Unit = {},
    onSelect: (String) -> Unit = {},
) {
    val layer = project.layer(selectedId) ?: return
    fun set(l: Layer) = onChange(project.replace(l))

    Text(
        "من " + ltr("${time(layer.startMs)} – ${time(layer.startMs + layer.durationMs)}") +
            " · اسحب على المعاينة للتحريك، وبإصبعين للتكبير والتدوير",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilledTonalButton(onClick = onAim, enabled = !busy, modifier = Modifier.testTag("follow")) { Text("🎯 تتبع ذكي") }
        OutlinedButton(
            onClick = { onChange(project.splitLayer(layer.id, positionMs, UUID.randomUUID().toString())) },
            enabled = !busy && positionMs - layer.startMs >= MIN_CLIP_MS &&
                layer.startMs + layer.durationMs - positionMs >= MIN_CLIP_MS,
        ) { Text("✂ تقطيع") }
        OutlinedButton(
            onClick = {
                val id = UUID.randomUUID().toString()
                onChange(project.duplicateLayer(layer.id, id))
                onSelect(id)
            },
            enabled = !busy,
        ) { Text("تكرار") }
        OutlinedButton(
            onClick = {
                val id = UUID.randomUUID().toString()
                onChange(project.duplicateLayer(layer.id, id, positionMs))
                onSelect(id)
            },
            enabled = !busy,
        ) { Text("نسخ عند المؤشر") }
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { set(layer.copy(startMs = positionMs)) }, enabled = !busy) { Text("ابدأ هنا") }
        TextButton(
            onClick = {
                val max = if (layer.kind == Kind.VIDEO) layer.sourceMs - layer.fromMs else Long.MAX_VALUE
                set(layer.copy(durationMs = (positionMs - layer.startMs).coerceIn(MIN_CLIP_MS, max)))
            },
            enabled = !busy && positionMs > layer.startMs,
        ) { Text("انهِ هنا") }
        TextButton(onClick = { set(layer.place(positionMs, 0.5f, 0.5f, 1f, 0f)) }, enabled = !busy) { Text("ملء") }
        TextButton(
            onClick = { onChange(project.copy(layers = project.layers.filter { it.id != layer.id })) },
            enabled = !busy,
        ) { Text("حذف الطبقة") }
    }

    Text(
        if (layer.path.isEmpty()) "للتتبع: اضغط ◇+ ، حط الطبقة فوق الهدف، قدّم الفيديو شوية، ثم حرّكها."
        else if (layer.tracked) "تتبع الشخص ✓ · اسحب الطبقة لتغيير مكانها منه. إذا انحرف، وقف عند اللحظة واضغط تتبع ذكي"
        else "${layer.path.size} نقطة · قدّم الفيديو وحرّك الطبقة لإضافة نقطة",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
    )
    if (layer.path.isNotEmpty()) {
        TextButton(onClick = { set(layer.still(positionMs)) }, enabled = !busy) {
            Text(if (layer.tracked) "إلغاء التتبع" else "مسح كل النقاط")
        }
    }

    val chroma = layer.chroma
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("الكروما")
        Spacer(Modifier.width(8.dp))
        Switch(checked = chroma.enabled, onCheckedChange = {
            set(layer.copy(chroma = chroma.copy(enabled = it)))
            // Switching the key on goes straight to choosing the colour with a finger.
            onPicking(it)
        }, enabled = !busy)
    }
    if (chroma.enabled) {
        if (picking) {
            Text("المس اللون على المعاينة أو اسحب إصبعك عليه", color = MaterialTheme.colorScheme.primary)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            KEY_COLORS.forEach { c ->
                Box(
                    Modifier.padding(4.dp).size(32.dp).background(Color(c))
                        .border(
                            if (chroma.color == c) 3.dp else 1.dp,
                            if (chroma.color == c) MaterialTheme.colorScheme.primary else Color.Gray,
                        )
                        .clickable { set(layer.copy(chroma = chroma.copy(color = c))) },
                )
            }
            Box(Modifier.padding(4.dp).size(32.dp).background(Color(chroma.color)).border(1.dp, Color.Gray))
            TextButton(onClick = { onPicking(!picking) }, enabled = !busy) {
                Text(if (picking) "إلغاء القطّارة" else "قطّارة: المس اللون")
            }
        }
        @Composable
        fun control(label: String, value: Float, max: Float, apply: (Float) -> Chroma) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Slider(value = value, onValueChange = { set(layer.copy(chroma = apply(it))) }, valueRange = 0f..max, enabled = !busy)
        }
        control("قوة الإزالة", chroma.similarity, 0.6f) { chroma.copy(similarity = it) }
        control("نعومة الحواف", chroma.smoothness, 0.4f) { chroma.copy(smoothness = it) }
        control("إزالة انعكاس اللون", chroma.spill, 0.4f) { chroma.copy(spill = it) }
    }
    Chips("مؤثر الظهور", Entrance.entries, layer.entrance, { it.label }, busy) { set(layer.copy(entrance = it)) }
    Chips("مؤثر الخروج", Entrance.entries, layer.exit, { it.label }, busy) { set(layer.copy(exit = it)) }

}
