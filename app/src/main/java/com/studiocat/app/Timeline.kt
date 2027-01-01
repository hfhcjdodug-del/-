package com.studiocat.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private const val DP_PER_SECOND = 40f

/**
 * Clips and layers on one time axis under a fixed playhead. Dragging scrubs the video; playback
 * scrolls the timeline. It runs left to right even in an Arabic interface.
 */
@Composable
fun Timeline(
    project: Project,
    fileOf: (Clip) -> File,
    positionMs: Long,
    selectedClip: Int,
    selectedLayer: String?,
    onScrub: (Long) -> Unit,
    onClip: (Int) -> Unit,
    onLayer: (String) -> Unit,
    onMoveLayer: (String, Long) -> Unit,
) {
    val scroll = rememberScrollState()
    val dragged by scroll.interactionSource.collectIsDraggedAsState()
    var byUser by remember { mutableStateOf(false) }
    val pxPerMs = with(LocalDensity.current) { DP_PER_SECOND.dp.toPx() } / 1000f
    val scrub by rememberUpdatedState(onScrub)
    val move by rememberUpdatedState(onMoveLayer)
    val current by rememberUpdatedState(project)

    LaunchedEffect(dragged, scroll.isScrollInProgress) {
        if (dragged) byUser = true else if (!scroll.isScrollInProgress) byUser = false
    }
    LaunchedEffect(byUser) {
        if (byUser) snapshotFlow { scroll.value }.collect { scrub((it / pxPerMs).toLong()) }
    }
    LaunchedEffect(positionMs, byUser, scroll.maxValue) {
        if (!byUser) scroll.scrollTo((positionMs * pxPerMs).roundToInt())
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(Modifier.fillMaxWidth().background(Panel).padding(vertical = 6.dp)) {
            val half = maxWidth / 2
            fun length(ms: Long) = (ms / 1000f * DP_PER_SECOND).dp
            Row(Modifier.horizontalScroll(scroll)) {
                Spacer(Modifier.width(half))
                Column(Modifier.width(length(project.durationMs))) {
                    Row(Modifier.height(56.dp)) {
                        project.clips.forEachIndexed { i, clip ->
                            ClipBlock(
                                fileOf(clip), clip, i, i == selectedClip && selectedLayer == null,
                                Modifier.width(length(clip.durationMs)).fillMaxHeight().clickable { onClip(i) },
                            )
                        }
                    }
                    Column(Modifier.heightIn(max = 60.dp).verticalScroll(rememberScrollState())) {
                        project.layers.forEachIndexed { i, layer ->
                            key(layer.id) { Box(
                                Modifier.padding(start = length(layer.startMs), top = 3.dp)
                                    .wrapContentWidth(Alignment.Start, unbounded = true)
                                    .width(length(layer.durationMs).coerceAtLeast(56.dp))
                                    .height(26.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (layer.id == selectedLayer) Accent else Color(0xFF3A3560))
                                    .clickable { onLayer(layer.id) }
                                    // Dragging a bar changes when the layer appears; a drag elsewhere scrubs.
                                    .pointerInput(pxPerMs) {
                                        var from = 0L
                                        var moved = 0f
                                        detectHorizontalDragGestures(
                                            onDragStart = {
                                                from = current.layer(layer.id)?.startMs ?: 0
                                                moved = 0f
                                            },
                                        ) { change, dx ->
                                            change.consume()
                                            moved += dx
                                            val last = (current.durationMs - MIN_CLIP_MS).coerceAtLeast(0)
                                            move(layer.id, (from + (moved / pxPerMs).toLong()).coerceIn(0, last))
                                        }
                                    }
                                ,
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    "⇆ طبقة ${i + 1}", Modifier.padding(horizontal = 8.dp),
                                    style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                )
                                layer.path.forEach { key ->
                                    Box(
                                        Modifier.offset(x = length(key.t) - 4.dp).align(Alignment.BottomStart)
                                            .padding(bottom = 2.dp).size(8.dp).rotate(45f).background(Color.White),
                                    )
                                }
                            } }
                        }
                    }
                }
                Spacer(Modifier.width(half))
            }
            Box(
                Modifier.align(Alignment.TopCenter).width(2.dp)
                    .height(if (project.layers.isEmpty()) 60.dp else if (project.layers.size == 1) 88.dp else 116.dp)
                    .background(Color.White),
            )
        }
    }
}

/** A clip with a clear border, its length, and its thumbnail repeated across its width. */
@Composable
private fun ClipBlock(file: File, clip: Clip, index: Int, selected: Boolean, modifier: Modifier) {
    val bitmap by produceState<Bitmap?>(null, file, clip.startMs) {
        value = withContext(Dispatchers.IO) { runCatching { thumbnail(file, clip) }.getOrNull() }
    }
    val image = remember(bitmap) { bitmap?.asImageBitmap() }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier.padding(horizontal = 1.5.dp).clip(shape).background(Tile)
            .drawBehind {
                val i = image ?: return@drawBehind
                val w = (size.height * i.width / i.height).roundToInt().coerceAtLeast(1)
                clipRect {
                    var x = 0
                    while (x < size.width) {
                        drawImage(i, dstOffset = IntOffset(x, 0), dstSize = IntSize(w, size.height.roundToInt()))
                        x += w
                    }
                }
            }
            .border(if (selected) 3.dp else 1.5.dp, if (selected) Accent else Color.White.copy(alpha = 0.7f), shape),
    ) {
        Text(
            "${index + 1} · " + ltr(time(clip.durationMs)),
            Modifier.align(Alignment.BottomStart).padding(4.dp).clip(RoundedCornerShape(6.dp))
                .background(Color(0xAA000000)).padding(horizontal = 5.dp),
            style = MaterialTheme.typography.labelSmall, maxLines = 1,
        )
    }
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
