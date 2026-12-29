package com.puzzlesolver.app.spell

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import com.puzzlesolver.app.BuildConfig
import com.puzzlesolver.spell.Game
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.LinkPlan
import com.puzzlesolver.spell.UndercoverResult
import com.puzzlesolver.spell.MinesPlan
import com.puzzlesolver.spell.SpotResult
import com.puzzlesolver.spell.client.JumbleSession
import com.puzzlesolver.spell.client.JumbleState
import com.puzzlesolver.spell.client.ServerAddress
import com.puzzlesolver.spell.client.SessionStore
import com.puzzlesolver.spell.client.SpellSession
import com.puzzlesolver.spell.client.SpellState
import com.puzzlesolver.spell.client.spellHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Spellinator's and Jumble's hold on the network, for the activity: which server, the
 * [SpellSession] and [JumbleSession] talking to it, and the two things only Android can
 * tell them. The two rooms share the server, so setting it in either sets it for both.
 *
 * - **When the network changes.** Walking from the venue's Wi-Fi onto cellular kills the
 *   socket without closing it. Rather than wait for the session to notice the silence, the
 *   default-network callback tells it straight away and it reconnects on the new network.
 * - **Where to keep the seat.** The lobby, seat, token and letters go into private
 *   preferences on every change, so a phone that the system killed in the background
 *   takes its seat back when it is reopened. The token is a seat in a word game, not a
 *   credential worth more than app-private storage; `allowBackup` is off, so it never
 *   leaves the phone.
 *
 * Opened when the Spellinator screen is picked and closed when another mode is: closing
 * keeps the seat on the server for its grace period, so a quick look at another room and
 * back loses nothing. Jumble is opened and closed the same way, on its own
 * ([openJumble]); it has no seat to keep, only its letters, which stay on the phone.
 */
class SpellController(context: Context) {
    private val app = context.applicationContext
    private val prefs: SharedPreferences = app.getSharedPreferences("spellinator", Context.MODE_PRIVATE)
    private val http = spellHttpClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)

    private val _state = MutableStateFlow(SpellState())
    val state: StateFlow<SpellState> = _state.asStateFlow()

    private val _jumble = MutableStateFlow(JumbleState())
    val jumble: StateFlow<JumbleState> = _jumble.asStateFlow()

    /**
     * Sequence: the board room. Its own session on the same server, browsing Sequence's
     * lobbies, with its seat kept in preferences of its own so it never takes Spellinator's.
     */
    private val sequencePrefs: SharedPreferences = app.getSharedPreferences("sequence", Context.MODE_PRIVATE)
    private val _sequence = MutableStateFlow(SpellState())
    val sequence: StateFlow<SpellState> = _sequence.asStateFlow()

    /** Jigsaw: the floor room. Its own session and seat on the same server, as Sequence has. */
    private val jigsawPrefs: SharedPreferences = app.getSharedPreferences("jigsaw", Context.MODE_PRIVATE)
    private val _jigsaw = MutableStateFlow(SpellState())
    val jigsaw: StateFlow<SpellState> = _jigsaw.asStateFlow()

    /**
     * Mines: the wall of buttons, played as a lobby -- the host scans, everyone sees the plan.
     * Its own session and seat on the same server, as Jigsaw has.
     */
    private val minesPrefs: SharedPreferences = app.getSharedPreferences("mines", Context.MODE_PRIVATE)
    private val _mines = MutableStateFlow(SpellState())
    val mines: StateFlow<SpellState> = _mines.asStateFlow()

    /**
     * Link: the wall of lit panels, played as a lobby -- the host scans and plans, everyone
     * sees their own panels. Its own session and seat on the same server, as Mines has.
     */
    private val linkPrefs: SharedPreferences = app.getSharedPreferences("link", Context.MODE_PRIVATE)
    private val _link = MutableStateFlow(SpellState())
    val link: StateFlow<SpellState> = _link.asStateFlow()

    /**
     * Undercover: the wall of boards and one shape, played as a lobby -- the host scans, everyone
     * sees where the shape is hidden. Its own session and seat, as Link has.
     */
    private val undercoverPrefs: SharedPreferences = app.getSharedPreferences("undercover", Context.MODE_PRIVATE)
    private val _undercover = MutableStateFlow(SpellState())
    val undercover: StateFlow<SpellState> = _undercover.asStateFlow()

    /**
     * Spot: the screen of pictures, played as a lobby -- the host takes the photos and
     * compares them, everyone sees the answer. Its own session and seat, as Link has.
     */
    private val spotPrefs: SharedPreferences = app.getSharedPreferences("spot", Context.MODE_PRIVATE)
    private val _spot = MutableStateFlow(SpellState())
    val spot: StateFlow<SpellState> = _spot.asStateFlow()

    /**
     * Inside Out: the room's displays and their rings, played as a lobby -- anyone fills in
     * the rings, every phone plans who hits what. Its own session and seat, as Spot has.
     */
    private val insideOutPrefs: SharedPreferences = app.getSharedPreferences("insideout", Context.MODE_PRIVATE)
    private val _insideOut = MutableStateFlow(SpellState())
    val insideOut: StateFlow<SpellState> = _insideOut.asStateFlow()

    /** The server in use: the one set in the app, else the one built in, else none. */
    private val _server = MutableStateFlow(prefs.getString(KEY_SERVER, null) ?: builtIn())
    val server: StateFlow<String?> = _server.asStateFlow()

    /**
     * What a lobby hosted from this phone plays: classic, or one of the variants switched on at
     * the foot of the lobby list. Remembered, since a team that plays one tends to keep playing
     * it. A phone that had One and Done switched on before there was more than one variant
     * keeps it.
     */
    private val _variant = MutableStateFlow(
        prefs.getString(KEY_VARIANT, null)?.let { name -> GameMode.entries.firstOrNull { it.name == name } }
            ?: if (prefs.getBoolean(KEY_ONE_AND_DONE, false)) GameMode.ONE_AND_DONE else GameMode.CLASSIC,
    )
    val variant: StateFlow<GameMode> = _variant.asStateFlow()

    fun setVariant(mode: GameMode) {
        _variant.value = mode
        prefs.edit().putString(KEY_VARIANT, mode.name).remove(KEY_ONE_AND_DONE).apply()
    }

    private var session: SpellSession? = null
    private var mirror: Job? = null
    private var open = false

    private var jumbleSession: JumbleSession? = null
    private var jumbleMirror: Job? = null
    private var jumbleOpen = false

    private var sequenceSession: SpellSession? = null
    private var sequenceMirror: Job? = null
    private var sequenceOpen = false

    private var jigsawSession: SpellSession? = null
    private var jigsawMirror: Job? = null
    private var jigsawOpen = false

    private var minesSession: SpellSession? = null
    private var minesMirror: Job? = null
    private var minesOpen = false

    private var linkSession: SpellSession? = null
    private var linkMirror: Job? = null
    private var linkOpen = false

    private var undercoverSession: SpellSession? = null
    private var undercoverMirror: Job? = null
    private var undercoverOpen = false

    private var spotSession: SpellSession? = null
    private var spotMirror: Job? = null
    private var spotOpen = false

    private var insideOutSession: SpellSession? = null
    private var insideOutMirror: Job? = null
    private var insideOutOpen = false

    /** The network is watched while any of the rooms is open. */
    private val anyOpen: Boolean
        get() = open || jumbleOpen || sequenceOpen || jigsawOpen || minesOpen || linkOpen || spotOpen ||
            insideOutOpen || undercoverOpen

    fun open() {
        if (open) return
        open = true
        sessionFor(_server.value)?.start()
        watchNetwork(true)
    }

    fun close() {
        if (!open) return
        open = false
        session?.stop()
        watchNetwork(anyOpen)
    }

    fun openJumble() {
        if (jumbleOpen) return
        jumbleOpen = true
        jumbleFor(_server.value)?.start()
        watchNetwork(true)
    }

    fun closeJumble() {
        if (!jumbleOpen) return
        jumbleOpen = false
        jumbleSession?.stop()
        watchNetwork(anyOpen)
    }

    fun openSequence() {
        if (sequenceOpen) return
        sequenceOpen = true
        sequenceFor(_server.value)?.start()
        watchNetwork(true)
    }

    fun closeSequence() {
        if (!sequenceOpen) return
        sequenceOpen = false
        sequenceSession?.stop()
        watchNetwork(anyOpen)
    }

    fun openJigsaw() {
        if (jigsawOpen) return
        jigsawOpen = true
        jigsawFor(_server.value)?.start()
        watchNetwork(true)
    }

    fun closeJigsaw() {
        if (!jigsawOpen) return
        jigsawOpen = false
        jigsawSession?.stop()
        watchNetwork(anyOpen)
    }

    fun openMines() {
        if (minesOpen) return
        minesOpen = true
        minesFor(_server.value)?.start()
        watchNetwork(true)
    }

    fun closeMines() {
        if (!minesOpen) return
        minesOpen = false
        minesSession?.stop()
        watchNetwork(anyOpen)
    }

    fun openLink() {
        if (linkOpen) return
        linkOpen = true
        linkFor(_server.value)?.start()
        watchNetwork(true)
    }

    fun closeLink() {
        if (!linkOpen) return
        linkOpen = false
        linkSession?.stop()
        watchNetwork(anyOpen)
    }

    fun openUndercover() {
        if (undercoverOpen) return
        undercoverOpen = true
        undercoverFor(_server.value)?.start()
        watchNetwork(true)
    }

    fun closeUndercover() {
        if (!undercoverOpen) return
        undercoverOpen = false
        undercoverSession?.stop()
        watchNetwork(anyOpen)
    }

    fun openSpot() {
        if (spotOpen) return
        spotOpen = true
        spotFor(_server.value)?.start()
        watchNetwork(true)
    }

    fun closeSpot() {
        if (!spotOpen) return
        spotOpen = false
        spotSession?.stop()
        watchNetwork(anyOpen)
    }

    fun openInsideOut() {
        if (insideOutOpen) return
        insideOutOpen = true
        insideOutFor(_server.value)?.start()
        watchNetwork(true)
    }

    fun closeInsideOut() {
        if (!insideOutOpen) return
        insideOutOpen = false
        insideOutSession?.stop()
        watchNetwork(anyOpen)
    }

    fun release() {
        close()
        closeJumble()
        closeSequence()
        closeJigsaw()
        closeMines()
        closeLink()
        closeUndercover()
        closeSpot()
        closeInsideOut()
        session?.close()
        jumbleSession?.close()
        sequenceSession?.close()
        jigsawSession?.close()
        minesSession?.close()
        linkSession?.close()
        undercoverSession?.close()
        spotSession?.close()
        insideOutSession?.close()
        scope.cancel()
    }

    /**
     * Sets the server from what was typed; returns what is wrong with it, or null. Nothing
     * typed goes back to the server built into the app, so a phone that was pointed
     * somewhere else for testing picks up the real one again.
     */
    fun setServer(input: String): String? {
        val base = if (input.isBlank()) {
            prefs.edit().remove(KEY_SERVER).apply()
            builtIn()
        } else {
            val parsed = ServerAddress.parse(input, allowCleartext = BuildConfig.DEBUG)
                ?: return if (input.trim().startsWith("ws://") || input.trim().startsWith("http://")) {
                    "Use a secure (wss://) address"
                } else {
                    "That is not a server address"
                }
            prefs.edit().putString(KEY_SERVER, parsed).apply()
            parsed
        }
        if (base != _server.value) {
            _server.value = base
            session?.close()
            session = null
            mirror?.cancel()
            _state.value = SpellState()
            val next = sessionFor(base)
            if (open) next?.start()
            jumbleSession?.close()
            jumbleSession = null
            jumbleMirror?.cancel()
            _jumble.value = JumbleState()
            val nextJumble = jumbleFor(base)
            if (jumbleOpen) nextJumble?.start()
            sequenceSession?.close()
            sequenceSession = null
            sequenceMirror?.cancel()
            _sequence.value = SpellState()
            val nextSequence = sequenceFor(base)
            if (sequenceOpen) nextSequence?.start()
            jigsawSession?.close()
            jigsawSession = null
            jigsawMirror?.cancel()
            _jigsaw.value = SpellState()
            val nextJigsaw = jigsawFor(base)
            if (jigsawOpen) nextJigsaw?.start()
            minesSession?.close()
            minesSession = null
            minesMirror?.cancel()
            _mines.value = SpellState()
            val nextMines = minesFor(base)
            if (minesOpen) nextMines?.start()
            linkSession?.close()
            linkSession = null
            linkMirror?.cancel()
            _link.value = SpellState()
            val nextLink = linkFor(base)
            if (linkOpen) nextLink?.start()
            undercoverSession?.close()
            undercoverSession = null
            undercoverMirror?.cancel()
            _undercover.value = SpellState()
            val nextUndercover = undercoverFor(base)
            if (undercoverOpen) nextUndercover?.start()
            spotSession?.close()
            spotSession = null
            spotMirror?.cancel()
            _spot.value = SpellState()
            val nextSpot = spotFor(base)
            if (spotOpen) nextSpot?.start()
            insideOutSession?.close()
            insideOutSession = null
            insideOutMirror?.cancel()
            _insideOut.value = SpellState()
            val nextInsideOut = insideOutFor(base)
            if (insideOutOpen) nextInsideOut?.start()
        }
        return null
    }

    fun host() = session?.host(_variant.value)
    fun join(lobby: String) = session?.join(lobby)
    fun leave() = session?.leave()
    fun type(letter: Char) = session?.type(letter)
    fun backspace() = session?.backspace()
    fun clear() = session?.clear()
    fun setLength(length: Int) = session?.setLength(length)
    fun dismissNotice(id: Long) = session?.dismissNotice(id)
    fun solve() = session?.solve()
    fun saveWord() = session?.saveWord()
    fun undoSaved() = session?.undoSaved()
    fun newRound() = session?.newRound()

    fun hostSequence() = sequenceSession?.host(GameMode.SEQUENCE)
    fun joinSequence(lobby: String) = sequenceSession?.join(lobby)
    fun leaveSequence() = sequenceSession?.leave()
    fun setSlot(slot: Int, value: Int?) = sequenceSession?.setSlot(slot, value)
    fun count() = sequenceSession?.count()
    fun countBack() = sequenceSession?.countBack()
    fun resetBoard() = sequenceSession?.resetBoard()
    fun dismissSequenceNotice(id: Long) = sequenceSession?.dismissNotice(id)

    fun hostJigsaw() = jigsawSession?.host(GameMode.JIGSAW)
    fun joinJigsaw(lobby: String) = jigsawSession?.join(lobby)
    fun leaveJigsaw() = jigsawSession?.leave()
    fun setRegion(region: Int, cells: String?) = jigsawSession?.setRegion(region, cells)
    fun resetJigsaw() = jigsawSession?.resetBoard()
    fun dismissJigsawNotice(id: Long) = jigsawSession?.dismissNotice(id)

    fun hostMines() = minesSession?.host(GameMode.MINES)
    fun joinMines(lobby: String) = minesSession?.join(lobby)
    fun leaveMines() = minesSession?.leave()
    fun setMinesBoard(board: String?) = minesSession?.setMinesBoard(board)
    fun setMinesCell(col: Int, row: Int, kind: Char) = minesSession?.setMinesCell(col, row, kind)
    fun setBudget(budget: Int?) = minesSession?.setBudget(budget)
    fun setMinesPlan(plan: MinesPlan?) = minesSession?.setMinesPlan(plan)
    fun dismissMinesNotice(id: Long) = minesSession?.dismissNotice(id)

    fun hostLink() = linkSession?.host(GameMode.LINK)
    fun joinLink(lobby: String) = linkSession?.join(lobby)
    fun leaveLink() = linkSession?.leave()
    fun setLinkBoard(board: String?) = linkSession?.setLinkBoard(board)
    fun setLinkPlan(plan: LinkPlan?) = linkSession?.setLinkPlan(plan)
    fun setLinkStep(step: Int) = linkSession?.setLinkStep(step)
    fun dismissLinkNotice(id: Long) = linkSession?.dismissNotice(id)

    fun hostUndercover() = undercoverSession?.host(GameMode.UNDERCOVER)
    fun joinUndercover(lobby: String) = undercoverSession?.join(lobby)
    fun leaveUndercover() = undercoverSession?.leave()
    fun setUndercover(result: UndercoverResult?) = undercoverSession?.setUndercover(result)
    fun dismissUndercoverNotice(id: Long) = undercoverSession?.dismissNotice(id)

    fun hostSpot() = spotSession?.host(GameMode.SPOT)
    fun joinSpot(lobby: String) = spotSession?.join(lobby)
    fun leaveSpot() = spotSession?.leave()
    fun setSpotTaken(taken: Int) = spotSession?.setSpotTaken(taken)
    fun setSpotResult(result: SpotResult?) = spotSession?.setSpotResult(result)
    fun putSpotPicture(round: String, photo: Int, jpeg: ByteArray) = spotSession?.putSpotPicture(round, photo, jpeg)
    suspend fun spotPicture(round: String, photo: Int): ByteArray? = spotSession?.spotPicture(round, photo)
    fun dismissSpotNotice(id: Long) = spotSession?.dismissNotice(id)

    fun hostInsideOut() = insideOutSession?.host(GameMode.INSIDE_OUT)
    fun joinInsideOut(lobby: String) = insideOutSession?.join(lobby)
    fun leaveInsideOut() = insideOutSession?.leave()
    fun setInsideOutPlayers(players: Int) = insideOutSession?.setInsideOutPlayers(players)
    fun setInsideOutRings(display: Int, rings: String) = insideOutSession?.setRings(display, rings)
    fun setInsideOutColour(colour: Char?) = insideOutSession?.setColour(colour)
    fun resetInsideOut() = insideOutSession?.resetBoard()
    fun dismissInsideOutNotice(id: Long) = insideOutSession?.dismissNotice(id)

    fun typeJumble(letter: Char) = jumbleSession?.type(letter)
    fun backspaceJumble() = jumbleSession?.backspace()
    fun clearJumble() = jumbleSession?.clear()

    private fun builtIn(): String? = ServerAddress.parse(BuildConfig.SPELL_SERVER, BuildConfig.DEBUG)

    private fun sessionFor(base: String?): SpellSession? {
        if (base == null) return null
        session?.let { if (it.server == base) return it }
        val created = SpellSession(base, http, PrefsStore(prefs), log = { Log.i(TAG, it) })
        session = created
        mirror?.cancel()
        mirror = scope.launch { created.state.collect { _state.value = it } }
        return created
    }

    private fun sequenceFor(base: String?): SpellSession? {
        if (base == null) return null
        sequenceSession?.let { if (it.server == base) return it }
        val created = SpellSession(
            base,
            http,
            PrefsStore(sequencePrefs),
            log = { Log.i(SEQUENCE_TAG, it) },
            game = Game.SEQUENCE,
        )
        sequenceSession = created
        sequenceMirror?.cancel()
        sequenceMirror = scope.launch { created.state.collect { _sequence.value = it } }
        return created
    }

    private fun jigsawFor(base: String?): SpellSession? {
        if (base == null) return null
        jigsawSession?.let { if (it.server == base) return it }
        val created = SpellSession(
            base,
            http,
            PrefsStore(jigsawPrefs),
            log = { Log.i(JIGSAW_TAG, it) },
            game = Game.JIGSAW,
        )
        jigsawSession = created
        jigsawMirror?.cancel()
        jigsawMirror = scope.launch { created.state.collect { _jigsaw.value = it } }
        return created
    }

    private fun minesFor(base: String?): SpellSession? {
        if (base == null) return null
        minesSession?.let { if (it.server == base) return it }
        val created = SpellSession(
            base,
            http,
            PrefsStore(minesPrefs),
            log = { Log.i(MINES_TAG, it) },
            game = Game.MINES,
        )
        minesSession = created
        minesMirror?.cancel()
        minesMirror = scope.launch { created.state.collect { _mines.value = it } }
        return created
    }

    private fun linkFor(base: String?): SpellSession? {
        if (base == null) return null
        linkSession?.let { if (it.server == base) return it }
        val created = SpellSession(
            base,
            http,
            PrefsStore(linkPrefs),
            log = { Log.i(LINK_TAG, it) },
            game = Game.LINK,
        )
        linkSession = created
        linkMirror?.cancel()
        linkMirror = scope.launch { created.state.collect { _link.value = it } }
        return created
    }

    private fun undercoverFor(base: String?): SpellSession? {
        if (base == null) return null
        undercoverSession?.let { if (it.server == base) return it }
        val created = SpellSession(
            base,
            http,
            PrefsStore(undercoverPrefs),
            log = { Log.i(UNDERCOVER_TAG, it) },
            game = Game.UNDERCOVER,
        )
        undercoverSession = created
        undercoverMirror?.cancel()
        undercoverMirror = scope.launch { created.state.collect { _undercover.value = it } }
        return created
    }

    private fun spotFor(base: String?): SpellSession? {
        if (base == null) return null
        spotSession?.let { if (it.server == base) return it }
        val created = SpellSession(
            base,
            http,
            PrefsStore(spotPrefs),
            log = { Log.i(SPOT_TAG, it) },
            game = Game.SPOT,
        )
        spotSession = created
        spotMirror?.cancel()
        spotMirror = scope.launch { created.state.collect { _spot.value = it } }
        return created
    }

    private fun insideOutFor(base: String?): SpellSession? {
        if (base == null) return null
        insideOutSession?.let { if (it.server == base) return it }
        val created = SpellSession(
            base,
            http,
            PrefsStore(insideOutPrefs),
            log = { Log.i(INSIDE_OUT_TAG, it) },
            game = Game.INSIDE_OUT,
        )
        insideOutSession = created
        insideOutMirror?.cancel()
        insideOutMirror = scope.launch { created.state.collect { _insideOut.value = it } }
        return created
    }

    private fun jumbleFor(base: String?): JumbleSession? {
        if (base == null) return null
        jumbleSession?.let { if (it.server == base) return it }
        val created = JumbleSession(base, http, log = { Log.i(TAG, it) })
        jumbleSession = created
        jumbleMirror?.cancel()
        jumbleMirror = scope.launch { created.state.collect { _jumble.value = it } }
        return created
    }

    // --- The network ------------------------------------------------------

    /** Touched only from the callback, which Android calls on one thread. */
    private var current: Network? = null
    private var hadNone = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val previous = current
            current = network
            // The first call just reports the network already in use; only a change, or
            // coming back from none, is news.
            if ((previous != null && previous != network) || hadNone) {
                hadNone = false
                session?.reconnectNow()
                jumbleSession?.reconnectNow()
                sequenceSession?.reconnectNow()
                jigsawSession?.reconnectNow()
                minesSession?.reconnectNow()
                linkSession?.reconnectNow()
                undercoverSession?.reconnectNow()
                spotSession?.reconnectNow()
                insideOutSession?.reconnectNow()
            }
        }

        override fun onLost(network: Network) {
            if (network != current) return
            current = null
            hadNone = true
            session?.networkLost()
            jumbleSession?.networkLost()
            sequenceSession?.networkLost()
            jigsawSession?.networkLost()
            minesSession?.networkLost()
            linkSession?.networkLost()
            undercoverSession?.networkLost()
            spotSession?.networkLost()
            insideOutSession?.networkLost()
        }
    }

    private var watching = false

    private fun watchNetwork(on: Boolean) {
        if (on == watching || connectivity == null) return
        try {
            if (on) {
                current = null
                hadNone = false
                connectivity.registerDefaultNetworkCallback(callback)
            } else {
                connectivity.unregisterNetworkCallback(callback)
            }
            watching = on
        } catch (e: RuntimeException) {
            // Only a nicety: without it a dead link is still found by its silence.
            Log.w(TAG, "network callback unavailable: ${e.message}")
        }
    }

    private class PrefsStore(private val prefs: SharedPreferences) : SessionStore {
        override fun load(): SessionStore.Saved? {
            val server = prefs.getString(KEY_SEAT_SERVER, null) ?: return null
            return SessionStore.Saved(
                server = server,
                lobby = prefs.getString(KEY_LOBBY, null) ?: return null,
                player = prefs.getInt(KEY_PLAYER, 0).takeIf { it > 0 } ?: return null,
                token = prefs.getString(KEY_TOKEN, null) ?: return null,
                letters = prefs.getString(KEY_LETTERS, "") ?: "",
                lettersSeq = prefs.getLong(KEY_LETTERS_SEQ, 0),
                seq = prefs.getLong(KEY_SEQ, 0),
            )
        }

        override fun save(saved: SessionStore.Saved) {
            prefs.edit()
                .putString(KEY_SEAT_SERVER, saved.server)
                .putString(KEY_LOBBY, saved.lobby)
                .putInt(KEY_PLAYER, saved.player)
                .putString(KEY_TOKEN, saved.token)
                .putString(KEY_LETTERS, saved.letters)
                .putLong(KEY_LETTERS_SEQ, saved.lettersSeq)
                .putLong(KEY_SEQ, saved.seq)
                .apply()
        }

        override fun clear() {
            prefs.edit()
                .remove(KEY_SEAT_SERVER).remove(KEY_LOBBY).remove(KEY_PLAYER).remove(KEY_TOKEN)
                .remove(KEY_LETTERS).remove(KEY_LETTERS_SEQ).remove(KEY_SEQ)
                .apply()
        }
    }

    private companion object {
        const val TAG = "Spellinator"
        const val SEQUENCE_TAG = "Sequence"
        const val JIGSAW_TAG = "Jigsaw"
        const val MINES_TAG = "MinesLobby"
        const val LINK_TAG = "LinkLobby"
        const val UNDERCOVER_TAG = "UndercoverLobby"
        const val SPOT_TAG = "SpotLobby"
        const val INSIDE_OUT_TAG = "InsideOutLobby"
        const val KEY_SERVER = "server"
        const val KEY_VARIANT = "mode.variant"
        /** Before Tic-Tac-Toe, when One and Done was the only variant; read once and dropped. */
        const val KEY_ONE_AND_DONE = "mode.oneAndDone"
        const val KEY_SEAT_SERVER = "seat.server"
        const val KEY_LOBBY = "seat.lobby"
        const val KEY_PLAYER = "seat.player"
        const val KEY_TOKEN = "seat.token"
        const val KEY_LETTERS = "seat.letters"
        const val KEY_LETTERS_SEQ = "seat.lettersSeq"
        const val KEY_SEQ = "seat.seq"
    }
}
