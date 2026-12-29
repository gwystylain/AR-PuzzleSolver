package com.puzzlesolver.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puzzlesolver.app.insideout.InsideOutPlans
import com.puzzlesolver.app.insideout.InsideOutScanner
import com.puzzlesolver.spell.InsideOutBoard
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The host's scan of the room, over the map: what the camera sees, which display to point it
 * at, and the eight displays along the bottom filling in. Each is taken by itself, with a
 * buzz, and goes to the lobby at once; a tap on one along the bottom takes it again.
 */
@Composable
internal fun InsideOutScanScreen(
    state: InsideOutScanner.State,
    onAim: (Int) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val haptics = LocalHapticFeedback.current
    val count = state.taken.count { it != null }
    LaunchedEffect(state.taken) {
        if (count > 0) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    LaunchedEffect(state.current == null) {
        // All in: a moment to see the last one land, then the map.
        if (state.current == null) {
            delay(900)
            onClose()
        }
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Taps between the controls are not for the map underneath.
            .pointerInput(Unit) { detectTapGestures { } }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    state.current?.let { InsideOutPlans.WHERE[it] } ?: "All eight are in",
                    color = Color.White,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    when {
                        state.error != null -> state.error
                        state.current == null -> "Check them on the map."
                        state.leaving -> "Got it. Turn right to this one."
                        state.hint != null -> state.hint
                        else -> "Reading. Hold still."
                    },
                    color = if (state.error != null) Color(0xFFFF5C5C) else Color(0xFFB8C4CF),
                    fontSize = 15.sp,
                )
            }
            Box(
                Modifier
                    .height(44.dp)
                    .background(Color(0xFF1F2730), RoundedCornerShape(12.dp))
                    .clickable(onClick = onClose)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Close", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Canvas(Modifier.weight(1f).fillMaxWidth()) {
            val image = state.preview ?: return@Canvas
            val scale = min(size.width / image.width, size.height / image.height)
            val left = (size.width - image.width * scale) / 2f
            val top = (size.height - image.height * scale) / 2f
            drawImage(
                image,
                dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                dstSize = IntSize((image.width * scale).roundToInt(), (image.height * scale).roundToInt()),
            )
            val corners = state.corners ?: return@Canvas
            val outline = Path().apply {
                for (i in 0 until 4) {
                    val at = Offset(left + corners[i * 2] * scale, top + corners[i * 2 + 1] * scale)
                    if (i == 0) moveTo(at.x, at.y) else lineTo(at.x, at.y)
                }
                close()
            }
            drawPath(
                outline,
                if (state.reading != null) INSIDE_OUT_ACCENT else Color(0xFFFFC53D),
                style = Stroke(width = 3.dp.toPx()),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((i, bands) in state.taken.withIndex()) {
                val shape = RoundedCornerShape(10.dp)
                val now = i == state.current
                Column(
                    Modifier
                        .weight(1f)
                        .height(74.dp)
                        .background(Color(0xFF151A20), shape)
                        .border(if (now) 2.dp else 1.dp, if (now) INSIDE_OUT_ACCENT else Color(0xFF2A333D), shape)
                        .clickable { onAim(i) }
                        .padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(InsideOutPlans.NAMES[i], color = Color(0xFFB8C4CF), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    // The outer band on top, as it is met coming in.
                    for (band in (bands ?: InsideOutBoard.EMPTY).reversed()) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .background(INSIDE_OUT_COLOURS[band] ?: Color(0xFF232B34), RoundedCornerShape(3.dp)),
                        )
                    }
                }
            }
        }
    }
}
