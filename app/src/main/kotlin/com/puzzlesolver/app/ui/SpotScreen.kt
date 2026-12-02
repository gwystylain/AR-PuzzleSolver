package com.puzzlesolver.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import com.puzzlesolver.app.pipeline.ScanPipeline
import com.puzzlesolver.app.spot.SpotController
import com.puzzlesolver.app.spot.SpotLobby
import com.puzzlesolver.core.puzzle.spot.SpotFinder
import com.puzzlesolver.spell.SpotResult
import com.puzzlesolver.spell.client.Link
import com.puzzlesolver.spell.client.Room
import com.puzzlesolver.spell.client.ServerAddress
import com.puzzlesolver.spell.client.SpellState

/**
 * Spot: seven photos of the screen, then every one of them back with what changed boxed.
 *
 * While photos are being taken the camera is behind this, and the only things over it are
 * the screen's outline -- green when the app can see the whole screen, so the user knows
 * the next photo will count -- the slots filling up, and the shutter at the bottom where
 * the thumb is. Once the last is in, the camera is covered by the answer.
 *
 * **Reset is always in the same place**, top right, whatever the round is doing: halfway
 * through the photos, while they are being compared, or over the answer. A round goes
 * wrong in the room for reasons the app cannot see -- a photo of the wrong picture, the
 * room starting again -- and starting over has to be one tap away at every moment.
 *
 * **Played as a lobby** on the Spellinator server: the host takes the photos, and everyone
 * else in the lobby sees how many are in and then the answer, the boxes at once and each
 * picture as it arrives. Only the host has Reset, which starts a new round for everyone. A
 * phone can also play alone, without a lobby -- for when the server cannot be reached.
 */
@Composable
fun SpotScreen(
    state: SpotController.State,
    camera: ScanPipeline.UiState,
    lobby: SpellState,
    pictures: SpotLobby.Pictures,
    /** The server in use, Spellinator's, or null if none has been set. */
    server: String?,
    /** Playing on this phone alone, without a lobby. */
    alone: Boolean,
    onTakePhoto: () -> Unit,
    /** Host or alone: throw the round away and start again. */
    onReset: () -> Unit,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onLeave: () -> Unit,
    onAlone: (Boolean) -> Unit,
    onDismissNotice: (Long) -> Unit,
    /** Returns what is wrong with the address, or null once it is set. */
    onSetServer: (String) -> String?,
) {
    var editingServer by remember { mutableStateOf(false) }
    val room = lobby.room
    val line: @Composable () -> Unit = { if (room != null) WallLobbyLine(room, lobby.link, onLeave) }
    Box(Modifier.fillMaxSize()) {
        when {
            room == null && !alone -> SpotLobbies(
                lobby,
                server,
                onHost,
                onJoin,
                onAlone = { onAlone(true) },
                onEditServer = { editingServer = true },
            )
            room == null -> Round(state, camera, onTakePhoto, onReset) { AloneLine { onAlone(false) } }
            room.isHost -> {
                // A host who took over from one who left has the answer they left, not their own.
                val inherited = room.spotResult?.takeIf {
                    !pictures.own && state.phase == SpotController.Phase.TAKING && state.thumbnails.isEmpty() && !state.busy
                }
                if (inherited != null) {
                    Results(SpotLobby.shown(inherited, pictures), lobbyStatus(room, inherited), onReset, line)
                } else {
                    Round(state, camera, onTakePhoto, onReset, line)
                }
            }
            else -> {
                val result = room.spotResult
                when {
                    result != null && pictures.own && state.phase == SpotController.Phase.DONE ->
                        Results(state.results, state.status, onReset = null, top = line)
                    result != null -> Results(SpotLobby.shown(result, pictures), lobbyStatus(room, result), onReset = null, top = line)
                    else -> Waiting(room, line)
                }
            }
        }
        NoticeBanner(lobby.notice, onDismissNotice, Modifier.align(Alignment.TopCenter))
    }
    if (editingServer) ServerDialog(server, onSetServer, onDone = { editingServer = false })
}

/** This phone's own round: the camera and the shutter, then the answer. */
@Composable
private fun Round(
    state: SpotController.State,
    camera: ScanPipeline.UiState,
    onTakePhoto: () -> Unit,
    onReset: () -> Unit,
    top: @Composable () -> Unit,
) {
    when (state.phase) {
        SpotController.Phase.DONE -> Results(state.results, state.status, onReset, top)
        else -> Taking(state, camera, onTakePhoto, onReset, top)
    }
}

/**
 * A line on the lobby's answer: how many photos, and whether the pictures are all here. Not
 * whose: the host now may not be the one who took them.
 */
private fun lobbyStatus(room: Room, result: SpotResult): String {
    val coming = result.photos.indices.count { room.spotPictures and (1 shl it) == 0 }
    return "${result.photos.size} photos compared" + if (coming > 0) "  ·  pictures coming" else ""
}

// --- Before a round -----------------------------------------------------------

/** Not in a lobby: host one, join one, or play alone. Laid out for a phone held upright. */
@Composable
private fun SpotLobbies(
    state: SpellState,
    server: String?,
    onHost: () -> Unit,
    onJoin: (String) -> Unit,
    onAlone: () -> Unit,
    onEditServer: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(BACKGROUND)
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Spot", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, modifier = Modifier.weight(1f))
            if (server != null) LinkPill(state.link)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Host to take the photos; join to see every difference on your own phone.",
            color = SUBTLE,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(16.dp))
        if (server == null) {
            Text(
                "No server set. A lobby needs one: the same one as Spellinator.",
                color = SUBTLE,
                fontSize = 14.sp,
            )
            Spacer(Modifier.height(12.dp))
            BigButton("Set the server", OUTLINE, enabled = true, onClick = onEditServer)
        } else {
            BigButton(
                text = if (state.joining) "Opening a lobby" else "Host and take the photos",
                colour = OUTLINE,
                enabled = !state.joining,
                onClick = onHost,
            )
        }
        Text(
            "Or take them on this phone alone  ›",
            color = SUBTLE,
            fontSize = 14.sp,
            modifier = Modifier.clickable(onClick = onAlone).padding(vertical = 12.dp),
        )
        if (server == null) return@Column
        Spacer(Modifier.height(8.dp))
        Text("OPEN LOBBIES", color = FAINT, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f)) {
            if (state.lobbies.isEmpty()) {
                Text(
                    if (state.link is Link.Online) "None yet. Host one and it shows up here on everyone else's phone."
                    else "Waiting for the server.",
                    color = SUBTLE,
                    fontSize = 14.sp,
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.lobbies, key = { it.id }) { lobby ->
                        WallLobbyRow(lobby, enabled = !state.joining) { onJoin(lobby.id) }
                    }
                }
            }
        }
        Text(
            "Server: ${ServerAddress.describe(server)}",
            color = FAINT,
            fontSize = 12.sp,
            modifier = Modifier.clickable(onClick = onEditServer).padding(vertical = 8.dp),
        )
    }
}

/** Over a round played alone: that it is, and the way back to the lobbies. */
@Composable
private fun AloneLine(onLobbies: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("On this phone alone", color = SUBTLE, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(
            "Lobbies  ›",
            color = OUTLINE,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clickable(onClick = onLobbies).padding(vertical = 4.dp),
        )
    }
}

/** Everyone but the host, before the answer: the lobby, and how the host is getting on. */
@Composable
private fun Waiting(room: Room, top: @Composable () -> Unit) {
    val taken = room.spotTaken
    Column(
        Modifier
            .fillMaxSize()
            .background(BACKGROUND)
            .systemBarsPadding()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SpotPanel {
            top()
            Spacer(Modifier.height(10.dp))
            Text("Spot", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                when {
                    taken >= SpotFinder.PHOTOS -> "P${room.host} is comparing the photos. The differences show here in a moment."
                    taken > 0 -> "P${room.host} has taken $taken of ${SpotFinder.PHOTOS} photos. The differences show here when they are compared."
                    else -> "P${room.host} takes the photos. The differences show here when they are compared."
                },
                color = SUBTLE,
                fontSize = 14.sp,
            )
        }
        Slots(emptyList(), SpotFinder.PHOTOS, filled = taken)
        if (taken >= SpotFinder.PHOTOS) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = BOX)
            }
        }
    }
}

// --- The round ------------------------------------------------------------------

@Composable
private fun Taking(
    state: SpotController.State,
    camera: ScanPipeline.UiState,
    onTakePhoto: () -> Unit,
    onReset: () -> Unit,
    top: @Composable () -> Unit,
) {
    val taken = state.thumbnails.size
    val finding = state.phase == SpotController.Phase.FINDING
    val seen = camera.spotOutline.size == 8
    Box(Modifier.fillMaxSize()) {
        if (!finding) ScreenOutline(camera.spotOutline, Modifier.fillMaxSize())

        Column(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .systemBarsPadding()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SpotPanel {
                top()
                Header(
                    title = if (finding) "Spot  ·  comparing" else "Spot  ·  photo ${minOf(taken + 1, state.target)} of ${state.target}",
                    onReset = onReset,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Fit the whole screen in the frame and take a photo each time the picture changes.",
                    color = Color(0xFFB9C4CF),
                    fontSize = 13.sp,
                )
                if (!finding) {
                    // Before the first photo only: from then on the exposure is held.
                    val setting = seen && taken == 0 && !camera.spotExposureSettled
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when {
                            !seen -> "Looking for the screen"
                            setting -> "Screen in view  ·  setting the exposure"
                            else -> "Screen in view"
                        },
                        color = if (seen && !setting) OUTLINE else Color(0xFFFFD166),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                state.message?.let {
                    Spacer(Modifier.height(6.dp))
                    Text(it, color = Color(0xFFFFB4A9), fontSize = 13.sp)
                }
            }
        }

        if (finding) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .background(Color(0xE6101418), RoundedCornerShape(16.dp))
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = BOX)
                    Spacer(Modifier.height(12.dp))
                    Text("Finding the differences", color = Color.White, fontSize = 16.sp)
                }
            }
        }

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .systemBarsPadding()
                .padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Slots(state.thumbnails, state.target)
            Shutter(
                enabled = !finding && !state.busy,
                busy = state.busy,
                onClick = onTakePhoto,
            )
        }
    }
}

/**
 * The photos of the round: each one taken so far, then an empty numbered slot. The slots
 * share the width rather than having one of their own, so that seven fit across a phone
 * held upright -- at a fixed 52 dp they ran off its edge.
 */
@Composable
private fun Slots(thumbnails: List<ImageBitmap>, target: Int, filled: Int = thumbnails.size) {
    Row(
        Modifier
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .background(Color(0xCC101418), RoundedCornerShape(12.dp))
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (i in 0 until target) {
            val shape = RoundedCornerShape(6.dp)
            Box(
                Modifier
                    .weight(1f)
                    .aspectRatio(1.75f)
                    .clip(shape)
                    .border(1.dp, if (i < filled) OUTLINE else Color(0x55FFFFFF), shape)
                    .background(if (i < filled && i >= thumbnails.size) OUTLINE.copy(alpha = 0.25f) else Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                val thumb = thumbnails.getOrNull(i)
                if (thumb != null) {
                    Image(thumb, contentDescription = "Photo ${i + 1}", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Text("${i + 1}", color = Color(0x88FFFFFF), fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun Shutter(enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(76.dp)
            .border(4.dp, if (enabled) Color.White else Color(0x66FFFFFF), CircleShape)
            .padding(8.dp)
            .background(if (enabled) Color.White else Color(0x44FFFFFF), CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(28.dp), color = Color(0xFF101418), strokeWidth = 3.dp)
    }
}

/**
 * Where the app sees the screen, drawn over the camera. Dark under bright, like the other
 * overlays, because a screen in a ring of neon swallows a thin line of one colour.
 */
@Composable
private fun ScreenOutline(points: List<Float>, modifier: Modifier) {
    if (points.size != 8) return
    Canvas(modifier) {
        val path = Path().apply {
            moveTo(points[0], points[1])
            for (i in 1 until 4) lineTo(points[i * 2], points[i * 2 + 1])
            close()
        }
        drawPath(path, Color(0xCC000000), style = Stroke(width = 10f))
        drawPath(path, OUTLINE, style = Stroke(width = 4f))
    }
}

/**
 * Every photo with its difference boxed. [onReset] is null on a phone that is not the
 * lobby's host: a new round is the host's to start.
 */
@Composable
private fun Results(
    results: List<SpotController.Shown>,
    status: String,
    onReset: (() -> Unit)?,
    top: @Composable () -> Unit,
) {
    var zoomed by remember { mutableStateOf<Int?>(null) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0E11)),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(horizontal = 12.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            SpotPanel {
                top()
                Header(title = "Spot  ·  the differences", onReset = onReset)
                Spacer(Modifier.height(4.dp))
                Text(status, color = Color(0xFFB9C4CF), fontSize = 13.sp)
            }
            Spacer(Modifier.height(10.dp))
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 300.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(results) { i, shown ->
                    ResultCard(i, shown) { if (shown.image != null || shown.crop != null) zoomed = i }
                }
            }
        }

        // Tapped open to the full width, for a difference too small to make out in the
        // grid; tapped anywhere to close.
        zoomed?.let { i ->
            val shown = results.getOrNull(i)
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0xF00B0E11))
                    .clickable { zoomed = null }
                    .systemBarsPadding()
                    .padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (shown != null && (shown.image != null || shown.crop != null)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Photo ${i + 1}", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(8.dp))
                        BoxedImage(shown, Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Text("Tap to close", color = Color(0xFF6F7B87), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultCard(index: Int, shown: SpotController.Shown, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF151A20), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Photo ${index + 1}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(10.dp))
            Text(
                when {
                    shown.note != null -> "left out: ${shown.note}"
                    shown.image == null && shown.crop == null && !shown.coming -> "screen not found"
                    shown.differences.isEmpty() -> "no difference found"
                    shown.differences[0].faint -> "faint -- check it by eye"
                    shown.differences.size == 1 -> "1 difference"
                    else -> "${shown.differences.size} possible differences"
                },
                color = if (shown.note == null && shown.differences.isNotEmpty()) BOX else Color(0xFF9AA6B2),
                fontSize = 13.sp,
            )
            // Up here, not on the picture: the part round the difference can be anywhere on
            // it, and is the one thing on the card that must not be covered.
            if (shown.image == null && shown.coming) {
                Spacer(Modifier.weight(1f))
                CircularProgressIndicator(Modifier.size(12.dp), color = SUBTLE, strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (shown.crop == null) "on its way" else "rest on its way", color = SUBTLE, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        if (shown.image != null || shown.crop != null || shown.coming) {
            BoxedImage(shown, Modifier.fillMaxWidth())
        }
    }
}

/**
 * The straightened screen with a box round each difference, strongest boldest. From a lobby
 * the screen is the round's background with this photo's crop laid over it where it was cut
 * from; whichever has come is drawn, the crop first, since it is fetched first.
 */
@Composable
private fun BoxedImage(shown: SpotController.Shown, modifier: Modifier) {
    val image = shown.image
    val crop = shown.crop
    val rect = shown.cropRect
    val aspect = image?.let { it.width.toFloat() / it.height } ?: shown.aspect.takeIf { it > 0f } ?: (16f / 9f)
    Box(
        modifier
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1F2730))
            .drawBehind {
                val w = size.width
                val h = size.height
                if (image != null) drawImage(image, dstSize = IntSize(w.roundToInt(), h.roundToInt()))
                if (crop != null && rect != null && rect.size == 4) {
                    val x = (rect[0] * w).roundToInt()
                    val y = (rect[1] * h).roundToInt()
                    drawImage(
                        crop,
                        dstOffset = IntOffset(x, y),
                        dstSize = IntSize(((rect[2] * w).roundToInt() - x).coerceAtLeast(1), ((rect[3] * h).roundToInt() - y).coerceAtLeast(1)),
                    )
                }
            }
            .drawWithContent {
                drawContent()
                shown.differences.forEachIndexed { i, d -> drawDifference(d, strongest = i == 0) }
            },
    )
}

private fun DrawScope.drawDifference(d: SpotFinder.Difference, strongest: Boolean) {
    // Round the thing, not on it: a box traced on the difference's own edge would cover
    // the very pixels the user is meant to look at.
    val pad = size.width * BOX_PADDING
    val left = d.left * size.width - pad
    val top = d.top * size.height - pad
    val topLeft = Offset(left, top)
    val box = Size((d.right - d.left) * size.width + 2 * pad, (d.bottom - d.top) * size.height + 2 * pad)
    val width = if (strongest) 4.dp.toPx() else 2.5.dp.toPx()
    drawRect(Color(0xCC000000), topLeft, box, style = Stroke(width = width + 3.dp.toPx()))
    drawRect(if (strongest) BOX else BOX.copy(alpha = 0.7f), topLeft, box, style = Stroke(width = width))
}

@Composable
private fun Header(title: String, onReset: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp,
            modifier = Modifier.weight(1f),
        )
        if (onReset != null) {
            Button(
                onClick = onReset,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E)),
            ) {
                Text("Reset", fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun SpotPanel(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(Color(0xCC101418), RoundedCornerShape(12.dp))
            .padding(14.dp),
    ) {
        Column { content() }
    }
}

private val BACKGROUND = Color(0xFF0B0E11)
private val SUBTLE = Color(0xFFB9C4CF)
private val FAINT = Color(0xFF6F7B87)

/** The screen outline: the same green the terminal wall uses for "here". */
private val OUTLINE = Color(0xFF39FF88)

/**
 * The difference boxes: magenta, the one colour neither sample picture uses anywhere and
 * not the green the room itself rings its differences in.
 */
private val BOX = Color(0xFFFF3DCB)

/** Gap between a difference and its box, as a fraction of the screen's width. */
private const val BOX_PADDING = 0.012f
