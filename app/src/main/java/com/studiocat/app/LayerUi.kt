@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Clip player with the layers on top. Dragging and pinching move the selected layer. */
@Composable
fun Preview(
    player: Player,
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
) {
    val current by rememberUpdatedState(project)
    val selected by rememberUpdatedState(selectedId)
    val change by rememberUpdatedState(onTransform)
    val clock by rememberUpdatedState(now)
    val editing by rememberUpdatedState(onEditStart)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(project.ratio.width.toFloat() / project.ratio.height).background(Color.Black)) {
                AndroidView(
                    factory = { PlayerView(it).apply { this.player = player; useController = false } },
                    modifier = Modifier.fillMaxSize(),
                )
                AndroidView(
                    factory = { LayersView(it) },
                    update = { it.show(project.layers, fileOf, positionMs, playing) },
                    modifier = Modifier.fillMaxSize(),
                )
                val target = project.layer(selectedId)
                if (picking && target != null) {
                    Eyedropper(target, fileOfPicked(target), positionMs, { change(it) }, onPicked)
                } else {
                    Box(
                        Modifier.fillMaxSize().testTag("preview").pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, rotation ->
                                val l = current.layer(selected) ?: return@detectTransformGestures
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
    val atMs = (positionMs - layer.startMs).coerceIn(0, layer.sourceMs)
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
                    val uv = current.at(current.startMs + atMsNow).uvAt(size.width, size.height, change1.position.x, change1.position.y)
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
) {
    val layer = project.layer(selectedId) ?: return
    fun set(l: Layer) = onChange(project.replace(l))

    Text(
        "من " + ltr("${time(layer.startMs)} – ${time(layer.startMs + layer.durationMs)}") +
            " · اسحب على المعاينة للتحريك، وبإصبعين للتكبير والتدوير",
        style = MaterialTheme.typography.bodySmall,
    )
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick = { set(layer.copy(startMs = positionMs)) }, enabled = !busy) { Text("ابدأ هنا") }
        TextButton(
            onClick = {
                val max = if (layer.kind == Kind.VIDEO) layer.sourceMs else Long.MAX_VALUE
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
        else "${layer.path.size} نقطة · قدّم الفيديو وحرّك الطبقة لإضافة نقطة",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
    )
    if (layer.path.isNotEmpty()) {
        TextButton(onClick = { set(layer.at(positionMs).copy(path = emptyList())) }, enabled = !busy) {
            Text("مسح كل النقاط")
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
    if (!chroma.enabled) return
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
