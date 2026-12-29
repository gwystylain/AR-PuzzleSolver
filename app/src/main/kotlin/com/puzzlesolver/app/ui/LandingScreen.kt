package com.puzzlesolver.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseOutBack
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.puzzlesolver.app.pipeline.ScanPipeline
import com.puzzlesolver.core.puzzle.bombs.BombAdapter
import com.puzzlesolver.core.puzzle.gems.GemAdapter
import com.puzzlesolver.core.puzzle.link.LinkScanner
import com.puzzlesolver.core.puzzle.undercover.UndercoverScanner
import com.puzzlesolver.core.puzzle.spot.SpotFinder
import com.puzzlesolver.core.puzzle.strategy.StrategyRoom
import com.puzzlesolver.core.puzzle.terminal.TerminalAdapter
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The front door.
 *
 * One screen, one question -- which room are you standing in -- answered with a tap on
 * a card. It is drawn over the HUD rather than instead of it: the camera and the
 * pipeline boot underneath exactly as they always did, so the mode picked here is live
 * the moment the cards clear. It is also the only way to change rooms afterwards: Back
 * from the HUD or a guide comes back here.
 *
 * The entries come from the pipeline's registry, plus the guide rooms, so a new
 * solver shows up here by being registered. Its colour, line and glyph are looked up by
 * id; a mode without an entry in that table gets a plain tile rather than being left off.
 *
 * The animation is the point of the screen, so it is not shy about it: the cards pop in
 * one after another, each carries a little moving picture of its puzzle, the one that is
 * tapped lifts while the rest are dealt off to the sides, and only then does the screen
 * give way to the HUD.
 */
@Composable
fun LandingScreen(
    modes: List<ScanPipeline.PuzzleMode>,
    visible: Boolean,
    onSelectMode: (String) -> Unit,
    onSelectGuide: (StrategyRoom) -> Unit,
    onSelectSpell: () -> Unit,
    onSelectJumble: () -> Unit,
    onSelectSequence: () -> Unit,
    onSelectJigsaw: () -> Unit,
    onSelectSimon: () -> Unit,
    onSelectInsideOut: () -> Unit,
    onSelectSpot: () -> Unit,
    onSelectLink: () -> Unit,
    onSelectUndercover: () -> Unit,
    /** Whether the HUD shows the debug panel, switched at the foot of the page. */
    debug: Boolean,
    onToggleDebug: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(250)),
        // Grows slightly as it fades, so the HUD reads as being *behind* the cards
        // rather than the cards simply switching off.
        exit = fadeOut(tween(300)) + scaleOut(tween(300), targetScale = 1.06f),
    ) {
        val entries = remember(modes) {
            modes.map { m ->
                val note = when {
                    m.needsLiveCamera -> "live camera -- no AR, no replay"
                    m.needsColour -> "needs colour capture"
                    else -> null
                }
                Entry(m.id, m.displayName, camera = true, LOOKS[m.id] ?: PLAIN, note) { onSelectMode(m.id) }
            } + Entry(SpotFinder.ID, "Spot", camera = true, LOOKS.getValue(SpotFinder.ID), "live camera -- no AR, no replay") {
                // Not from the registry: Spot has no adapter, because it reads no wall --
                // it compares photos. It is picked like any other camera room.
                onSelectSpot()
            } + Entry(LinkScanner.ID, "Link", camera = true, LOOKS.getValue(LinkScanner.ID), "live camera -- no AR, no replay") {
                // Not from the registry either: Link is read by a pan of its own, like Mines.
                onSelectLink()
            } + Entry(UndercoverScanner.ID, "Undercover", camera = true, LOOKS.getValue(UndercoverScanner.ID), "live camera -- no AR, no replay") {
                onSelectUndercover()
            } + StrategyRoom.entries.map { r ->
                Entry(r.id, r.displayName, camera = false, LOOKS[r.id] ?: PLAIN, null) { onSelectGuide(r) }
            } + Entry(SPELLINATOR_ID, "Spellinator", camera = false, LOOKS.getValue(SPELLINATOR_ID), "online -- phones join one lobby") {
                onSelectSpell()
            } + Entry(JUMBLE_ID, "Jumble", camera = false, LOOKS.getValue(JUMBLE_ID), "online -- asks Spellinator's server") {
                onSelectJumble()
            } + Entry(SEQUENCE_ID, "Sequence", camera = false, LOOKS.getValue(SEQUENCE_ID), "online -- phones join one lobby") {
                onSelectSequence()
            } + Entry(INSIDE_OUT_ID, "Inside Out", camera = false, LOOKS.getValue(INSIDE_OUT_ID), "online -- phones join one lobby") {
                onSelectInsideOut()
            } + Entry(JIGSAW_ID, "Jigsaw", camera = false, LOOKS.getValue(JIGSAW_ID), "online -- photos taken with the camera app") {
                onSelectJigsaw()
            } + Entry(SIMON_ID, "Simon Says", camera = false, LOOKS.getValue(SIMON_ID), null) {
                onSelectSimon()
            }
        }

        // The tap is honoured after the pick animation, not on the tap itself: the card
        // has to be seen to be chosen, or the screen vanishing reads as a misfire.
        var chosen by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(chosen) {
            val id = chosen ?: return@LaunchedEffect
            delay(CHOICE_HOLD_MS.toLong())
            entries.first { it.id == id }.pick()
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF0B0E11))
                // Swallows every touch. Without it the HUD's buttons underneath would
                // still answer to fingers meant for the cards.
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        ) {
            Aurora(Modifier.fillMaxSize())
            Column(
                Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                Spacer(Modifier.height(36.dp))
                Title()
                Spacer(Modifier.height(24.dp))

                // One running index across both groups, so the stagger reads as a single
                // deal from top to bottom rather than two that start together.
                var index = 0
                SectionLabel("Point the camera", index++)
                for (entry in entries.filter { it.camera }) {
                    RoomCard(entry, index++, chosen) { chosen = entry.id }
                    Spacer(Modifier.height(10.dp))
                }
                Spacer(Modifier.height(10.dp))
                SectionLabel("No camera needed", index++)
                for (entry in entries.filter { !it.camera }) {
                    RoomCard(entry, index++, chosen) { chosen = entry.id }
                    Spacer(Modifier.height(10.dp))
                }
                Spacer(Modifier.height(14.dp))
                DebugSwitch(debug, onToggleDebug)
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/**
 * The debug panel's switch, small and at the foot of the page: a setting flipped once
 * and lived with, which used to sit in the swipe-in menu with the modes. It is here
 * because this is now the one screen every room is reached from.
 */
@Composable
private fun DebugSwitch(on: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0x221B222A), RoundedCornerShape(12.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Debug panel", color = Color(0xFFB9C4CF), fontSize = 14.sp)
            Text(
                if (on) "on -- timings, coverage, wall and grid overrides" else "off",
                color = Color(0xFF6F7B87),
                fontSize = 12.sp,
            )
        }
        Text(if (on) "On" else "Off", color = if (on) Color(0xFF4C8DFF) else Color(0xFF6F7B87), fontSize = 13.sp)
    }
}

/** How long the chosen card is held up before the screen clears. */
private const val CHOICE_HOLD_MS = 380

/** Gap between one card popping in and the next. */
private const val STAGGER_MS = 70

private class Entry(
    val id: String,
    val name: String,
    val camera: Boolean,
    val look: Look,
    /** What picking it changes about the app, when that would otherwise be a surprise. */
    val note: String?,
    val pick: () -> Unit,
)

/** What a card looks like: an accent, a line, and a little picture that moves. */
private class Look(
    val accent: Color,
    val tagline: String,
    /** One cycle of the glyph's animation, in ms. */
    val periodMs: Int,
    val glyph: DrawScope.(phase: Float, accent: Color) -> Unit,
)

private val LOOKS: Map<String, Look> = mapOf(
    BombAdapter.ID to Look(Color(0xFFFF6B4A), "Every mine on the wall, before you step on one", 2400) { p, c -> minesGlyph(p, c) },
    GemAdapter.ID to Look(Color(0xFFE066FF), "Rings every gem that matches your targets", 3000) { p, c -> gemsGlyph(p, c) },
    TerminalAdapter.ID to Look(Color(0xFFFFC53D), "The two lowest numbers, live", 2100) { p, c -> terminalGlyph(p, c) },
    StrategyRoom.STRATEGY.id to Look(Color(0xFFFF9F1C), "Every wave's pressing order, split between players", 2400) { p, c -> strategyGlyph(p, c) },
    StrategyRoom.GRIDLOCK.id to Look(Color(0xFFB388FF), "Two boards, one plan, split between players", 2000) { p, c -> gridlockGlyph(p, c) },
    SPELLINATOR_ID to Look(SPELL_ACCENT, "One word from everyone's letters, in their colours", 2400) { p, c -> spellGlyph(p, c) },
    JUMBLE_ID to Look(JUMBLE_ACCENT, "Every word that uses all your letters", 2600) { p, c -> jumbleGlyph(p, c) },
    SEQUENCE_ID to Look(SEQUENCE_ACCENT, "Every wall's numbers on one board, counted lowest first", 3200) { p, c -> sequenceGlyph(p, c) },
    INSIDE_OUT_ID to Look(INSIDE_OUT_ACCENT, "Every display's rings, and who hits what, outside first", 3200) { p, c -> insideOutGlyph(p, c) },
    JIGSAW_ID to Look(JIGSAW_ACCENT, "Three photos of the floor, the pieces that make each shape", 3000) { p, c -> jigsawGlyph(p, c) },
    SIMON_ID to Look(SIMON_ACCENT, "Tap the colours as they flash, read the order back", 2500) { p, c -> simonGlyph(p, c) },
    SpotFinder.ID to Look(Color(0xFFFF3DCB), "Seven photos of the screen, every difference boxed", 2600) { p, c -> spotGlyph(p, c) },
    LinkScanner.ID to Look(LINK_ACCENT, "Every pair found, and who presses what, alone or as a team", 2800) { p, c -> linkGlyph(p, c) },
    UndercoverScanner.ID to Look(UNDERCOVER_ACCENT, "The shape by itself, found where it hides in the boards", 2600) { p, c -> undercoverGlyph(p, c) },
)

private val PLAIN = Look(Color(0xFF9AA6B2), "", 1000) { _, c -> plainGlyph(c) }

// --- Pieces ------------------------------------------------------------

/**
 * Three soft blobs of colour drifting slowly behind everything. Each coordinate is a
 * whole number of cycles of the same angle, so the loop closes without a jump.
 */
@Composable
private fun Aurora(modifier: Modifier) {
    val drift = rememberInfiniteTransition(label = "aurora")
    val t by drift.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(18_000, easing = LinearEasing)),
        label = "drift",
    )
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val a = t * 2f * PI.toFloat()
        fun blob(color: Color, cx: Float, cy: Float, r: Float) {
            val c = Offset(cx, cy)
            drawCircle(Brush.radialGradient(listOf(color, Color.Transparent), c, r), r, c)
        }
        blob(Color(0x364C8DFF), w * (0.20f + 0.12f * cos(a)), h * (0.14f + 0.06f * sin(a)), w * 0.75f)
        blob(Color(0x2CE066FF), w * (0.88f + 0.10f * sin(a + 2f)), h * (0.48f + 0.08f * cos(2f * a)), w * 0.65f)
        blob(Color(0x2433DD77), w * (0.30f + 0.15f * sin(2f * a + 1f)), h * (0.92f + 0.05f * cos(a + 4f)), w * 0.70f)
    }
}

@Composable
private fun Title() {
    val shimmer = rememberInfiniteTransition(label = "title")
    val sweep by shimmer.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(3200, easing = LinearEasing)),
        label = "sweep",
    )
    val entrance = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = entrance,
        enter = fadeIn(tween(500)) +
            slideInVertically(tween(600, easing = EaseOutBack)) { -it / 2 },
    ) {
        Column {
            // A band of the accent sweeping across white. Mirrored tiling makes the
            // pattern periodic in the sweep, so it loops with no seam.
            val period = 800f
            val brush = Brush.linearGradient(
                colors = listOf(Color.White, Color(0xFF4C8DFF), Color.White),
                start = Offset(sweep * period, 0f),
                end = Offset(sweep * period + period / 2f, 0f),
                tileMode = TileMode.Mirror,
            )
            Text(
                "Puzzle Solver",
                style = TextStyle(
                    brush = brush,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                ),
            )
            Spacer(Modifier.height(4.dp))
            Text("Which room are you in?", color = Color(0xFF9AA6B2), fontSize = 15.sp)
        }
    }
}

@Composable
private fun SectionLabel(text: String, index: Int) {
    Staggered(index) {
        Text(
            text.uppercase(),
            color = Color(0xFF6F7C8A),
            fontSize = 11.sp,
            letterSpacing = 2.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
    }
}

/** Pops [content] in from below, [index] places down the deal. */
@Composable
private fun Staggered(index: Int, content: @Composable () -> Unit) {
    val state = remember { MutableTransitionState(false).apply { targetState = true } }
    val delay = index * STAGGER_MS
    AnimatedVisibility(
        visibleState = state,
        enter = fadeIn(tween(350, delayMillis = delay)) +
            slideInVertically(tween(480, delayMillis = delay, easing = EaseOutBack)) { it / 2 },
    ) {
        content()
    }
}

@Composable
private fun RoomCard(entry: Entry, index: Int, chosen: String?, onChoose: () -> Unit) {
    val isChosen = chosen == entry.id
    val passedOver = chosen != null && !isChosen

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        if (pressed) 0.96f else 1f,
        spring(stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    val lift by animateFloatAsState(if (isChosen) 1f else 0f, tween(CHOICE_HOLD_MS), label = "lift")
    val fade by animateFloatAsState(if (passedOver) 1f else 0f, tween(CHOICE_HOLD_MS), label = "fade")
    // The ones not picked leave to alternate sides, like a hand being cleared.
    val exitSide = if (index % 2 == 0) -1f else 1f

    val cycle = rememberInfiniteTransition(label = entry.id)
    val phase by cycle.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(entry.look.periodMs, easing = LinearEasing)),
        label = "phase",
    )

    val shape = RoundedCornerShape(18.dp)
    val accent = entry.look.accent
    Staggered(index) {
        Row(
            Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    val s = pressScale * (1f + 0.06f * lift)
                    scaleX = s
                    scaleY = s
                    alpha = 1f - fade
                    translationX = exitSide * fade * 64.dp.toPx()
                }
                .background(Color(0xE6151A20), shape)
                .border(1.dp, accent.copy(alpha = 0.28f + 0.72f * lift), shape)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = chosen == null,
                    onClick = onChoose,
                )
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .background(accent.copy(alpha = 0.14f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(38.dp)) { entry.look.glyph(this, phase, accent) }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (entry.look.tagline.isNotEmpty()) {
                    Text(entry.look.tagline, color = Color(0xFF9AA6B2), fontSize = 12.sp)
                }
                entry.note?.let { Text(it, color = Color(0xFF6F7B87), fontSize = 11.sp) }
            }
            Spacer(Modifier.width(8.dp))
            Text("›", color = accent, fontSize = 26.sp)
        }
    }
}

// --- Glyphs ------------------------------------------------------------
//
// Each is drawn into a square and given the card's animation phase, 0..1 and looping.
// They are pictures of the puzzles, not the app's readings of them, so nothing here is
// shared with the real overlays.

private fun DrawScope.cellInset(): Float = 1.5.dp.toPx()

/** A wall of buttons with one mine glowing and hopping about. */
private fun DrawScope.minesGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val cell = s / 4f
    val hop = (phase * 6f).toInt()
    val k = (hop * 7 + 3) % 16
    val pulse = 0.55f + 0.45f * sin(phase * 6f * 2f * PI.toFloat()).let { abs(it) }
    for (i in 0 until 16) {
        val c = Offset(i % 4 * cell + cell / 2f, i / 4 * cell + cell / 2f)
        if (i == k) {
            drawCircle(accent.copy(alpha = 0.35f * pulse), cell * 0.55f, c)
            drawCircle(accent, cell * 0.3f, c)
        } else {
            drawCircle(Color(0x55DDE5EC), cell * 0.26f, c)
        }
    }
}

/** Three rings of colour with a highlight running round the outside. */
private fun DrawScope.gemsGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val c = Offset(s / 2f, s / 2f)
    val stroke = s * 0.13f
    val rings = listOf(accent, Color(0xFF33DD77), Color(0xFF4C8DFF))
    rings.forEachIndexed { i, colour ->
        val r = s / 2f - stroke / 2f - i * stroke * 1.15f
        drawCircle(colour, r, c, style = Stroke(stroke))
    }
    val r = s / 2f - stroke / 2f
    drawArc(
        Color.White.copy(alpha = 0.85f),
        startAngle = phase * 360f,
        sweepAngle = 48f,
        useCenter = false,
        topLeft = Offset(c.x - r, c.y - r),
        size = Size(2 * r, 2 * r),
        style = Stroke(stroke),
    )
}

/** Three split-flap digits, one of them mid-flip. */
private fun DrawScope.terminalGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val gap = s * 0.06f
    val slotW = (s - 2 * gap) / 3f
    val h = s * 0.8f
    val top = (s - h) / 2f
    val flipping = (phase * 3f).toInt().coerceIn(0, 2)
    val local = phase * 3f - flipping
    for (i in 0 until 3) {
        val x = i * (slotW + gap)
        val half = h / 2f
        // The top half of the flipping slot folds down to the hinge and back up,
        // which is what a flap looks like edge-on.
        val fold = if (i == flipping) abs(cos(local * PI.toFloat())) else 1f
        drawRoundRect(accent.copy(alpha = 0.9f), Offset(x, top + half - half * fold), Size(slotW, half * fold), CornerRadius(gap))
        drawRoundRect(accent.copy(alpha = 0.6f), Offset(x, top + half), Size(slotW, half), CornerRadius(gap))
        drawLine(Color(0xFF0B0E11), Offset(x, top + half), Offset(x + slotW, top + half), 1.5.dp.toPx())
    }
}

/** Eight tiles round a ring, lighting clockwise from the top-left with a trail. */
private fun DrawScope.strategyGlyph(phase: Float, accent: Color) {
    val ring = listOf(0 to 0, 1 to 0, 2 to 0, 2 to 1, 2 to 2, 1 to 2, 0 to 2, 0 to 1)
    val s = size.minDimension
    val cell = s / 3f
    val inset = cellInset()
    val lit = (phase * 8f).toInt().coerceIn(0, 7)
    ring.forEachIndexed { i, (x, y) ->
        val behind = (lit - i + 8) % 8
        val alpha = when (behind) {
            0 -> 1f
            1 -> 0.55f
            2 -> 0.3f
            else -> 0.15f
        }
        drawRoundRect(
            accent.copy(alpha = alpha),
            Offset(x * cell + inset, y * cell + inset),
            Size(cell - 2 * inset, cell - 2 * inset),
            CornerRadius(inset * 2),
        )
    }
}

/** Two boards with a wall between: a purple tile on one lights its mirror on the other. */
private fun DrawScope.gridlockGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val wall = s * 0.12f
    val boardW = (s - wall) / 2f
    val cell = boardW / 3f
    val inset = cellInset() * 0.8f
    val purple = Color(0xFFB388FF)
    val target = Color(0xFF33DD77)
    val firing = phase < 0.5f
    val flash = if (firing) 1f - phase * 2f else 1f - (phase - 0.5f) * 2f
    for (board in 0 until 2) {
        val x0 = board * (boardW + wall)
        for (i in 0 until 9) {
            val x = i % 3
            val y = i / 3
            val colour = when {
                board == 0 && x == 0 && y == 1 -> purple.copy(alpha = if (firing) 0.5f + 0.5f * flash else 0.5f)
                board == 1 && x == 2 && y == 1 -> if (firing) Color(0x33DDE5EC) else target.copy(alpha = 0.4f + 0.6f * flash)
                else -> Color(0x33DDE5EC)
            }
            drawRoundRect(
                colour,
                Offset(x0 + x * cell + inset, y * cell + inset),
                Size(cell - 2 * inset, cell - 2 * inset),
                CornerRadius(inset),
            )
        }
    }
    drawRect(accent.copy(alpha = 0.35f), Offset(boardW + wall * 0.25f, 0f), Size(wall * 0.5f, s))
}

/**
 * Tiles dropping into a row one at a time from different players, then the row lighting
 * up as a word.
 */
private fun DrawScope.spellGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val n = 4
    val gap = s * 0.06f
    val w = (s - gap * (n - 1)) / n
    val h = w * 1.25f
    val top = (s - h) / 2f
    val players = listOf(Color(0xFFFF8C00), Color(0xFF33DD77), Color(0xFF4CC9F0), Color(0xFFF06292))
    // Four beats of dropping, then one of the whole word lit.
    val beat = phase * 5f
    val lit = beat >= 4f
    for (i in 0 until n) {
        val landed = (beat - i).coerceIn(0f, 1f)
        if (landed <= 0f) {
            drawRoundRect(Color(0x33DDE5EC), Offset(i * (w + gap), top), Size(w, h), CornerRadius(w * 0.18f))
            continue
        }
        val drop = (1f - landed) * h * 0.8f
        drawRoundRect(
            if (lit) accent else players[i],
            Offset(i * (w + gap), top - drop),
            Size(w, h),
            CornerRadius(w * 0.18f),
            alpha = 0.35f + 0.65f * landed,
        )
        // A letter's crossbar and stem, enough to read as a letter at this size.
        val x = i * (w + gap) + w / 2f
        val ink = Color(0xFF06121F)
        drawLine(ink, Offset(x, top - drop + h * 0.25f), Offset(x, top - drop + h * 0.75f), w * 0.14f)
        drawLine(ink, Offset(x - w * 0.22f, top - drop + h * 0.25f), Offset(x + w * 0.22f, top - drop + h * 0.25f), w * 0.14f)
    }
}

/**
 * Four tiles in a jumble sliding past one another into order, then lit as a word. Each
 * carries a bar at its own height, so in order they read as a staircase.
 */
private fun DrawScope.jumbleGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val n = 4
    val gap = s * 0.06f
    val w = (s - gap * (n - 1)) / n
    val h = w * 1.25f
    val top = (s - h) / 2f
    // Where each tile starts; it ends at its own index.
    val from = intArrayOf(2, 0, 3, 1)
    // Held jumbled, a slide into place, then lit for the rest of the cycle.
    val t = ((phase - 0.2f) / 0.4f).coerceIn(0f, 1f)
    val ease = t * t * (3f - 2f * t)
    val lit = phase >= 0.65f
    val ink = Color(0xFF06121F)
    for (i in 0 until n) {
        val x = (from[i] + (i - from[i]) * ease) * (w + gap)
        // Alternate tiles rise and dip as they move, so they pass rather than collide.
        val lift = sin(ease * PI.toFloat()) * h * 0.22f * (if (i % 2 == 0) 1f else -1f)
        val y = top - lift
        drawRoundRect(if (lit) accent else Color(0xFF3A4654), Offset(x, y), Size(w, h), CornerRadius(w * 0.18f))
        val bar = y + h * (0.25f + 0.5f * i / (n - 1))
        drawLine(if (lit) ink else Color(0xFFDDE5EC), Offset(x + w * 0.25f, bar), Offset(x + w * 0.75f, bar), w * 0.14f)
    }
}

/**
 * Six tiles of a board, lit one at a time in counting order, which is not their order on
 * the board; each one passed is shaded. Then a beat with all of them shaded, and round again.
 */
private fun DrawScope.sequenceGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val cols = 3
    val rows = 2
    val gap = s * 0.07f
    val w = (s - gap * (cols - 1)) / cols
    val h = w * 1.1f
    val top = (s - (h * rows + gap)) / 2f
    // Where each count lands, tile by tile.
    val order = intArrayOf(4, 0, 5, 2, 1, 3)
    val beat = (phase * (order.size + 1)).toInt()
    val ink = Color(0xFF06121F)
    for (tile in 0 until cols * rows) {
        val rank = order.indexOf(tile)
        val x = (tile % cols) * (w + gap)
        val y = top + (tile / cols) * (h + gap)
        val colour = when {
            rank == beat -> accent
            rank < beat -> Color(0x1FDDE5EC)
            else -> Color(0x55DDE5EC)
        }
        drawRoundRect(colour, Offset(x, y), Size(w, h), CornerRadius(w * 0.18f))
        // A bar per tile, longer for a later count, so they read as numbers of different sizes.
        val bar = w * (0.2f + 0.08f * rank)
        drawLine(
            if (rank == beat) ink else Color(0xFFDDE5EC).copy(alpha = if (rank < beat) 0.25f else 0.8f),
            Offset(x + (w - bar) / 2f, y + h / 2f),
            Offset(x + (w + bar) / 2f, y + h / 2f),
            w * 0.12f,
        )
    }
}

/**
 * Two copies of a little picture, a sun appearing in the second, then boxed -- which is
 * the whole of what the mode does.
 */
/**
 * Four little 3x3 panels, two pairs; a line draws itself from each panel to its twin in
 * turn, and the pair it joins lights.
 */
private fun DrawScope.linkGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val tile = s * 0.36f
    val dot = tile / 3f
    // Top-left pairs with bottom-right, top-right with bottom-left.
    val corners = listOf(Offset(0f, 0f), Offset(s - tile, 0f), Offset(0f, s - tile), Offset(s - tile, s - tile))
    val patterns = listOf(
        listOf(0xFFFF3B3B, 0xFFFFE03B, 0xFF3B8FFF),
        listOf(0xFF4DFF6E, 0xFFB94DFF, 0xFFFF3B3B),
        listOf(0xFF4DFF6E, 0xFFB94DFF, 0xFFFF3B3B),
        listOf(0xFFFF3B3B, 0xFFFFE03B, 0xFF3B8FFF),
    )
    val pairs = listOf(0 to 3, 1 to 2)
    val active = (phase * 2f).toInt().coerceIn(0, 1)
    val draw = (phase * 2f - active).coerceIn(0f, 1f)
    for ((i, corner) in corners.withIndex()) {
        val lit = pairs[active].first == i || pairs[active].second == i
        for (k in 0 until 9) {
            val colour = Color(patterns[i][(k / 3 + k % 3) % 3])
            drawCircle(
                colour.copy(alpha = if (lit) 1f else 0.35f),
                dot * 0.36f,
                Offset(corner.x + (k % 3) * dot + dot / 2f, corner.y + (k / 3) * dot + dot / 2f),
            )
        }
    }
    val (a, b) = pairs[active]
    val from = corners[a] + Offset(tile / 2f, tile / 2f)
    val to = corners[b] + Offset(tile / 2f, tile / 2f)
    val end = Offset(from.x + (to.x - from.x) * draw, from.y + (to.y - from.y) * draw)
    drawLine(accent, from, end, strokeWidth = s * 0.05f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
}

/**
 * A little board of coloured buttons; all but four of them dim, and those four -- an S -- are
 * the shape that was hiding there.
 */
private fun DrawScope.undercoverGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val n = 5
    val b = s / n
    val colours = listOf(0xFFFF3B3B, 0xFFFFE03B, 0xFF4DFF6E, 0xFF3B8FFF, 0xFFB94DFF)
    val shape = setOf(2 * n + 2, 2 * n + 3, 3 * n + 1, 3 * n + 2)
    // Hidden, then out in the open for the second half, fading either way.
    val shown = ((phase - 0.35f) * 6f).coerceIn(0f, 1f) * ((1f - phase) * 8f).coerceIn(0f, 1f)
    for (k in 0 until n * n) {
        val colour = Color(colours[(k * 7 + k / n * 3) % colours.size])
        val centre = Offset((k % n) * b + b / 2f, (k / n) * b + b / 2f)
        if (k in shape) {
            drawCircle(accent.copy(alpha = shown), b * 0.5f, centre)
            drawCircle(colour, b * 0.34f, centre)
        } else {
            drawCircle(colour.copy(alpha = 1f - 0.75f * shown), b * 0.34f, centre)
        }
    }
}

private fun DrawScope.spotGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val gap = s * 0.08f
    val w = (s - gap) / 2f
    val h = w * 1.25f
    val top = (s - h) / 2f
    val hill = Color(0xFF33DD77)
    for (i in 0 until 2) {
        val x0 = i * (w + gap)
        drawRoundRect(Color(0x33DDE5EC), Offset(x0, top), Size(w, h), CornerRadius(w * 0.12f))
        drawCircle(hill.copy(alpha = 0.8f), w * 0.42f, Offset(x0 + w * 0.5f, top + h * 1.05f))
    }
    // The sun fades in on the second, and the box draws itself round it once it is there.
    val appear = (phase * 3f).coerceIn(0f, 1f)
    val boxed = ((phase - 0.4f) * 4f).coerceIn(0f, 1f)
    val centre = Offset(w + gap + w * 0.68f, top + h * 0.3f)
    drawCircle(Color(0xFFFFD166).copy(alpha = appear), w * 0.14f, centre)
    if (boxed > 0f) {
        val r = w * 0.26f
        drawRect(
            accent.copy(alpha = boxed),
            Offset(centre.x - r, centre.y - r),
            Size(2 * r, 2 * r),
            style = Stroke(1.5.dp.toPx()),
        )
    }
}

/**
 * Five colour pads, lit one after another in a little sequence, each press dropping a
 * tile into the log strip underneath.
 */
/**
 * A green frame round an L of four, and its piece -- the same L, lying on its side outside
 * -- turning a quarter and sliding in: the whole of what the room asks.
 */
private fun DrawScope.jigsawGlyph(phase: Float, accent: Color) {
    val s = size.minDimension
    val cell = s / 7f
    val gap = cell * 0.14f
    val tile = cell - gap
    val frame = Offset(cell * 0.5f, cell * 1.5f)
    // The frame: a ring of cells, five across and four down.
    for (c in 0 until 5) for (r in 0 until 4) {
        if (c in 1..3 && r in 1..2) continue
        drawRoundRect(accent.copy(alpha = 0.55f), frame + Offset(c * cell, r * cell), Size(tile, tile), CornerRadius(tile * 0.2f))
    }
    val piece = Color(0xFF3D8BFF)
    // The shape it fills, inside, faint until the piece arrives.
    val shape = listOf(1 to 1, 2 to 1, 3 to 1, 1 to 2)
    // Out, a beat to turn, a beat to slide, a beat to rest in place.
    val t = (phase * 3f).coerceAtMost(2.999f)
    val turn = (t - 0.5f).coerceIn(0f, 1f)
    val slide = (t - 1.4f).coerceIn(0f, 1f)
    val home = frame + Offset(cell * 2f, cell * 1.5f)
    val start = Offset(cell * 6.3f, cell * 1.0f)
    for ((c, r) in shape) {
        drawRoundRect(piece.copy(alpha = 0.18f), frame + Offset(c * cell, r * cell), Size(tile, tile), CornerRadius(tile * 0.2f))
    }
    val centre = start + (home - start) * slide
    val angle = (-90f + 90f * turn) * (Math.PI / 180f).toFloat()
    val cos = kotlin.math.cos(angle)
    val sin = kotlin.math.sin(angle)
    for ((c, r) in shape) {
        // About the shape's middle, (2, 1.5) in its own cells.
        val dx = (c - 2f) * cell
        val dy = (r - 1.5f) * cell
        val at = centre + Offset(dx * cos - dy * sin, dx * sin + dy * cos) - Offset(tile / 2f, tile / 2f)
        drawRoundRect(piece, at, Size(tile, tile), CornerRadius(tile * 0.2f))
    }
}

/**
 * A display framed by five rectangles of light in two colours, the outermost going out one at
 * a time -- the two colours taking turns, as the players do -- then the lot lit again.
 */
private fun DrawScope.insideOutGlyph(phase: Float, @Suppress("UNUSED_PARAMETER") accent: Color) {
    val s = size.minDimension
    val rings = listOf('B', 'B', 'G', 'B', 'G')
    val w = s
    val h = s * 0.72f
    val top = (s - h) / 2f
    val pitch = h * 0.085f
    val gone = (phase * (rings.size + 2)).toInt()
    val screen = pitch * rings.size + pitch * 0.3f
    drawRect(Color(0xFF0E1216), Offset(screen, top + screen), Size(w - 2 * screen, h - 2 * screen))
    for ((i, band) in rings.withIndex()) {
        val inset = pitch * (rings.size - 1 - i) + pitch / 2f
        val colour = INSIDE_OUT_COLOURS.getValue(band)
        drawRect(
            if (rings.size - 1 - i < gone) colour.copy(alpha = 0.12f) else colour,
            Offset(inset, top + inset),
            Size(w - 2 * inset, h - 2 * inset),
            style = Stroke(width = pitch * 0.7f),
        )
    }
}

private fun DrawScope.simonGlyph(phase: Float, @Suppress("UNUSED_PARAMETER") accent: Color) {
    val s = size.minDimension
    val colours = SimonColour.entries
    val order = intArrayOf(0, 3, 1, 4, 2)
    val gap = s * 0.04f
    val w = (s - gap * (colours.size - 1)) / colours.size
    val padTop = s * 0.12f
    val padH = s * 0.4f
    val beat = (phase * (order.size + 1)).toInt()
    colours.forEachIndexed { i, c ->
        val lit = beat < order.size && order[beat] == i
        drawRoundRect(
            c.fill.copy(alpha = if (lit) 1f else 0.35f),
            Offset(i * (w + gap), padTop),
            Size(w, padH),
            CornerRadius(w * 0.2f),
        )
    }
    val logTop = padTop + padH + s * 0.12f
    val tile = w * 0.8f
    for (k in 0 until minOf(beat + 1, order.size)) {
        drawRoundRect(
            colours[order[k]].fill,
            Offset(k * (w + gap) + (w - tile) / 2f, logTop),
            Size(tile, tile),
            CornerRadius(tile * 0.2f),
        )
    }
}

private fun DrawScope.plainGlyph(accent: Color) {
    val s = size.minDimension
    drawRoundRect(accent, Offset.Zero, Size(s, s), CornerRadius(s * 0.2f), style = Stroke(2.dp.toPx()))
}
