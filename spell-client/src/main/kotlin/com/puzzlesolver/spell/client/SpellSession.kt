package com.puzzlesolver.spell.client

import com.puzzlesolver.spell.ClientMessage
import com.puzzlesolver.spell.ErrorCode
import com.puzzlesolver.spell.Game
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.InsideOutBoard
import com.puzzlesolver.spell.JigsawBoard
import com.puzzlesolver.spell.LobbyCode
import com.puzzlesolver.spell.LobbySummary
import com.puzzlesolver.spell.LinkBoard
import com.puzzlesolver.spell.LinkPlan
import com.puzzlesolver.spell.MinesBoard
import com.puzzlesolver.spell.MinesPlan
import com.puzzlesolver.spell.PlayerState
import com.puzzlesolver.spell.Protocol
import com.puzzlesolver.spell.Rules
import com.puzzlesolver.spell.SequenceBoard
import com.puzzlesolver.spell.ServerMessage
import com.puzzlesolver.spell.SpotBoard
import com.puzzlesolver.spell.SpotResult
import com.puzzlesolver.spell.UndercoverBoard
import com.puzzlesolver.spell.UndercoverResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * One phone's connection to a Spellinator lobby, kept up for as long as the screen is open.
 *
 * **Typing never waits for the network.** A letter appears the instant it is tapped and is
 * sent at once; if the link is down it is kept and sent when it is back. The phone owns its
 * own letters, so there is nothing to reconcile: the server's copy only ever catches up.
 * The word list is the server's, and [Room.current] says whether it has caught up yet.
 *
 * **A dropped link is the normal case, not the exceptional one.** Phones on cellular lose
 * their connection walking between rooms, switching masts, or switching to Wi-Fi. The seat
 * is held on the server for two minutes ([com.puzzlesolver.spell.Token] proves it is
 * yours), and this class gets it back:
 *
 * - it notices a dead link within [Timing.deadAfterMillis] -- a TCP connection on a phone
 *   that walked out of coverage does not close, it just goes quiet, so silence is the only
 *   signal there is;
 * - it retries at once and then backs off ([Timing.backoffMillis]), but never by more than
 *   five seconds, because the person on the other end is standing in a room waiting;
 * - it retries at once again whenever the phone's network changes ([reconnectNow]), rather
 *   than waiting out the backoff while a perfectly good connection is available.
 *
 * Every change of state is made on one coroutine, in order: OkHttp's callbacks and the
 * screen's taps both only post to it. That is what makes it safe without a lock.
 */
class SpellSession(
    /** A base address from [ServerAddress.parse]. */
    val server: String,
    private val http: OkHttpClient = spellHttpClient(),
    private val store: SessionStore = SessionStore.NONE,
    private val timing: Timing = Timing(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val log: (String) -> Unit = {},
    /** Whose lobbies this session browses and plays: Spellinator's word games, Sequence's board or Jigsaw's floor. */
    val game: Game = Game.SPELLINATOR,
) {
    data class Timing(
        val pingEveryMillis: Long = 2_000,
        /** Silence after which the link is taken to be dead. Pongs arrive every two seconds when it is not. */
        val deadAfterMillis: Long = 6_000,
        /** A connect, TLS included, that takes longer than this is abandoned and retried. */
        val connectTimeoutMillis: Long = 8_000,
        val backoffMillis: List<Long> = listOf(0, 250, 500, 1_000, 2_000, 3_000, 5_000),
        /** How long a connection has to last before the backoff starts again from zero. */
        val stableAfterMillis: Long = 5_000,
        /**
         * How long a change can go unacknowledged on a live link before it is sent again.
         * Nothing is lost on a working TCP connection, so this only ever fires when the
         * server refused the message -- rate limiting -- and it is what stops that leaving
         * the server's copy of this phone's letters behind for good.
         */
        val resendAfterMillis: Long = 1_000,
    )

    private val endpoint = ServerAddress.endpoint(server)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val inbox = Channel<() -> Unit>(Channel.UNLIMITED)
    private val _state = MutableStateFlow(SpellState())
    val state: StateFlow<SpellState> = _state.asStateFlow()

    /**
     * Spot's pictures, over plain HTTP beside the socket: the same connection pool, but with
     * timeouts, since a picture that stalls must not hang for ever the way a quiet socket may.
     */
    private val pictureHttp: OkHttpClient by lazy {
        http.newBuilder()
            .readTimeout(PICTURE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(PICTURE_TIMEOUT_SECONDS * 2, TimeUnit.SECONDS)
            .build()
    }
    private val pictureScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Spot: pictures to go up, in the order given, one at a time by one sender ([uploader]).
     * On a slow link pictures sent all at once share it and all arrive at the end; one at a
     * time, the first -- the crops round the differences -- arrive in a fraction of a second,
     * and over one connection rather than a handshake each.
     */
    private val uploadQueue = Channel<Upload>(Channel.UNLIMITED)
    private var uploader: Job? = null

    /** The round whose pictures are still wanted; any other's are given up on. */
    @Volatile
    private var uploadsFor: String? = null

    private class Upload(val round: String, val picture: Int, val bytes: ByteArray)

    /**
     * The seat, for the picture calls that run off the inbox coroutine: set by [publish]
     * whenever this phone holds a seat's token, null when it holds none.
     */
    @Volatile
    private var pictureSeat: PictureSeat? = null

    private data class PictureSeat(val lobby: String, val player: Int, val token: String)

    init {
        scope.launch {
            for (task in inbox) {
                try {
                    task()
                } catch (e: Exception) {
                    log("spell: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
    }

    // --- What the screen calls. Each only posts; nothing here touches state directly. ---

    fun start() = post {
        if (running) return@post
        running = true
        restore()
        heartbeat = scope.launch {
            while (isActive) {
                delay(timing.pingEveryMillis)
                post { beat() }
            }
        }
        connect()
    }

    /** Closes the connection but keeps the seat, which the server holds for a while. */
    fun stop() = post { halt() }

    /** [stop], for good. */
    fun close() {
        post {
            halt()
            scope.cancel()
            pictureScope.cancel()
            uploadQueue.close()
        }
        inbox.close()
    }

    /** The phone's network has changed: try now rather than waiting out a backoff or a dead socket. */
    fun reconnectNow() = post {
        if (!running) return@post
        log("spell: network changed, reconnecting")
        attempt = 0
        connect()
    }

    /** The phone has no network at all; stop pretending the socket might still be fine. */
    fun networkLost() = post {
        if (running && socket != null) lost("no network")
    }

    fun host(mode: GameMode = GameMode.CLASSIC) = post {
        if (lobby != null || wanted != null) return@post
        wanted = Wanted.Host(mode)
        if (online) send(ClientMessage.Host(mode))
        publish()
    }

    fun join(id: String) = post {
        if (lobby != null || wanted != null || !LobbyCode.isValid(id)) return@post
        wanted = Wanted.Join(id)
        if (online) send(ClientMessage.Join(id))
        publish()
    }

    fun leave() = post {
        if (lobby == null && wanted == null) return@post
        if (seated) send(ClientMessage.Leave)
        dropSeat()
        if (online) send(ClientMessage.Browse(game))
        publish()
    }

    fun type(letter: Char) = post {
        if (lobby == null || letter !in 'A'..'Z' || letters.length >= Rules.MAX_LETTERS) return@post
        changeLetters(letters + letter)
    }

    fun backspace() = post {
        if (lobby == null || letters.isEmpty()) return@post
        changeLetters(letters.dropLast(1))
    }

    fun clear() = post {
        if (lobby == null || letters.isEmpty()) return@post
        changeLetters("")
    }

    fun setLength(length: Int) = post {
        if (lobby == null || !Rules.isValidLength(length) || length == shownLength()) return@post
        val change = PendingLength(++seq, length)
        pendingLength = change
        if (seated) {
            send(ClientMessage.SetLength(change.seq, change.length))
            changeSentAt = now()
        }
        persist()
        publish()
    }

    /** One and Done 2.0, host only: every letter is in, find the word. */
    fun solve() = post {
        val room = latest ?: return@post
        if (seated && room.mode == GameMode.ONE_AND_DONE && me == room.host) send(ClientMessage.Solve)
    }

    /** One and Done 2.0, host only: save the word on screen as the round's next. */
    fun saveWord() = post {
        val room = latest ?: return@post
        val word = room.word ?: return@post
        if (room.saved.size < Rules.ONE_AND_DONE_WORDS) setSaved(room, room.saved + word)
    }

    /** One and Done 2.0, host only: take back the last saved word. */
    fun undoSaved() = post {
        val room = latest ?: return@post
        if (room.saved.isNotEmpty()) setSaved(room, room.saved.dropLast(1))
    }

    /** One and Done 2.0, host only: start a fresh round of three. */
    fun newRound() = post {
        val room = latest ?: return@post
        if (room.saved.isNotEmpty()) setSaved(room, emptyList())
    }

    /**
     * Sequence: [slot] of the board now holds [value], or nothing. Shown here at once and sent
     * at once; kept and sent again, like letters, until the server has it.
     */
    fun setSlot(slot: Int, value: Int?) = post {
        if (!onBoard() || slot !in 0 until SequenceBoard.SLOTS) return@post
        if (value != null && value !in SequenceBoard.VALUES) return@post
        val change = PendingSlot(++seq, value)
        pendingSlots[slot] = change
        if (seated) {
            send(ClientMessage.SetSlot(change.seq, slot, value))
            changeSentAt = now()
        }
        persist()
        publish()
    }

    /** Sequence, host only: light the next number up, shading the one lit now. */
    fun count() = post {
        if (!hostsBoard()) return@post
        val at = shownCount()
        val next = SequenceBoard.next(shownSlots(), at)
        if (next != at) changeCount(next)
    }

    /** Sequence, host only: one step of the count back, for a press too many. */
    fun countBack() = post {
        if (!hostsBoard()) return@post
        val at = shownCount() ?: return@post
        changeCount(SequenceBoard.previous(shownSlots(), at))
    }

    /**
     * Jigsaw: [region] of the floor is now [cells], or has not been read when null. Shown here
     * at once and sent at once; kept and sent again until the server has it, like a slot.
     */
    fun setRegion(region: Int, cells: String?) = post {
        if (!onFloor() || region !in 0 until JigsawBoard.REGIONS) return@post
        if (cells != null && !JigsawBoard.isValid(cells)) return@post
        val change = PendingRegion(++seq, cells)
        pendingRegions[region] = change
        if (seated) {
            send(ClientMessage.SetRegion(change.seq, region, cells))
            changeSentAt = now()
        }
        persist()
        publish()
    }

    /**
     * Mines, host only: the wall as this phone's scan read it, or null for a new round, which
     * clears the budget with it. Shown here at once; kept and sent again until the server has it.
     */
    fun setMinesBoard(board: String?) = post {
        if (!hostsWall()) return@post
        if (board != null && !MinesBoard.isValid(board)) return@post
        val change = PendingMinesBoard(++seq, board)
        pendingMinesBoard = change
        // Corrections to the board this replaces, and a budget for the round it ends, are moot.
        pendingCells.clear()
        if (board == null) pendingBudget = null
        if (seated) {
            send(ClientMessage.SetMinesBoard(change.seq, board))
            changeSentAt = now()
        }
        publish()
    }

    /**
     * Mines: the button at [col], [row] is really [kind], one of [MinesBoard.EDITABLE]. Anyone
     * may; the green is left alone. Shown here at once and sent at once, like a slot.
     */
    fun setMinesCell(col: Int, row: Int, kind: Char) = post {
        if (!onWall() || kind !in MinesBoard.EDITABLE) return@post
        val board = shownMinesBoard() ?: return@post
        val now = MinesBoard.at(board, col, row) ?: return@post
        if (now == MinesBoard.GREEN) return@post
        val change = PendingCell(++seq, col, row, kind)
        pendingCells[row * MinesBoard.MAX_COLUMNS + col] = change
        if (seated) {
            send(ClientMessage.SetMinesCell(change.seq, col, row, kind.toString()))
            changeSentAt = now()
        }
        publish()
    }

    /** Mines: the round's mines are [budget], or none is set. Anyone may. */
    fun setBudget(budget: Int?) = post {
        if (!onWall()) return@post
        if (budget != null && budget !in MinesBoard.BUDGETS) return@post
        val change = PendingBudget(++seq, budget)
        pendingBudget = change
        if (seated) {
            send(ClientMessage.SetBudget(change.seq, budget))
            changeSentAt = now()
        }
        publish()
    }

    /**
     * Mines, host only: the plan for the board and budget at [MinesPlan.rev]. The newest is
     * kept and sent again until the server has it; one for an older revision it drops.
     */
    fun setMinesPlan(plan: MinesPlan?) = post {
        if (!hostsWall()) return@post
        if (plan != null && !MinesBoard.isValid(plan)) return@post
        val change = PendingPlan(++seq, plan)
        pendingPlan = change
        if (seated) {
            send(ClientMessage.SetMinesPlan(change.seq, plan))
            changeSentAt = now()
        }
        publish()
    }

    /**
     * Link, host only: the wall as this phone's scan read it or its host corrected it, or null
     * for a new round. Whatever was planned and stepped through goes with the old board.
     * Shown here at once; kept and sent again until the server has it.
     */
    fun setLinkBoard(board: String?) = post {
        if (!hostsLink()) return@post
        if (board != null && !LinkBoard.isValid(board)) return@post
        val change = PendingLinkBoard(++seq, board)
        pendingLinkBoard = change
        pendingLinkPlan = null
        pendingLinkStep = null
        if (seated) {
            send(ClientMessage.SetLinkBoard(change.seq, board))
            changeSentAt = now()
        }
        publish()
    }

    /** Link, host only: who presses what for the board at [LinkPlan.rev]. The newest is kept and resent. */
    fun setLinkPlan(plan: LinkPlan?) = post {
        if (!hostsLink()) return@post
        if (plan != null && !LinkBoard.isValid(plan)) return@post
        val change = PendingLinkPlan(++seq, plan)
        pendingLinkPlan = change
        if (seated) {
            send(ClientMessage.SetLinkPlan(change.seq, plan))
            changeSentAt = now()
        }
        publish()
    }

    /** Link, host only: the pair being pressed now. Shown here at once, like the count. */
    fun setLinkStep(step: Int) = post {
        if (!hostsLink()) return@post
        if (step !in 0..LinkBoard.MAX_TURNS) return@post
        val change = PendingLinkStep(++seq, step)
        pendingLinkStep = change
        if (seated) {
            send(ClientMessage.SetLinkStep(change.seq, step))
            changeSentAt = now()
        }
        publish()
    }

    /**
     * Undercover, host only: the wall this phone scanned and where its shape is, or null for a
     * new round. Shown here at once; kept and sent again until the server has it.
     */
    fun setUndercover(result: UndercoverResult?) = post {
        if (!hostsUndercover()) return@post
        if (result != null && !UndercoverBoard.isValid(result)) return@post
        val change = PendingUndercover(++seq, result)
        pendingUndercover = change
        if (seated) {
            send(ClientMessage.SetUndercover(change.seq, result))
            changeSentAt = now()
        }
        publish()
    }

    /** Spot, host only: how many photos of the round are kept. A value, shown here at once. */
    fun setSpotTaken(taken: Int) = post {
        if (!hostsSpot()) return@post
        if (taken !in 0..SpotBoard.PHOTOS) return@post
        val change = PendingSpotTaken(++seq, taken)
        pendingSpotTaken = change
        if (seated) {
            send(ClientMessage.SetSpotTaken(change.seq, taken))
            changeSentAt = now()
        }
        publish()
    }

    /**
     * Spot, host only: the round's answer, or null for a new round, which also counts the
     * photos back to none. Pictures still going up for any other round are given up on.
     */
    fun setSpotResult(result: SpotResult?) = post {
        if (!hostsSpot()) return@post
        if (result != null && !SpotBoard.isValid(result)) return@post
        val change = PendingSpotResult(++seq, result)
        pendingSpotResult = change
        if (result == null) pendingSpotTaken = null
        dropUploads(keep = result?.round)
        if (seated) {
            send(ClientMessage.SetSpotResult(change.seq, result))
            changeSentAt = now()
        }
        publish()
    }

    /**
     * Spot, host only: picture [picture] of [round] -- a photo's crop, or the background at
     * [SpotBoard.BACKGROUND] -- as a JPEG or WebP. Sent over HTTP after every picture given
     * before it, and tried again -- through a dropped link, a server restarting -- until it is
     * in, the round changes, or the server says no for good.
     */
    fun putSpotPicture(round: String, picture: Int, bytes: ByteArray) = post {
        if (!SpotBoard.isValidRound(round) || !SpotBoard.isPicture(picture)) return@post
        if (bytes.size > SpotBoard.MAX_PICTURE_BYTES) {
            log("spot: picture $picture of $round is ${bytes.size} bytes, over the limit")
            return@post
        }
        uploadsFor = round
        uploadQueue.trySend(Upload(round, picture, bytes))
        if (uploader == null) {
            uploader = pictureScope.launch {
                for (next in uploadQueue) if (next.round == uploadsFor) upload(next)
            }
        }
    }

    /**
     * Spot: picture [picture] of [round] from the lobby this phone is seated in, or null when
     * it is not there (yet) or cannot be fetched now. Tried once; the caller asks again when
     * the lobby says it has come.
     */
    suspend fun spotPicture(round: String, picture: Int): ByteArray? = withContext(Dispatchers.IO) {
        val seat = pictureSeat ?: return@withContext null
        val request = Request.Builder()
            .url(pictureUrl(seat, round, picture))
            .header(Protocol.PLAYER_HEADER, seat.player.toString())
            .header(Protocol.TOKEN_HEADER, seat.token)
            .get()
            .build()
        try {
            pictureHttp.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    log("spot: picture $picture of $round: HTTP ${response.code}")
                    return@withContext null
                }
                response.body?.bytes()?.takeIf { it.size <= SpotBoard.MAX_PICTURE_BYTES }
            }
        } catch (e: IOException) {
            log("spot: picture $picture of $round: ${e.message}")
            null
        }
    }

    /**
     * Inside Out, host only: [players] play, so the first that many colours are in play. Shown
     * here at once; kept and sent again until the server has it.
     */
    fun setInsideOutPlayers(players: Int) = post {
        if (!hostsRoom() || players !in InsideOutBoard.PLAYERS) return@post
        val change = PendingIoPlayers(++seq, players)
        pendingIoPlayers = change
        if (seated) {
            send(ClientMessage.SetInsideOutPlayers(change.seq, players))
            changeSentAt = now()
        }
        persist()
        publish()
    }

    /**
     * Inside Out: display [display]'s bands are now [rings], inner first. Anyone sets any
     * display; shown here at once and sent at once, kept and sent again until the server has it.
     */
    fun setRings(display: Int, rings: String) = post {
        if (!inRoom() || display !in 0 until InsideOutBoard.DISPLAYS || !InsideOutBoard.isValidRings(rings)) return@post
        val change = PendingRings(++seq, rings)
        pendingRings[display] = change
        if (seated) {
            send(ClientMessage.SetRings(change.seq, display, rings))
            changeSentAt = now()
        }
        persist()
        publish()
    }

    /** Inside Out: the colour this player plays, or none. Shown here at once, like the rings. */
    fun setColour(colour: Char?) = post {
        if (!inRoom() || (colour != null && colour !in InsideOutBoard.COLOURS)) return@post
        val change = PendingColour(++seq, colour)
        pendingColour = change
        if (seated) {
            send(ClientMessage.SetColour(change.seq, colour?.toString()))
            changeSentAt = now()
        }
        persist()
        publish()
    }

    /** Host only: Sequence, wipe every number and the count; Jigsaw, every region; Inside Out, every display. */
    fun resetBoard() = post {
        if (!hostsReset()) return@post
        val s = ++seq
        pendingReset = s
        // Changes made before the reset are wiped by it; there is nothing left to resend.
        pendingSlots.clear()
        pendingRegions.clear()
        pendingRings.clear()
        pendingCount = null
        if (seated) {
            send(ClientMessage.ResetBoard(s))
            changeSentAt = now()
        }
        persist()
        publish()
    }

    fun dismissNotice(id: Long) = post {
        if (notice?.id == id) {
            notice = null
            publish()
        }
    }

    // --- Everything below runs on the inbox coroutine only. ---

    private sealed interface Wanted {
        data class Host(val mode: GameMode) : Wanted
        data class Join(val lobby: String) : Wanted
    }

    private data class PendingLength(val seq: Long, val length: Int)
    private data class PendingSlot(val seq: Long, val value: Int?)
    private data class PendingCount(val seq: Long, val at: Int?)
    private data class PendingRegion(val seq: Long, val cells: String?)
    private data class PendingMinesBoard(val seq: Long, val board: String?)
    private data class PendingCell(val seq: Long, val col: Int, val row: Int, val kind: Char)
    private data class PendingBudget(val seq: Long, val budget: Int?)
    private data class PendingPlan(val seq: Long, val plan: MinesPlan?)
    private data class PendingLinkBoard(val seq: Long, val board: String?)
    private data class PendingLinkPlan(val seq: Long, val plan: LinkPlan?)
    private data class PendingLinkStep(val seq: Long, val step: Int)
    private data class PendingUndercover(val seq: Long, val result: UndercoverResult?)
    private data class PendingSpotTaken(val seq: Long, val taken: Int)
    private data class PendingSpotResult(val seq: Long, val result: SpotResult?)
    private data class PendingIoPlayers(val seq: Long, val players: Int)
    private data class PendingRings(val seq: Long, val rings: String)
    private data class PendingColour(val seq: Long, val colour: Char?)

    /** Inside Out: changes made here that the server has not yet acknowledged; the rings by display. */
    private var pendingIoPlayers: PendingIoPlayers? = null
    private val pendingRings = HashMap<Int, PendingRings>()
    private var pendingColour: PendingColour? = null

    /** Link: the host's changes that the server has not yet acknowledged. */
    private var pendingLinkBoard: PendingLinkBoard? = null
    private var pendingLinkPlan: PendingLinkPlan? = null
    private var pendingLinkStep: PendingLinkStep? = null

    /** Undercover: the host's answer that the server has not yet acknowledged. */
    private var pendingUndercover: PendingUndercover? = null

    /** Spot: the host's count and answer that the server has not yet acknowledged. */
    private var pendingSpotTaken: PendingSpotTaken? = null
    private var pendingSpotResult: PendingSpotResult? = null

    /** Mines: changes made here that the server has not yet acknowledged. */
    private var pendingMinesBoard: PendingMinesBoard? = null
    private val pendingCells = HashMap<Int, PendingCell>()
    private var pendingBudget: PendingBudget? = null
    private var pendingPlan: PendingPlan? = null

    /** Jigsaw: regions changed here that the server has not yet acknowledged, by region. */
    private val pendingRegions = HashMap<Int, PendingRegion>()

    /** Sequence: slots changed here that the server has not yet acknowledged, by slot. */
    private val pendingSlots = HashMap<Int, PendingSlot>()
    private var pendingCount: PendingCount? = null
    /** Sequence: the seq of a reset the server has not yet acknowledged. */
    private var pendingReset: Long? = null

    private var running = false
    private var socket: WebSocket? = null
    /** Bumped for every new socket, so callbacks from an old one are ignored. */
    private var generation = 0
    private var attempt = 0
    private var retry: Job? = null
    private var heartbeat: Job? = null
    private var link: Link = Link.Idle
    private var connectingSince = 0L
    private var openedAt = 0L
    private var lastHeard = 0L
    private var rtt: Double? = null

    private var lobbies: List<LobbySummary> = emptyList()
    private var notice: Notice? = null
    private var noticeCount = 0L

    private var lobby: String? = null
    private var me: Int? = null
    private var token: String? = null
    private var seated = false
    private var wanted: Wanted? = null
    /** A resume was refused and a fresh seat in the same lobby has been asked for. */
    private var rejoining = false
    /** The server has a later change of ours than this phone remembers (it was restarted mid-change). */
    private var adoptServerLetters = false

    private var seq = 0L
    private var letters = ""
    private var lettersSeq = 0L
    private var pendingLength: PendingLength? = null
    private var latest: ServerMessage.State? = null
    /** When a change was last sent, for [Timing.resendAfterMillis]. */
    private var changeSentAt = 0L

    private val online: Boolean get() = link is Link.Online

    private fun post(task: () -> Unit) {
        inbox.trySend(task)
    }

    private fun now(): Long = System.nanoTime()

    private fun connect() {
        retry?.cancel()
        retry = null
        socket?.cancel()
        seated = false
        val g = ++generation
        link = Link.Connecting
        connectingSince = now()
        publish()
        socket = http.newWebSocket(Request.Builder().url(endpoint).build(), Listener(g))
    }

    private fun halt() {
        running = false
        retry?.cancel()
        heartbeat?.cancel()
        generation++
        socket?.close(1000, "bye")
        socket = null
        seated = false
        link = Link.Idle
        publish()
    }

    private inner class Listener(private val g: Int) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = post { if (g == generation) opened() }

        override fun onMessage(webSocket: WebSocket, text: String) = post { if (g == generation) received(text) }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            post { if (g == generation) lost(reason.ifEmpty { "closed ($code)" }) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) =
            post { if (g == generation) lost(reason.ifEmpty { "closed ($code)" }) }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = post {
            if (g != generation) return@post
            lost(
                when {
                    response != null -> "server said ${response.code}"
                    t is IOException -> t.message ?: "connection failed"
                    else -> t.javaClass.simpleName
                },
            )
        }
    }

    private fun opened() {
        val t = now()
        openedAt = t
        lastHeard = t
        link = Link.Online(rtt?.roundToInt())
        log("spell: connected to $endpoint")
        val id = lobby
        val player = me
        val proof = token
        val wanting = wanted
        when {
            id != null && player != null && proof != null -> send(ClientMessage.Resume(id, player, proof))
            id != null -> send(ClientMessage.Join(id))
            wanting is Wanted.Host -> send(ClientMessage.Host(wanting.mode))
            wanting is Wanted.Join -> send(ClientMessage.Join(wanting.lobby))
            else -> send(ClientMessage.Browse(game))
        }
        send(ClientMessage.Ping(t / 1000))
        publish()
    }

    private fun received(text: String) {
        lastHeard = now()
        val message = try {
            Protocol.decodeServer(text)
        } catch (e: Exception) {
            // A newer server may say things this phone does not know; that is not an error.
            return
        }
        when (message) {
            // Filtered here as well, for a server from before Sequence, which lists every lobby.
            is ServerMessage.Lobbies -> lobbies = message.lobbies.filter { it.mode.game == game }
            is ServerMessage.Joined -> joined(message)
            is ServerMessage.State -> if (message.lobby == lobby) state(message)
            ServerMessage.Left -> Unit
            // Jumble's, and never asked for on this connection.
            is ServerMessage.Jumbled -> Unit
            is ServerMessage.Error -> failed(message)
            is ServerMessage.Pong -> {
                val sample = (lastHeard / 1000 - message.at) / 1000.0
                // Quick to fall, slow to rise: the first ping meets a server that has not
                // warmed up yet, and one slow sample should not read as a slow link for
                // the next ten seconds, while a link that has really slowed still shows it.
                if (sample >= 0) {
                    rtt = rtt?.let { if (sample < it) it * 0.3 + sample * 0.7 else it * 0.7 + sample * 0.3 } ?: sample
                }
                link = Link.Online(rtt?.roundToInt())
            }
        }
        publish()
    }

    private fun joined(message: ServerMessage.Joined) {
        val freshLobby = message.lobby != lobby
        if (rejoining) notify("Your seat timed out -- you are back in as P${message.player}")
        wanted = null
        rejoining = false
        lobby = message.lobby
        me = message.player
        token = message.token
        seated = true
        if (freshLobby) latest = null
        if (seq < message.ack) seq = message.ack
        adoptServerLetters = message.ack > lettersSeq
        // Typed while the link was down, or sent on a connection that died before it arrived.
        val resent = sendUnacknowledged(message.ack)
        log("spell: seated as P${message.player} in ${message.lobby}, resent $resent")
        persist()
    }

    /** Sends every change the server has not acknowledged, oldest first, and says how many. */
    private fun sendUnacknowledged(ack: Long): Int {
        val unsent = buildList {
            if (lettersSeq > ack) add(lettersSeq to ClientMessage.SetLetters(lettersSeq, letters))
            pendingLength?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetLength(it.seq, it.length)) }
            for ((slot, change) in pendingSlots) {
                if (change.seq > ack) add(change.seq to ClientMessage.SetSlot(change.seq, slot, change.value))
            }
            pendingCount?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetCount(it.seq, it.at)) }
            for ((region, change) in pendingRegions) {
                if (change.seq > ack) add(change.seq to ClientMessage.SetRegion(change.seq, region, change.cells))
            }
            pendingReset?.takeIf { it > ack }?.let { add(it to ClientMessage.ResetBoard(it)) }
            pendingMinesBoard?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetMinesBoard(it.seq, it.board)) }
            for (cell in pendingCells.values) {
                if (cell.seq > ack) add(cell.seq to ClientMessage.SetMinesCell(cell.seq, cell.col, cell.row, cell.kind.toString()))
            }
            pendingBudget?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetBudget(it.seq, it.budget)) }
            pendingPlan?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetMinesPlan(it.seq, it.plan)) }
            pendingLinkBoard?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetLinkBoard(it.seq, it.board)) }
            pendingLinkPlan?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetLinkPlan(it.seq, it.plan)) }
            pendingLinkStep?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetLinkStep(it.seq, it.step)) }
            pendingUndercover?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetUndercover(it.seq, it.result)) }
            pendingSpotTaken?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetSpotTaken(it.seq, it.taken)) }
            pendingSpotResult?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetSpotResult(it.seq, it.result)) }
            pendingIoPlayers?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetInsideOutPlayers(it.seq, it.players)) }
            for ((display, change) in pendingRings) {
                if (change.seq > ack) add(change.seq to ClientMessage.SetRings(change.seq, display, change.rings))
            }
            pendingColour?.takeIf { it.seq > ack }?.let { add(it.seq to ClientMessage.SetColour(it.seq, it.colour?.toString())) }
        }
        for ((_, m) in unsent.sortedBy { it.first }) send(m)
        if (unsent.isNotEmpty()) changeSentAt = now()
        return unsent.size
    }

    private fun state(message: ServerMessage.State) {
        if (game != Game.SPELLINATOR && message.mode.game != game) {
            // A server from before Sequence, Jigsaw or Mines hosts a word lobby instead;
            // there is no board in it.
            send(ClientMessage.Leave)
            dropSeat()
            val name = when (game) {
                Game.JIGSAW -> "Jigsaw"
                Game.MINES -> "Mines lobbies"
                Game.LINK -> "Link lobbies"
                Game.SPOT -> "Spot lobbies"
                Game.INSIDE_OUT -> "Inside Out lobbies"
                Game.UNDERCOVER -> "Undercover lobbies"
                else -> "Sequence"
            }
            notify("The server is older than $name and needs updating")
            send(ClientMessage.Browse(game))
            return
        }
        latest = message
        val mine = message.players.firstOrNull { it.id == me } ?: return
        if (adoptServerLetters) {
            letters = mine.letters
            lettersSeq = mine.ack
            adoptServerLetters = false
            persist()
        }
        pendingLength?.let { if (mine.ack >= it.seq) pendingLength = null }
        pendingSlots.values.removeAll { it.seq <= mine.ack }
        pendingRegions.values.removeAll { it.seq <= mine.ack }
        pendingCount?.let { if (mine.ack >= it.seq) pendingCount = null }
        pendingReset?.let { if (mine.ack >= it) pendingReset = null }
        pendingMinesBoard?.let { if (mine.ack >= it.seq) pendingMinesBoard = null }
        pendingCells.values.removeAll { it.seq <= mine.ack }
        pendingBudget?.let { if (mine.ack >= it.seq) pendingBudget = null }
        pendingPlan?.let { if (mine.ack >= it.seq) pendingPlan = null }
        pendingLinkBoard?.let { if (mine.ack >= it.seq) pendingLinkBoard = null }
        pendingLinkPlan?.let { if (mine.ack >= it.seq) pendingLinkPlan = null }
        pendingLinkStep?.let { if (mine.ack >= it.seq) pendingLinkStep = null }
        pendingUndercover?.let { if (mine.ack >= it.seq) pendingUndercover = null }
        pendingSpotTaken?.let { if (mine.ack >= it.seq) pendingSpotTaken = null }
        pendingSpotResult?.let { if (mine.ack >= it.seq) pendingSpotResult = null }
        pendingIoPlayers?.let { if (mine.ack >= it.seq) pendingIoPlayers = null }
        pendingRings.values.removeAll { it.seq <= mine.ack }
        pendingColour?.let { if (mine.ack >= it.seq) pendingColour = null }
        // Counting is the host's; if that is no longer this phone, the server would refuse
        // these for ever, so they are dropped rather than resent.
        if (message.host != me) {
            pendingCount = null
            pendingReset = null
            pendingMinesBoard = null
            pendingPlan = null
            pendingLinkBoard = null
            pendingLinkPlan = null
            pendingLinkStep = null
            pendingUndercover = null
            pendingSpotTaken = null
            pendingSpotResult = null
            pendingIoPlayers = null
            dropUploads(keep = null)
        }
    }

    private fun failed(error: ServerMessage.Error) {
        log("spell: server error ${error.code}: ${error.message}")
        when (error.code) {
            ErrorCode.RESUME_FAILED -> {
                val id = lobby
                token = null
                me = null
                seated = false
                if (id != null && !rejoining) {
                    rejoining = true
                    send(ClientMessage.Join(id))
                } else {
                    dropSeat()
                    notify("Lost your seat")
                    send(ClientMessage.Browse(game))
                }
            }
            ErrorCode.LOBBY_NOT_FOUND -> {
                val id = lobby ?: (wanted as? Wanted.Join)?.lobby
                dropSeat()
                notify(if (id != null) "Lobby $id has closed" else "That lobby has closed")
                send(ClientMessage.Browse(game))
            }
            ErrorCode.LOBBY_FULL -> {
                val id = lobby ?: (wanted as? Wanted.Join)?.lobby
                dropSeat()
                notify(if (id != null) "Lobby $id is full" else "That lobby is full")
                send(ClientMessage.Browse(game))
            }
            ErrorCode.SERVER_FULL -> {
                wanted = null
                notify("The server has too many lobbies open -- try again in a minute")
            }
            // The rest mean this phone and the server disagree about something minor; the
            // next snapshot settles it.
            else -> Unit
        }
    }

    private fun lost(reason: String) {
        generation++
        socket?.cancel()
        socket = null
        seated = false
        if (!running) return
        val wait = timing.backoffMillis[minOf(attempt, timing.backoffMillis.lastIndex)]
            .let { if (it == 0L) 0L else (it * Random.nextDouble(0.8, 1.2)).toLong() }
        attempt++
        link = Link.Offline(reason, attempt)
        log("spell: link lost ($reason), retry $attempt in ${wait}ms")
        publish()
        retry = scope.launch {
            delay(wait)
            post { if (running && socket == null) connect() }
        }
    }

    private fun beat() {
        val ws = socket ?: return
        val t = now()
        when (link) {
            is Link.Connecting -> if ((t - connectingSince) / 1_000_000 > timing.connectTimeoutMillis) {
                lost("timed out connecting")
            }
            is Link.Online -> {
                if ((t - lastHeard) / 1_000_000 > timing.deadAfterMillis) {
                    lost("no reply from the server")
                    return
                }
                if (attempt != 0 && (t - openedAt) / 1_000_000 > timing.stableAfterMillis) attempt = 0
                ws.send(Protocol.encode(ClientMessage.Ping(t / 1000)))
                val ack = latest?.players?.firstOrNull { it.id == me }?.ack
                if (seated && ack != null && (t - changeSentAt) / 1_000_000 > timing.resendAfterMillis) {
                    sendUnacknowledged(ack)
                }
            }
            else -> Unit
        }
    }

    private fun send(message: ClientMessage) {
        socket?.send(Protocol.encode(message))
    }

    /**
     * Sends the round's saved words. Not kept for resending like letters are: a save lost to
     * a dropped connection simply has not happened yet, the word is still on the host's
     * screen, and the host taps again -- the server keeping its own copy is what matters.
     */
    private fun setSaved(room: ServerMessage.State, words: List<String>) {
        if (!seated || room.mode != GameMode.ONE_AND_DONE || me != room.host) return
        send(ClientMessage.SetSaved(++seq, words))
        persist()
    }

    private fun changeLetters(new: String) {
        letters = new
        lettersSeq = ++seq
        adoptServerLetters = false
        if (seated) {
            send(ClientMessage.SetLetters(lettersSeq, letters))
            changeSentAt = now()
        }
        persist()
        publish()
    }

    private fun dropSeat() {
        lobby = null
        me = null
        token = null
        seated = false
        wanted = null
        rejoining = false
        adoptServerLetters = false
        latest = null
        letters = ""
        lettersSeq = 0
        pendingLength = null
        pendingSlots.clear()
        pendingRegions.clear()
        pendingCount = null
        pendingReset = null
        pendingMinesBoard = null
        pendingCells.clear()
        pendingBudget = null
        pendingPlan = null
        pendingLinkBoard = null
        pendingLinkPlan = null
        pendingLinkStep = null
        pendingUndercover = null
        pendingSpotTaken = null
        pendingSpotResult = null
        pendingIoPlayers = null
        pendingRings.clear()
        pendingColour = null
        dropUploads(keep = null)
        store.clear()
    }

    private fun notify(text: String) {
        notice = Notice(++noticeCount, text)
    }

    private fun restore() {
        val saved = store.load() ?: return
        if (saved.server != server || !LobbyCode.isValid(saved.lobby)) {
            store.clear()
            return
        }
        lobby = saved.lobby
        me = saved.player
        token = saved.token
        letters = saved.letters
        lettersSeq = saved.lettersSeq
        seq = maxOf(saved.seq, saved.lettersSeq)
        log("spell: restored seat P${saved.player} in ${saved.lobby}")
    }

    private fun persist() {
        val id = lobby ?: return
        val player = me ?: return
        val t = token ?: return
        store.save(SessionStore.Saved(server, id, player, t, letters, lettersSeq, seq))
    }

    private fun shownLength(): Int = pendingLength?.length ?: latest?.length ?: Rules.DEFAULT_LENGTH

    /** Sequence: seated in a lobby whose state has come, and which has a board. */
    private fun onBoard(): Boolean = lobby != null && latest?.mode == GameMode.SEQUENCE

    private fun hostsBoard(): Boolean = onBoard() && me != null && me == latest?.host

    /** Jigsaw: seated in a lobby whose state has come, and which has a floor. */
    private fun onFloor(): Boolean = lobby != null && latest?.mode == GameMode.JIGSAW

    /** Mines: seated in a lobby whose state has come, and which has a wall. */
    private fun onWall(): Boolean = lobby != null && latest?.mode == GameMode.MINES

    private fun hostsWall(): Boolean = onWall() && me != null && me == latest?.host

    /** Mines: the board as the server has it, with this phone's changes it has yet to take in on top. */
    private fun shownMinesBoard(): String? {
        val replaced = pendingMinesBoard
        var board = if (replaced != null) replaced.board else latest?.minesBoard
        for (cell in pendingCells.values.sortedBy { it.seq }) {
            board = board?.let { MinesBoard.with(it, cell.col, cell.row, cell.kind) }
        }
        return board
    }

    /** Mines: the budget as set here, or as the server has it; none once a new round is on its way. */
    private fun shownBudget(): Int? {
        pendingBudget?.let { return it.budget }
        val replaced = pendingMinesBoard
        if (replaced != null && replaced.board == null) return null
        return latest?.budget
    }

    /** Mines: nothing of this phone's changes to the board or budget is still to reach the server. */
    private fun minesCurrent(): Boolean = pendingMinesBoard == null && pendingCells.isEmpty() && pendingBudget == null

    /** Link: seated in a lobby whose state has come, and which has a wall of panels. */
    private fun onLink(): Boolean = lobby != null && latest?.mode == GameMode.LINK

    private fun hostsLink(): Boolean = onLink() && me != null && me == latest?.host

    /** Link: the board as set here, or as the server has it. */
    private fun shownLinkBoard(): String? {
        pendingLinkBoard?.let { return it.board }
        return latest?.linkBoard
    }

    /** Link: the plan for the board on screen -- none while a board of this phone's is on its way. */
    private fun shownLinkPlan(): LinkPlan? {
        if (pendingLinkBoard != null) return null
        pendingLinkPlan?.let { return it.plan }
        val server = latest ?: return null
        return server.linkPlan?.takeIf { it.rev == server.linkRev }
    }

    private fun shownLinkStep(): Int {
        pendingLinkStep?.let { return it.step }
        if (pendingLinkBoard != null) return 0
        return latest?.linkStep ?: 0
    }

    private fun hostsUndercover(): Boolean =
        lobby != null && latest?.mode == GameMode.UNDERCOVER && me != null && me == latest?.host

    /** Undercover: the answer as sent from here, or as the server has it. */
    private fun shownUndercover(): UndercoverResult? {
        pendingUndercover?.let { return it.result }
        return latest?.undercover
    }

    /** Spot: seated in a lobby whose state has come, and which is a Spot lobby. */
    private fun onSpot(): Boolean = lobby != null && latest?.mode == GameMode.SPOT

    private fun hostsSpot(): Boolean = onSpot() && me != null && me == latest?.host

    /** Spot: the answer as set here, or as the server has it. */
    private fun shownSpotResult(): SpotResult? {
        pendingSpotResult?.let { return it.result }
        return latest?.spotResult
    }

    /** Spot: the count as set here, or as the server has it. */
    private fun shownSpotTaken(): Int {
        pendingSpotTaken?.let { return it.taken }
        pendingSpotResult?.let { return it.result?.photos?.size ?: 0 }
        return latest?.spotTaken ?: 0
    }

    /** Spot: which of the shown answer's pictures the server has; none for an answer not yet its. */
    private fun shownSpotPictures(): Int {
        val server = latest ?: return 0
        val shown = shownSpotResult() ?: return 0
        return if (server.spotResult?.round == shown.round) server.spotPictures else 0
    }

    /** Gives up on every picture still to go up, but [keep]'s. */
    private fun dropUploads(keep: String?) {
        uploadsFor = keep
    }

    /** One picture up, tried until it is in or there is no point; runs on [pictureScope]. */
    private suspend fun upload(next: Upload) {
        val round = next.round
        val photo = next.picture
        val body = next.bytes.toRequestBody(if (SpotBoard.isWebp(next.bytes)) WEBP else JPEG)
        var wait = 0L
        val started = now()
        while ((now() - started) / 1_000_000 < UPLOAD_GIVE_UP_MILLIS && round == uploadsFor) {
            if (wait > 0) delay(wait)
            wait = (wait * 2).coerceIn(500, 5_000)
            val seat = pictureSeat ?: continue
            val request = Request.Builder()
                .url(pictureUrl(seat, round, photo))
                .header(Protocol.PLAYER_HEADER, seat.player.toString())
                .header(Protocol.TOKEN_HEADER, seat.token)
                .put(body)
                .build()
            val code = try {
                pictureHttp.newCall(request).execute().use { it.code }
            } catch (e: IOException) {
                log("spot: picture $photo of $round not sent: ${e.message}")
                continue
            }
            when {
                code in 200..299 -> {
                    log("spot: picture $photo of $round sent, ${next.bytes.size} bytes")
                    return
                }
                // Not this phone's to send, or not a picture the server will ever take.
                code in 400..499 && code != 408 && code != 429 -> {
                    log("spot: picture $photo of $round refused, HTTP $code")
                    return
                }
                else -> log("spot: picture $photo of $round not taken yet, HTTP $code")
            }
        }
        if (round == uploadsFor) log("spot: gave up on picture $photo of $round")
    }

    private fun pictureUrl(seat: PictureSeat, round: String, photo: Int): String =
        ServerAddress.httpBase(server) + "${Protocol.SPOT_PATH}/${seat.lobby}/$round/$photo"

    /** The host of a lobby with something to reset: Sequence's board or Jigsaw's floor. */
    private fun hostsReset(): Boolean = (onBoard() || onFloor() || inRoom()) && me != null && me == latest?.host

    /** Inside Out: seated in a lobby whose state has come, and which has the room's displays. */
    private fun inRoom(): Boolean = lobby != null && latest?.mode == GameMode.INSIDE_OUT

    private fun hostsRoom(): Boolean = inRoom() && me != null && me == latest?.host

    /** Inside Out: how many play, as set here or as the server has it. */
    private fun shownIoPlayers(): Int =
        pendingIoPlayers?.players ?: latest?.ioPlayers?.takeIf { it in InsideOutBoard.PLAYERS } ?: InsideOutBoard.DEFAULT_PLAYERS

    /**
     * Inside Out: every display's bands, the server's with this phone's changes it has yet to
     * take in on top -- and none of a colour taken out of play.
     */
    private fun shownRings(): List<String> {
        val server = latest?.ioRings?.takeIf { it.size == InsideOutBoard.DISPLAYS }
        val pool = InsideOutBoard.pool(shownIoPlayers())
        return List(InsideOutBoard.DISPLAYS) { d ->
            val rings = pendingRings[d]?.rings ?: if (pendingReset != null || server == null) InsideOutBoard.EMPTY else server[d]
            InsideOutBoard.within(rings, pool)
        }
    }

    /** Jigsaw: the floor as the server has it, with this phone's changes it has yet to take in on top. */
    private fun shownRegions(): List<String?> {
        val server = latest?.regions?.takeIf { it.size == JigsawBoard.REGIONS }
        return List(JigsawBoard.REGIONS) { i ->
            val mine = pendingRegions[i]
            when {
                mine != null -> mine.cells
                pendingReset != null || server == null -> null
                else -> server[i]
            }
        }
    }

    /** Jigsaw: who set each region, this phone for one it has changed and the server has yet to take in. */
    private fun shownRegionBy(): List<Int?> {
        val server = latest?.regionBy?.takeIf { it.size == JigsawBoard.REGIONS }
        return List(JigsawBoard.REGIONS) { i ->
            val mine = pendingRegions[i]
            when {
                mine != null -> if (mine.cells == null) null else me
                pendingReset != null || server == null -> null
                else -> server[i]
            }
        }
    }

    /** Sequence: the board as the server has it, with this phone's changes it has yet to take in on top. */
    private fun shownSlots(): List<Int?> {
        val server = latest?.slots?.takeIf { it.size == SequenceBoard.SLOTS }
        return List(SequenceBoard.SLOTS) { i ->
            val mine = pendingSlots[i]
            when {
                mine != null -> mine.value
                pendingReset != null || server == null -> null
                else -> server[i]
            }
        }
    }

    private fun shownCount(): Int? {
        pendingCount?.let { return it.at }
        return if (pendingReset != null) null else latest?.counted
    }

    private fun changeCount(at: Int?) {
        val change = PendingCount(++seq, at)
        pendingCount = change
        if (seated) {
            send(ClientMessage.SetCount(change.seq, at))
            changeSentAt = now()
        }
        persist()
        publish()
    }

    private fun publish() {
        val room = lobby?.let { id ->
            val server = latest?.takeIf { it.lobby == id }
            val mine = server?.players?.firstOrNull { it.id == me }
            val newest = maxOf(
                lettersSeq,
                pendingLength?.seq ?: 0,
                pendingSlots.values.maxOfOrNull { it.seq } ?: 0,
                pendingRegions.values.maxOfOrNull { it.seq } ?: 0,
                maxOf(pendingCount?.seq ?: 0, pendingReset ?: 0),
                maxOf(
                    pendingMinesBoard?.seq ?: 0,
                    pendingCells.values.maxOfOrNull { it.seq } ?: 0,
                    pendingBudget?.seq ?: 0,
                    pendingPlan?.seq ?: 0,
                ),
                maxOf(pendingLinkBoard?.seq ?: 0, pendingLinkPlan?.seq ?: 0, pendingLinkStep?.seq ?: 0),
                pendingUndercover?.seq ?: 0,
                maxOf(pendingSpotTaken?.seq ?: 0, pendingSpotResult?.seq ?: 0),
                maxOf(pendingIoPlayers?.seq ?: 0, pendingRings.values.maxOfOrNull { it.seq } ?: 0, pendingColour?.seq ?: 0),
            )
            val colour = pendingColour
            val players = server?.players.orEmpty().map {
                if (it.id == me) {
                    it.copy(letters = letters, online = seated, colour = if (colour != null) colour.colour?.toString() else it.colour)
                } else {
                    it
                }
            }.let { list ->
                val self = me
                if (self != null && list.none { it.id == self }) {
                    (list + PlayerState(self, letters, seated, lettersSeq, colour?.colour?.toString())).sortedBy { it.id }
                } else {
                    list
                }
            }
            Room(
                lobby = id,
                me = me,
                letters = letters,
                length = shownLength(),
                players = players,
                // A server from before held words sends none; its best word is the first.
                word = server?.let { it.word ?: it.words.firstOrNull() },
                words = server?.words.orEmpty(),
                total = server?.total ?: 0,
                current = server != null && mine != null && mine.ack >= newest && !adoptServerLetters,
                seated = seated,
                mode = server?.mode ?: GameMode.CLASSIC,
                host = server?.host ?: 0,
                saved = server?.saved.orEmpty(),
                solved = server?.solved ?: false,
                slots = if (game == Game.SEQUENCE) shownSlots() else emptyList(),
                counted = shownCount(),
                regions = if (game == Game.JIGSAW) shownRegions() else emptyList(),
                regionBy = if (game == Game.JIGSAW) shownRegionBy() else emptyList(),
                minesBoard = if (game == Game.MINES) shownMinesBoard() else null,
                minesRev = server?.minesRev ?: 0,
                budget = if (game == Game.MINES) shownBudget() else null,
                minesPlan = if (game == Game.MINES && minesCurrent()) {
                    server?.minesPlan?.takeIf { it.rev == server.minesRev }
                } else {
                    null
                },
                minesCurrent = minesCurrent(),
                linkBoard = if (game == Game.LINK) shownLinkBoard() else null,
                linkRev = server?.linkRev ?: 0,
                linkPlan = if (game == Game.LINK) shownLinkPlan() else null,
                linkStep = if (game == Game.LINK) shownLinkStep() else 0,
                linkCurrent = pendingLinkBoard == null,
                spotTaken = if (game == Game.SPOT) shownSpotTaken() else 0,
                spotResult = if (game == Game.SPOT) shownSpotResult() else null,
                spotPictures = if (game == Game.SPOT) shownSpotPictures() else 0,
                spotCurrent = pendingSpotTaken == null && pendingSpotResult == null,
                ioPlayers = if (game == Game.INSIDE_OUT) shownIoPlayers() else 0,
                ioRings = if (game == Game.INSIDE_OUT) shownRings() else emptyList(),
                undercover = if (game == Game.UNDERCOVER) shownUndercover() else null,
            )
        }
        val id = lobby
        val player = me
        val key = token
        pictureSeat = if (id != null && player != null && key != null) PictureSeat(id, player, key) else null
        _state.value = SpellState(
            link = link,
            lobbies = lobbies,
            joining = wanted != null || (lobby != null && me == null),
            room = room,
            notice = notice,
        )
    }

    private companion object {
        val JPEG = "image/jpeg".toMediaType()
        val WEBP = "image/webp".toMediaType()

        /** A picture fetch or send that takes longer than this has stalled. */
        const val PICTURE_TIMEOUT_SECONDS = 20L

        /** How long a picture is tried for before it is given up on. */
        const val UPLOAD_GIVE_UP_MILLIS = 120_000L
    }
}
