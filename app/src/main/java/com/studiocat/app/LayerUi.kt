@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.studiocat.app

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
    modifier: Modifier,
) {
    val current by rememberUpdatedState(project)
    val selected by rememberUpdatedState(selectedId)
    val change by rememberUpdatedState(onTransform)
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
                Box(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, rotation ->
                            val l = current.layer(selected) ?: return@detectTransformGestures
                            change(
                                l.copy(
                                    x = (l.x + pan.x / size.width).coerceIn(-0.5f, 1.5f),
                                    y = (l.y + pan.y / size.height).coerceIn(-0.5f, 1.5f),
                                    scale = (l.scale * zoom).coerceIn(0.05f, 8f),
                                    rotation = l.rotation + rotation,
                                ),
                            )
                        }
                    },
                )
            }
        }
    }
}

private val KEY_COLORS = listOf(0xFF00FF00, 0xFF0000FF, 0xFFFFFFFF, 0xFF000000).map { it.toInt() }

@Composable
fun LayerPanel(
    project: Project,
    selectedId: String?,
    positionMs: Long,
    busy: Boolean,
    fileOf: (Layer) -> File,
    onSelect: (String?) -> Unit,
    onAdd: () -> Unit,
    onChange: (Project) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onAdd, enabled = !busy && project.clips.isNotEmpty()) { Text("+ تركيب") }
        project.layers.forEachIndexed { i, l ->
            FilterChip(
                selected = l.id == selectedId,
                onClick = { onSelect(if (l.id == selectedId) null else l.id) },
                label = { Text("طبقة ${i + 1}") },
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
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
        TextButton(onClick = { set(layer.copy(x = 0.5f, y = 0.5f, scale = 1f, rotation = 0f)) }, enabled = !busy) { Text("ملء") }
        TextButton(
            onClick = { onChange(project.copy(layers = project.layers.filter { it.id != layer.id })) },
            enabled = !busy,
        ) { Text("حذف الطبقة") }
    }

    val chroma = layer.chroma
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("الكروما")
        Spacer(Modifier.width(8.dp))
        Switch(checked = chroma.enabled, onCheckedChange = { set(layer.copy(chroma = chroma.copy(enabled = it))) }, enabled = !busy)
    }
    if (!chroma.enabled) return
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
        TextButton(onClick = { picking = true }) { Text("اختر اللون من الصورة") }
    }
    @Composable
    fun control(label: String, value: Float, max: Float, apply: (Float) -> Chroma) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Slider(value = value, onValueChange = { set(layer.copy(chroma = apply(it))) }, valueRange = 0f..max, enabled = !busy)
    }
    control("قوة الإزالة", chroma.similarity, 0.6f) { chroma.copy(similarity = it) }
    control("نعومة الحواف", chroma.smoothness, 0.4f) { chroma.copy(smoothness = it) }
    control("إزالة انعكاس اللون", chroma.spill, 0.4f) { chroma.copy(spill = it) }

    if (picking) {
        ColorPickDialog(fileOf(layer), layer, (positionMs - layer.startMs).coerceIn(0, layer.sourceMs), { picking = false }) {
            set(layer.copy(chroma = chroma.copy(color = it)))
            picking = false
        }
    }
}

/** Eyedropper: tap the layer's own frame to choose the background colour. */
@Composable
private fun ColorPickDialog(file: File, layer: Layer, atMs: Long, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val bitmap by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (layer.kind == Kind.IMAGE) {
                    loadImage(file, 720)
                } else {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(file.path)
                        r.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                    } finally {
                        r.release()
                    }
                }
            }.getOrNull()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("المس لون الخلفية") },
        text = {
            val b = bitmap
            if (b == null) {
                LinearProgressIndicator()
            } else {
                Image(
                    b.asImageBitmap(), null,
                    Modifier.fillMaxWidth().heightIn(max = 360.dp).aspectRatio(b.width.toFloat() / b.height)
                        .pointerInput(b) {
                            detectTapGestures { at ->
                                val x = (at.x / size.width * b.width).toInt().coerceIn(0, b.width - 1)
                                val y = (at.y / size.height * b.height).toInt().coerceIn(0, b.height - 1)
                                onPick(b.getPixel(x, y) or 0xFF000000.toInt())
                            }
                        },
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } },
    )
}
