package com.studiocat.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One arrow press moves the layer this fraction of the canvas. */
const val NUDGE = 0.002f
const val FRAME_MS = 33L

/** Acts once when touched, and again and again while held. */
@Composable
private fun HoldButton(label: String, tag: String, onStep: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    Box(
        Modifier.padding(2.dp).size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xB0000000)).testTag(tag)
            .pointerInput(Unit) {
                coroutineScope {
                    awaitEachGesture {
                        awaitFirstDown().consume()
                        step()
                        val repeating = launch {
                            delay(350)
                            while (true) {
                                step()
                                delay(70)
                            }
                        }
                        try {
                            waitForUpOrCancellation()
                        } finally {
                            repeating.cancel()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge) }
}

/** Arrows over the preview's lower corners: left ones move the layer, right ones step the video. */
@Composable
fun PrecisionArrows(positionMs: Long, onNudge: (Float, Float) -> Unit, onStep: (Long) -> Unit, modifier: Modifier) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(modifier.padding(6.dp)) {
            Column(Modifier.align(Alignment.BottomStart), horizontalAlignment = Alignment.CenterHorizontally) {
                HoldButton("▲", "up") { onNudge(0f, -NUDGE) }
                Row {
                    HoldButton("◀", "left") { onNudge(-NUDGE, 0f) }
                    Spacer(Modifier.size(44.dp))
                    HoldButton("▶", "right") { onNudge(NUDGE, 0f) }
                }
                HoldButton("▼", "down") { onNudge(0f, NUDGE) }
            }
            Column(Modifier.align(Alignment.BottomEnd), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    ltr("%.2f".format(java.util.Locale.US, positionMs / 1000.0)),
                    Modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xB0000000)).padding(horizontal = 6.dp),
                    color = Color.White, style = MaterialTheme.typography.labelMedium,
                )
                Row {
                    HoldButton("‹", "frame-back") { onStep(-FRAME_MS) }
                    HoldButton("›", "frame-forward") { onStep(FRAME_MS) }
                }
                Row {
                    HoldButton("«", "tenth-back") { onStep(-100) }
                    HoldButton("»", "tenth-forward") { onStep(100) }
                }
            }
        }
    }
}
