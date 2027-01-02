package com.studiocat.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.roundToInt

private const val DEFAULT_DP_PER_SECOND = 40f
private const val MIN_DP_PER_SECOND = 8f
private const val MAX_DP_PER_SECOND = 320f
/** Layouts cannot be much wider than this many pixels, which limits zoom on long videos. */
private const val MAX_TIMELINE_PX = 200_000f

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
    /** The clip touched, and how far into it. */
    onClip: (Int, Long) -> Unit,
    onLayer: (String) -> Unit,
    onMoveLayer: (String, Long) -> Unit,
    onScrubbing: (Boolean) -> Unit,
    selectedAudio: String? = null,
    /** A shorter strip, for the phone held sideways. */
    compact: Boolean = false,
    onAudio: (String) -> Unit = {},
    /** The end of a layer's bar was dragged: its new length. */
    onResizeLayer: (String, Long) -> Unit = { _, _ -> },
    onMoveAudio: (String, Long) -> Unit = { _, _ -> },
) {
    val clipHeight = if (compact) 38.dp else 56.dp
    val scroll = rememberScrollState()
    val thumbnails = remember { Thumbnails() }
    DisposableEffect(thumbnails) { onDispose { thumbnails.close() } }
    val dragged by scroll.interactionSource.collectIsDraggedAsState()
    var byUser by remember { mutableStateOf(false) }
    val density = LocalDensity.current.density
    var zoom by remember { mutableFloatStateOf(DEFAULT_DP_PER_SECOND) }
    val longest = MAX_TIMELINE_PX / density / (project.durationMs / 1000f).coerceAtLeast(1f)
    val dpPerSecond = zoom.coerceAtMost(longest)
    val pxPerMs = dpPerSecond * density / 1000f
    var pinching by remember { mutableStateOf(false) }
    val shown by rememberUpdatedState(dpPerSecond)
    val scrubbing by rememberUpdatedState(onScrubbing)
    val scrub by rememberUpdatedState(onScrub)
    val move by rememberUpdatedState(onMoveLayer)
    val tap by rememberUpdatedState(onClip)
    val resize by rememberUpdatedState(onResizeLayer)
    val moveAudio by rememberUpdatedState(onMoveAudio)
    val current by rememberUpdatedState(project)

    LaunchedEffect(dragged, scroll.isScrollInProgress) {
        if (dragged) byUser = true else if (!scroll.isScrollInProgress) byUser = false
    }
    LaunchedEffect(byUser, pinching) {
        if (byUser && !pinching) {
            scrubbing(true)
            try {
                snapshotFlow { scroll.value }.collect { scrub((it / pxPerMs).toLong()) }
            } finally {
                scrubbing(false)
            }
        }
    }
    // Also after a zoom, so the moment under the playhead stays there.
    LaunchedEffect(positionMs, byUser, pinching, scroll.maxValue, pxPerMs) {
        if (!byUser || pinching) scroll.scrollTo((positionMs * pxPerMs).roundToInt())
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().testTag("timeline").background(Panel).padding(vertical = if (compact) 3.dp else 6.dp)
                // Two fingers stretch or shrink time. Seen first, so the scrolling below stays still.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                pinching = true
                                zoom = (shown * event.calculateZoom()).coerceIn(MIN_DP_PER_SECOND, MAX_DP_PER_SECOND)
                            }
                            if (pinching) event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        pinching = false
                    }
                },
        ) {
            val half = maxWidth / 2
            fun length(ms: Long) = (ms / 1000f * dpPerSecond).dp
            val halfPx = constraints.maxWidth / 2f
            Row(Modifier.horizontalScroll(scroll)) {
                Spacer(Modifier.width(half))
                Column(Modifier.width(length(project.durationMs))) {
                    // Only the clips near the screen exist, so a thousand cuts cost no more than a few.
                    val onScreen by remember(project, pxPerMs, halfPx) {
                        derivedStateOf {
                            val from = ((scroll.value - halfPx * 2) / pxPerMs).toLong()
                            val to = ((scroll.value + halfPx * 2) / pxPerMs).toLong()
                            project.indexAt(from).coerceAtLeast(0)..project.indexAt(to)
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(clipHeight)) {
                        for (i in onScreen) {
                            val clip = project.clips.getOrNull(i) ?: continue
                            // Placed from its time, so rounding does not add up over many clips.
                            val startPx = project.offsetOf(i) * pxPerMs
                            val x = startPx.roundToInt()
                            val width = (project.offsetOf(i + 1) * pxPerMs).roundToInt() - x
                            key(clip.id) {
                                ClipBlock(
                                    thumbnails, fileOf(clip), clip, i, i == selectedClip && selectedLayer == null, pxPerMs,
                                    // The part of this clip that is on screen, in its own pixels.
                                    visible = { (scroll.value - halfPx - startPx)..(scroll.value + halfPx - startPx) },
                                    tileHeight = clipHeight,
                                    Modifier.offset { IntOffset(x, 0) }
                                        .width(with(LocalDensity.current) { width.toDp() }).fillMaxHeight()
                                        .testTag("clip-$i")
                                        // Where the finger is matters, so this is not a plain click.
                                        .pointerInput(pxPerMs, i) {
                                            detectTapGestures {
                                                val clipNow = current.clips.getOrNull(i) ?: return@detectTapGestures
                                                tap(i, (it.x / pxPerMs).toLong().coerceIn(0, clipNow.durationMs - 1))
                                            }
                                        },
                                )
                            }
                        }
                    }
                    Column(Modifier.heightIn(max = if (compact) 30.dp else 60.dp).verticalScroll(rememberScrollState())) {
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
                                    "⇆ طبقة ${i + 1}", Modifier.padding(start = 8.dp, end = 26.dp),
                                    style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                )
                                // The handle at the end: one finger drags it to make the layer longer or shorter.
                                Box(
                                    Modifier.align(Alignment.CenterEnd).width(24.dp).fillMaxHeight()
                                        .background(Color.White.copy(alpha = 0.85f))
                                        .testTag("resize-$i")
                                        .pointerInput(pxPerMs) {
                                            var from = 0L
                                            var moved = 0f
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    from = current.layer(layer.id)?.durationMs ?: 0
                                                    moved = 0f
                                                },
                                            ) { change, dx ->
                                                change.consume()
                                                moved += dx
                                                resize(layer.id, from + (moved / pxPerMs).toLong())
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("⟷", color = Color.Black, style = MaterialTheme.typography.labelSmall)
                                }
                                // A followed path has a point per frame: nothing to show.
                                if (!layer.tracked) layer.path.forEach { key ->
                                    Box(
                                        Modifier.offset(x = length(key.t) - 4.dp).align(Alignment.BottomStart)
                                            .padding(bottom = 2.dp).size(8.dp).rotate(45f).background(Color.White),
                                    )
                                }
                            } }
                        }
                    }
                    project.audios.forEach { track ->
                        key(track.id) {
                            Box(
                                Modifier.padding(start = length(track.startMs), top = 3.dp)
                                    .wrapContentWidth(Alignment.Start, unbounded = true)
                                    .width(length(track.durationMs).coerceAtLeast(56.dp))
                                    .height(26.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (track.id == selectedAudio) Color(0xFF2E9E78) else Color(0xFF1F4D3E))
                                    .testTag("audio-bar")
                                    .clickable { onAudio(track.id) }
                                    .pointerInput(pxPerMs) {
                                        var from = 0L
                                        var moved = 0f
                                        detectHorizontalDragGestures(
                                            onDragStart = {
                                                from = current.audios.firstOrNull { it.id == track.id }?.startMs ?: 0
                                                moved = 0f
                                            },
                                        ) { change, dx ->
                                            change.consume()
                                            moved += dx
                                            val last = (current.durationMs - MIN_CLIP_MS).coerceAtLeast(0)
                                            moveAudio(track.id, (from + (moved / pxPerMs).toLong()).coerceIn(0, last))
                                        }
                                    },
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    "♪ ${track.name}", Modifier.padding(horizontal = 8.dp),
                                    style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(half))
            }
            Box(
                Modifier.align(Alignment.TopCenter).width(2.dp)
                    .height(clipHeight + 4.dp + (if (compact) 29 else 28).dp * (project.layers.size + project.audios.size).coerceAtMost(if (compact) 1 else 2))
                    .background(Color.White),
            )
        }
    }
}

/** A clip with a clear border, its length, and the frames found along it. */
@Composable
private fun ClipBlock(
    thumbnails: Thumbnails,
    file: File,
    clip: Clip,
    index: Int,
    selected: Boolean,
    pxPerMs: Float,
    visible: () -> ClosedFloatingPointRange<Float>,
    tileHeight: Dp,
    modifier: Modifier,
) {
    val height = with(LocalDensity.current) { tileHeight.toPx() }
    var aspect by remember(file) { mutableFloatStateOf(1f) }
    val tile = (height * aspect).coerceAtLeast(height / 2)
    val tileMs = tile / pxPerMs
    val view by rememberUpdatedState(visible)

    /** Source time shown by tile [n]; images look the same everywhere. */
    fun timeOf(n: Int): Long =
        if (clip.kind == Kind.IMAGE) 0 else (clip.startMs + (n * tileMs).toLong()) / 500 * 500

    val wanted by remember(clip, tile, pxPerMs) {
        derivedStateOf {
            val range = view()
            val last = (clip.durationMs * pxPerMs / tile).toInt()
            val from = (range.start / tile).toInt().coerceAtLeast(0)
            val to = (range.endInclusive / tile).toInt().coerceAtMost(last)
            (from..to).map { timeOf(it) }.distinct()
        }
    }
    LaunchedEffect(file, wanted) {
        // A moment's wait, so that nothing is decoded for clips that only fly past.
        delay(120)
        thumbnails.load(file, clip.kind, wanted, clip.sourceMs > 60_000)
        wanted.firstNotNullOfOrNull { thumbnails.get(file, it) }?.let { aspect = it.width.toFloat() / it.height }
    }

    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier.padding(horizontal = 1.5.dp).clip(shape).background(Tile)
            .drawBehind {
                thumbnails.version // Draw again when pictures arrive.
                val range = view()
                var n = (range.start / tile).toInt().coerceAtLeast(0)
                val loaded = wanted.mapNotNull { t -> thumbnails.get(file, t)?.let { t to it } }
                clipRect {
                    while (n * tile < size.width && n * tile <= range.endInclusive) {
                        val at = timeOf(n)
                        // Until its own frame is decoded, a tile shows the nearest one.
                        val image = thumbnails.get(file, at)
                            ?: loaded.minByOrNull { kotlin.math.abs(it.first - at) }?.second
                        if (image != null) {
                            drawImage(
                                image, dstOffset = IntOffset((n * tile).roundToInt(), 0),
                                dstSize = IntSize(tile.roundToInt() + 1, size.height.roundToInt()),
                            )
                        }
                        n++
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
