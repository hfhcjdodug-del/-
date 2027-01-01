package com.studiocat.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

val Accent = Color(0xFF8B7CFF)
val AccentGradient = Brush.horizontalGradient(listOf(Color(0xFF8B7CFF), Color(0xFFC86DD7)))
val Panel = Color(0xFF17171F)
val Tile = Color(0xFF22222D)

val StudioColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    secondaryContainer = Color(0xFF3A3560),
    background = Color(0xFF0E0E13),
    surface = Color(0xFF0E0E13),
    surfaceVariant = Tile,
)

private fun icon(path: String): ImageVector =
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.White))
        .build()

object Icons {
    val music = icon("M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z")
    val mute = icon("M3 9v6h4l5 5V4L7 9H3zm18.6 0L20.2 7.6 18 9.8l-2.2-2.2-1.4 1.4 2.2 2.2-2.2 2.2 1.4 1.4 2.2-2.2 2.2 2.2 1.4-1.4-2.2-2.2z")
    val undo = icon("M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62c1.39-1.16 3.16-1.88 5.12-1.88 3.54 0 6.55 2.31 7.6 5.5l2.37-.78C21.08 11.03 17.15 8 12.5 8z")
    val redo = icon("M18.4 10.6C16.55 8.99 14.15 8 11.5 8c-4.65 0-8.58 3.03-9.96 7.22L3.9 16c1.05-3.19 4.05-5.5 7.6-5.5 1.95 0 3.73.72 5.12 1.88L13 16h9V7l-3.6 3.6z")
    val effects = icon("M7.5 5.6 10 7 8.6 4.5 10 2 7.5 3.4 5 2l1.4 2.5L5 7zm12 9.8L17 14l1.4 2.5L17 19l2.5-1.4L22 19l-1.4-2.5L22 14zM22 2l-2.5 1.4L17 2l1.4 2.5L17 7l2.5-1.4L22 7l-1.4-2.5zm-7.63 5.29a.996.996 0 0 0-1.41 0L1.29 18.96a.996.996 0 0 0 0 1.41l2.34 2.34c.39.39 1.02.39 1.41 0L16.7 11.05a.996.996 0 0 0 0-1.41z")
    val back = icon("M12 4l-1.41 1.41L16.17 11H4v2h12.17l-5.58 5.59L12 20l8-8z")
    val play = icon("M8 5v14l11-7z")
    val pause = icon("M6 19h4V5H6v14zm8-14v14h4V5h-4z")
    val add = icon("M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
    val layers = icon("M11.99 18.54l-7.37-5.73L3 14.07l9 7 9-7-1.63-1.27-7.38 5.74zM12 16l7.36-5.73L21 9l-9-7-9 7 1.63 1.27L12 16z")
    val star = icon("M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z")
    val split = icon("M11 2h2v20h-2zM3 6h6v12H3zM15 6h6v12h-6z")
    val trim = icon("M4 4h3v16H4zM17 4h3v16h-3zM9 11h6v2H9z")
    val delete = icon("M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z")
    val earlier = icon("M15.41 7.41L14 6l-6 6 6 6 1.41-1.41L10.83 12z")
    val later = icon("M10 6L8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z")
}

/** One button of the bottom toolbar. */
@Composable
fun ToolButton(image: ImageVector, label: String, enabled: Boolean, compact: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier.widthIn(min = 64.dp).clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else 0.35f)
            .padding(horizontal = if (compact) 4.dp else 6.dp, vertical = if (compact) 2.dp else 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(if (compact) 28.dp else 38.dp).clip(RoundedCornerShape(12.dp)).background(Tile), contentAlignment = Alignment.Center) {
            Icon(image, null, Modifier.size(if (compact) 18.dp else 22.dp))
        }
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}
