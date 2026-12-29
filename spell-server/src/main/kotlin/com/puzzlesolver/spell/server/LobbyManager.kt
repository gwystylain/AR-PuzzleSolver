package com.puzzlesolver.spell.server

import com.puzzlesolver.spell.ClientMessage
import com.puzzlesolver.spell.ErrorCode
import com.puzzlesolver.spell.Game
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.InsideOutBoard
import com.puzzlesolver.spell.JigsawBoard
import com.puzzlesolver.spell.LetterMask
import com.puzzlesolver.spell.Lexicon
import com.puzzlesolver.spell.LobbyCode
import com.puzzlesolver.spell.LobbySummary
import com.puzzlesolver.spell.Matches
import com.puzzlesolver.spell.MinesBoard
import com.puzzlesolver.spell.LinkPlan
import com.puzzlesolver.spell.MinesPlan
import com.puzzlesolver.spell.OneAndDone
import com.puzzlesolver.spell.PlayerState
import com.puzzlesolver.spell.Protocol
import com.puzzlesolver.spell.Rules
import com.puzzlesolver.spell.SequenceBoard
import com.puzzlesolver.spell.ServerMessage
import com.puzzlesolver.spell.SpotBoard
import com.puzzlesolver.spell.SpotResult
import com.puzzlesolver.spell.TicTacToe
import com.puzzlesolver.spell.Token
import com.puzzlesolver.spell.UndercoverResult
import org.slf4j.LoggerFactory
import java.security.SecureRandom
import java.util.Base64
import java.util.TreeMap

/** One open connection, as the lobbies see it. Sending never blocks. */
interface Peer {
    fun send(text: String)
    fun close(code: Short, reason: String)
}

/**
 * Every lobby on the server, and who is sitting where.
 *
 * Nothing here knows about sockets: a connection is a [Peer], and the clock is passed in, so
 * the whole of it -- seats, reconnects, the grace period -- is tested without a network.
 *
 * One lock around all of it. At most a few hundred connections each sending a few messages a
 * second, and the most expensive thing done under the lock is a word lookup of well under a
 * millisecond, so finer locking would buy nothing and cost the certainty that two players
 * changing the same lobby at once cannot interleave. Sends inside the lock only queue.
 *
 * State lives only in memory. A restart closes every lobby; the phones notice, say so,
 * and go back to the list. That includes a Spot lobby's pictures, which come over HTTP
 * ([putPicture], [picture]) rather than the socket, and are held to
 * [ServerConfig.maxPictureBytes] across every lobby.
 */
class LobbyManager(
    private val lexicon: Lexicon,
    private val config: ServerConfig,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    private class Player(val slot: Int, val token: String) {
        var letters = ""
        var lastSeq = 0L
        var peer: Peer? = null
        /** Inside Out: the colour they play; null until they say. */
        var colour: Char? = null
        /** When [peer] went away; meaningless while connected. */
        var droppedAt = 0L
        /** What everyone else was last told; lags a drop by [ServerConfig.offlineAfterMillis]. */
        var shownOnline = true
    }

    private class Lobby(val id: String, val mode: GameMode) {
        var length = Rules.DEFAULT_LENGTH
        var rev = 0L
        val players = TreeMap<Int, Player>()

        /**
         * Who opened it, or after they have gone for good the lowest-numbered player left.
         * A host whose connection has only dropped keeps it while their seat is held.
         */
        var host = 1

        /** One and Done 2.0: the round's saved words, whose letters are out of play. */
        var saved: List<String> = emptyList()

        /** Sequence: the board, row by row; anyone seated sets any slot. */
        val slots = arrayOfNulls<Int>(SequenceBoard.SLOTS)

        /** Sequence: where the host's count stands; null before it starts. */
        var counted: Int? = null

        /** Jigsaw: the three grids read from photos, null until read; anyone seated sets any. */
        val regions = arrayOfNulls<String>(JigsawBoard.REGIONS)

        /** Jigsaw: who set each region last. */
        val regionBy = arrayOfNulls<Int>(JigsawBoard.REGIONS)

        /** Mines: the wall as scanned and corrected; null before a scan. */
        var minesBoard: String? = null

        /** Mines: counts changes to the board and the budget, so a plan says which it answers. */
        var minesRev = 0L

        /** Mines: the round's mines; null until set. */
        var budget: Int? = null

        /** Mines: the host's plan for [minesRev]; null until one comes. */
        var minesPlan: MinesPlan? = null

        /** Mines: the board or the budget has changed, so whatever was planned is out of date. */
        fun minesChanged() {
            minesRev++
            minesPlan = null
        }

        /** Link: the wall as scanned and corrected; null before a scan. */
        var linkBoard: String? = null

        /** Link: counts changes of board, so a plan says which it is for. */
        var linkRev = 0L

        /** Link: the host's plan for [linkRev]; null until one comes. */
        var linkPlan: LinkPlan? = null

        /** Link: the turn being pressed now. */
        var linkStep = 0

        /** Undercover: the wall and where its shape is hidden; null before a scan. */
        var undercover: UndercoverResult? = null

        /** Spot: how many photos of the round the host has kept. */
        var spotTaken = 0

        /** Spot: the round's answer; null until the host has compared the photos. */
        var spotResult: SpotResult? = null

        /**
         * Spot: the pictures put for each round named -- each photo's crop, then the
         * background. At most two rounds: the answer's, and one whose pictures are coming in
         * ahead of its answer.
         */
        val pictures = LinkedHashMap<String, Array<ByteArray?>>()

        /** Inside Out: how many play, so which colours are in play. */
        var ioPlayers = InsideOutBoard.DEFAULT_PLAYERS

        /** Inside Out: every display's bands, inner first; anyone seated sets any. */
        val ioRings = Array(InsideOutBoard.DISPLAYS) { InsideOutBoard.EMPTY }

        val pictureBytes: Long get() = pictures.values.sumOf { set -> set.sumOf { it?.size?.toLong() ?: 0L } }

        /** Bit `n` for each of the answer's pictures there is, the background's included. */
        val pictureMask: Int
            get() {
                val set = spotResult?.let { pictures[it.round] } ?: return 0
                var mask = 0
                for (i in set.indices) if (set[i] != null) mask = mask or (1 shl i)
                return mask
            }

        /** Lets go of every round's pictures but the answer's and [also]'s. */
        fun keepPictures(also: String? = null) {
            val answer = spotResult?.round
            pictures.keys.retainAll { it == answer || it == also }
        }
        val done: Boolean get() = mode == GameMode.ONE_AND_DONE && saved.size >= Rules.ONE_AND_DONE_WORDS

        /** Called whenever a seat is given up, so the lobby is never left without a host. */
        fun seatGone(slot: Int) {
            if (slot == host && players.isNotEmpty()) host = players.firstKey()
        }

        // The last lookup, kept because many changes -- a repeated letter, a reconnect --
        // do not change what it would return. Keyed by each player's letters as well as
        // everyone's, since who has which letters decides the order.
        var wordsKey: List<Int> = emptyList()
        var words = Matches.NONE

        /**
         * The word on everyone's screen: the first one found, held while more letters come
         * in, so a better word turning up does not snatch away one the team may already be
         * spelling. Let go when a player clears their letters, when the length changes, or
         * when nobody has any letters left; the next word found is then held in its place.
         * One and Done 2.0 finds a word only when the host submits; see [solved].
         */
        var held: String? = null

        /** One and Done 2.0: the host has submitted the letters now in, and [held] is the answer. */
        var solved = false

        /** Lets the held word go; in One and Done 2.0, back to waiting for the host to submit. */
        fun letGo() {
            held = null
            solved = false
            if (mode == GameMode.ONE_AND_DONE) words = Matches.NONE
        }

        fun freeSlot(): Int? = (1..Rules.MAX_PLAYERS).firstOrNull { it !in players }
    }

    private class Seat(val lobby: Lobby, val player: Player)

    private val lock = Any()
    /** Insertion-ordered, so the list can be shown newest first. */
    private val lobbies = LinkedHashMap<String, Lobby>()
    private val seats = HashMap<Peer, Seat>()
    /** Everyone browsing, and whose lobbies they are looking for. */
    private val browsers = LinkedHashMap<Peer, Game>()
    private val lastLobbyList = HashMap<Game, String>()

    val lobbyCount: Int get() = synchronized(lock) { lobbies.size }

    fun onMessage(peer: Peer, message: ClientMessage) {
        if (message is ClientMessage.Ping) {
            peer.send(Protocol.encode(ServerMessage.Pong(message.at)))
            return
        }
        if (message is ClientMessage.Jumble) {
            // Jumble is played alone: no lobby, nothing kept, and the word list never changes,
            // so the answer needs no lock and goes to the asker only, seated or not.
            val found = lexicon.anagrams(message.letters)
            peer.send(Protocol.encode(ServerMessage.Jumbled(message.letters, found.words, found.total)))
            return
        }
        synchronized(lock) {
            when (message) {
                is ClientMessage.Browse -> browse(peer, message.game)
                is ClientMessage.Host -> host(peer, message.mode)
                is ClientMessage.Join -> join(peer, message.lobby)
                is ClientMessage.Resume -> resume(peer, message)
                ClientMessage.Leave -> leave(peer)
                is ClientMessage.SetLetters -> change(peer, message.seq) { lobby, player ->
                    // Clearing -- Clear all, or the last letter backspaced away -- lets the
                    // held word go. And a submit that found nothing has nothing to hold on
                    // to: a new letter takes it back to waiting for the next one.
                    val clearing = player.letters.isNotEmpty() && message.letters.isEmpty()
                    if (clearing || lobby.held == null) lobby.letGo()
                    player.letters = message.letters
                }
                is ClientMessage.SetLength -> change(peer, message.seq) { lobby, _ ->
                    if (message.length != lobby.length) lobby.letGo()
                    lobby.length = message.length
                }
                is ClientMessage.SetSaved -> save(peer, message)
                ClientMessage.Solve -> solve(peer)
                is ClientMessage.SetSlot -> setSlot(peer, message)
                is ClientMessage.SetCount -> if (boardHost(peer, "counts", GameMode.SEQUENCE)) {
                    change(peer, message.seq) { lobby, _ -> lobby.counted = message.at }
                }
                is ClientMessage.ResetBoard -> if (boardHost(peer, "resets", GameMode.SEQUENCE, GameMode.JIGSAW, GameMode.INSIDE_OUT)) {
                    change(peer, message.seq) { lobby, _ ->
                        lobby.slots.fill(null)
                        lobby.counted = null
                        lobby.regions.fill(null)
                        lobby.regionBy.fill(null)
                        lobby.ioRings.fill(InsideOutBoard.EMPTY)
                        log.info("lobby {}: board reset", lobby.id)
                    }
                }
                is ClientMessage.SetRegion -> setRegion(peer, message)
                is ClientMessage.SetMinesBoard -> if (boardHost(peer, "sends the scan", GameMode.MINES)) {
                    change(peer, message.seq) { lobby, _ ->
                        lobby.minesBoard = message.board
                        // No board is a new round: its mines are the next round's to set.
                        if (message.board == null) lobby.budget = null
                        lobby.minesChanged()
                        log.info("lobby {}: {}", lobby.id, if (message.board == null) "new round" else "board scanned")
                    }
                }
                is ClientMessage.SetMinesCell -> setMinesCell(peer, message)
                is ClientMessage.SetBudget -> setBudget(peer, message)
                is ClientMessage.SetMinesPlan -> if (boardHost(peer, "plans", GameMode.MINES)) {
                    change(peer, message.seq) { lobby, _ ->
                        val plan = message.plan
                        // Planned for a board or budget since changed: nobody should see it.
                        // And the first plan for the board and budget as they stand is the
                        // one: the team may be pressing it already, so a second never
                        // replaces it. (A change of board or budget clears it.)
                        if (plan == null || (plan.rev == lobby.minesRev && lobby.minesPlan == null)) lobby.minesPlan = plan
                    }
                }
                is ClientMessage.SetLinkBoard -> if (boardHost(peer, "sends the scan", GameMode.LINK)) {
                    change(peer, message.seq) { lobby, _ ->
                        if (message.board == lobby.linkBoard) return@change
                        lobby.linkBoard = message.board
                        lobby.linkRev++
                        lobby.linkPlan = null
                        lobby.linkStep = 0
                        log.info("lobby {}: {}", lobby.id, if (message.board == null) "new round" else "board scanned")
                    }
                }
                is ClientMessage.SetLinkPlan -> if (boardHost(peer, "plans", GameMode.LINK)) {
                    change(peer, message.seq) { lobby, _ ->
                        val plan = message.plan
                        // Planned for a board since changed: nobody should see it. A newer plan
                        // for the board as it stands replaces the last -- the host plans again
                        // when someone joins or leaves before the first press -- and a plan
                        // that changes who presses what starts from the first pair.
                        if (plan != null && plan.rev != lobby.linkRev) return@change
                        if (plan?.turns != lobby.linkPlan?.turns || plan?.players != lobby.linkPlan?.players) lobby.linkStep = 0
                        lobby.linkPlan = plan
                    }
                }
                is ClientMessage.SetLinkStep -> if (boardHost(peer, "steps", GameMode.LINK)) {
                    change(peer, message.seq) { lobby, _ ->
                        val turns = lobby.linkPlan?.turns?.size ?: 0
                        lobby.linkStep = message.step.coerceIn(0, turns)
                    }
                }
                is ClientMessage.SetUndercover -> if (boardHost(peer, "sends the scan", GameMode.UNDERCOVER)) {
                    change(peer, message.seq) { lobby, _ ->
                        lobby.undercover = message.result
                        log.info("lobby {}: {}", lobby.id, if (message.result == null) "new round" else "wall scanned")
                    }
                }
                is ClientMessage.SetSpotTaken -> if (boardHost(peer, "takes the photos", GameMode.SPOT)) {
                    change(peer, message.seq) { lobby, _ -> lobby.spotTaken = message.taken }
                }
                is ClientMessage.SetSpotResult -> if (boardHost(peer, "compares the photos", GameMode.SPOT)) {
                    change(peer, message.seq) { lobby, _ ->
                        val result = message.result
                        lobby.spotResult = result
                        if (result == null) {
                            // A new round: nothing taken, and nothing of the last to fetch.
                            lobby.spotTaken = 0
                            lobby.pictures.clear()
                            log.info("lobby {}: new round", lobby.id)
                        } else {
                            lobby.spotTaken = result.photos.size
                            lobby.keepPictures()
                            log.info("lobby {}: round {} compared", lobby.id, result.round)
                        }
                    }
                }
                is ClientMessage.SetInsideOutPlayers -> if (boardHost(peer, "says how many play", GameMode.INSIDE_OUT)) {
                    change(peer, message.seq) { lobby, _ ->
                        lobby.ioPlayers = message.players
                        // A colour taken out of play takes its bands and its player with it.
                        val pool = InsideOutBoard.pool(message.players)
                        for (d in lobby.ioRings.indices) lobby.ioRings[d] = InsideOutBoard.within(lobby.ioRings[d], pool)
                        for (player in lobby.players.values) if (player.colour?.let { it !in pool } == true) player.colour = null
                    }
                }
                is ClientMessage.SetRings -> setRings(peer, message)
                is ClientMessage.SetColour -> setColour(peer, message)
                is ClientMessage.Ping, is ClientMessage.Jumble -> Unit
            }
        }
    }

    /** What became of a picture asked for or put; see [putPicture] and [picture]. */
    enum class Access {
        OK,

        /** No such lobby, or not a Spot lobby: there is nothing there to put a picture in. */
        NO_LOBBY,

        /** The seat named is not in the lobby, or the token is not its. */
        NOT_SEATED,

        /** Seated, but only the host puts pictures. */
        NOT_HOST,

        /** The server holds as many pictures as it is allowed already. */
        FULL,

        /** Seated, but that picture has not come. */
        NONE,
    }

    /**
     * Spot: whether [player], holding [token], may put pictures in [lobbyId] -- asked before
     * a picture is read off the network, so a stranger's upload is turned away unread.
     */
    fun mayPutPicture(lobbyId: String, player: Int, token: String): Access = synchronized(lock) {
        val lobby = lobbies[lobbyId]?.takeIf { it.mode == GameMode.SPOT } ?: return Access.NO_LOBBY
        val seated = lobby.players[player]
        if (seated == null || !Token.matches(seated.token, token)) return Access.NOT_SEATED
        if (player != lobby.host) return Access.NOT_HOST
        return Access.OK
    }

    /**
     * Spot: the host's picture [photo] of [round] -- a photo's crop, or the background.
     * Replaces one put before; tells the lobby when it belongs to the answer on everyone's
     * screen, so their phones fetch it.
     */
    fun putPicture(lobbyId: String, player: Int, token: String, round: String, photo: Int, image: ByteArray): Access =
        synchronized(lock) {
            mayPutPicture(lobbyId, player, token).let { if (it != Access.OK) return it }
            val lobby = lobbies.getValue(lobbyId)
            val replaced = lobby.pictures[round]?.get(photo)?.size ?: 0
            val held = lobbies.values.sumOf { it.pictureBytes }
            if (held - replaced + image.size > config.maxPictureBytes) {
                log.warn("lobby {}: picture refused, {} bytes held", lobby.id, held)
                return Access.FULL
            }
            lobby.pictures.getOrPut(round) { arrayOfNulls(SpotBoard.PICTURES) }[photo] = image
            lobby.keepPictures(also = round)
            if (round == lobby.spotResult?.round) broadcast(lobby)
            return Access.OK
        }

    /** Spot: photo [photo] of [round] in [lobbyId], to anyone seated there. */
    fun picture(lobbyId: String, player: Int, token: String, round: String, photo: Int): Pair<Access, ByteArray?> =
        synchronized(lock) {
            val lobby = lobbies[lobbyId]?.takeIf { it.mode == GameMode.SPOT } ?: return Access.NO_LOBBY to null
            val seated = lobby.players[player]
            if (seated == null || !Token.matches(seated.token, token)) return Access.NOT_SEATED to null
            val image = lobby.pictures[round]?.getOrNull(photo) ?: return Access.NONE to null
            return Access.OK to image
        }

    /** The connection has gone, however it went. The seat is held for the grace period. */
    fun onClose(peer: Peer) = synchronized(lock) {
        browsers.remove(peer)
        val seat = seats.remove(peer) ?: return
        if (seat.player.peer === peer) {
            seat.player.peer = null
            seat.player.droppedAt = clock()
        }
    }

    /**
     * Shows dropped players as offline once they have been gone a moment, and gives up their
     * seats once they have been gone the grace period. Called a few times a second.
     */
    fun sweep() = synchronized(lock) {
        val now = clock()
        var listChanged = false
        val iterator = lobbies.values.iterator()
        while (iterator.hasNext()) {
            val lobby = iterator.next()
            var changed = false
            val players = lobby.players.values.iterator()
            while (players.hasNext()) {
                val player = players.next()
                if (player.peer != null) continue
                val gone = now - player.droppedAt
                if (gone >= config.graceMillis) {
                    players.remove()
                    lobby.seatGone(player.slot)
                    changed = true
                    listChanged = true
                    log.info("lobby {}: player {} timed out", lobby.id, player.slot)
                } else if (player.shownOnline && gone >= config.offlineAfterMillis) {
                    player.shownOnline = false
                    changed = true
                }
            }
            if (lobby.players.isEmpty()) {
                iterator.remove()
                log.info("lobby {} closed, {} open", lobby.id, lobbies.size)
            } else if (changed) {
                broadcast(lobby)
            }
        }
        if (listChanged) publishLobbies()
    }

    // --- Messages ----------------------------------------------------------

    private fun browse(peer: Peer, game: Game) {
        if (peer in seats) return error(peer, ErrorCode.ALREADY_IN_LOBBY, "leave the lobby first")
        browsers[peer] = game
        peer.send(lobbyList(game))
    }

    private fun host(peer: Peer, mode: GameMode) {
        if (peer in seats) return error(peer, ErrorCode.ALREADY_IN_LOBBY, "leave the lobby first")
        if (lobbies.size >= config.maxLobbies) return error(peer, ErrorCode.SERVER_FULL, "too many lobbies open")
        var id: String
        do {
            id = String(CharArray(LobbyCode.LENGTH) { LobbyCode.ALPHABET[random.nextInt(LobbyCode.ALPHABET.length)] })
        } while (id in lobbies)
        val lobby = Lobby(id, mode)
        lobbies[id] = lobby
        log.info("lobby {} opened ({}), {} open", id, mode, lobbies.size)
        seat(peer, lobby, 1)
    }

    private fun join(peer: Peer, id: String) {
        seats[peer]?.let { seat ->
            // Asked again on the same connection, most likely because the answer was slow:
            // say it again rather than fail.
            if (seat.lobby.id == id) return welcome(peer, seat)
            return error(peer, ErrorCode.ALREADY_IN_LOBBY, "leave the lobby first")
        }
        val lobby = lobbies[id] ?: return error(peer, ErrorCode.LOBBY_NOT_FOUND, "lobby $id has closed")
        val slot = lobby.freeSlot() ?: return error(peer, ErrorCode.LOBBY_FULL, "lobby $id is full")
        seat(peer, lobby, slot)
    }

    private fun resume(peer: Peer, message: ClientMessage.Resume) {
        if (peer in seats) return error(peer, ErrorCode.ALREADY_IN_LOBBY, "leave the lobby first")
        val lobby = lobbies[message.lobby]
            ?: return error(peer, ErrorCode.LOBBY_NOT_FOUND, "lobby ${message.lobby} has closed")
        val player = lobby.players[message.player]
        if (player == null || !Token.matches(player.token, message.token)) {
            return error(peer, ErrorCode.RESUME_FAILED, "that seat has gone")
        }
        // The old connection may not be dead yet as far as the server knows -- a phone that
        // walked out of Wi-Fi range leaves a socket that will take a while to time out.
        // The one presenting the token now is the one that counts.
        player.peer?.let { old ->
            seats.remove(old)
            old.close(CLOSE_REPLACED, "replaced by a newer connection")
        }
        browsers.remove(peer)
        player.peer = peer
        player.shownOnline = true
        val seat = Seat(lobby, player)
        seats[peer] = seat
        welcome(peer, seat)
        broadcast(lobby)
    }

    private fun leave(peer: Peer) {
        val seat = seats.remove(peer) ?: return peer.send(Protocol.encode(ServerMessage.Left))
        val lobby = seat.lobby
        lobby.players.remove(seat.player.slot)
        peer.send(Protocol.encode(ServerMessage.Left))
        lobby.seatGone(seat.player.slot)
        if (lobby.players.isEmpty()) {
            lobbies.remove(lobby.id)
            log.info("lobby {} closed, {} open", lobby.id, lobbies.size)
        } else {
            broadcast(lobby)
        }
        publishLobbies()
    }

    /**
     * One and Done 2.0: the host sets the round's saved words. Each must be a real word, and
     * no letter may appear twice across them ([ClientMessage.problem] has checked that much).
     * The held word is let go, and the next one the host submits for avoids their letters.
     */
    private fun save(peer: Peer, message: ClientMessage.SetSaved) {
        val seat = seats[peer] ?: return error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
        if (seat.lobby.mode != GameMode.ONE_AND_DONE) {
            return error(peer, ErrorCode.BAD_REQUEST, "this lobby does not save words")
        }
        if (seat.player.slot != seat.lobby.host) return error(peer, ErrorCode.NOT_HOST, "only the host saves words")
        if (!message.words.all { lexicon.contains(it) }) return error(peer, ErrorCode.BAD_REQUEST, "not a word")
        change(peer, message.seq) { lobby, _ ->
            if (message.words != lobby.saved) {
                lobby.saved = message.words
                lobby.letGo()
                log.info("lobby {}: {} saved", lobby.id, message.words.size)
            }
        }
    }

    /**
     * One and Done 2.0: the host says every letter is in, so find the rarest word the whole
     * pool makes and hold it. Submitting again re-solves, for a letter that came in late.
     */
    private fun solve(peer: Peer) {
        val seat = seats[peer] ?: return error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
        val lobby = seat.lobby
        if (lobby.mode != GameMode.ONE_AND_DONE) {
            return error(peer, ErrorCode.BAD_REQUEST, "this lobby does not submit letters")
        }
        if (seat.player.slot != lobby.host) return error(peer, ErrorCode.NOT_HOST, "only the host submits")
        if (lobby.done) return
        val each = lobby.players.values.map { LetterMask.of(it.letters) }.toIntArray()
        val everyone = each.fold(0) { m, p -> m or p }
        lobby.words = lexicon.findOneAndDone(everyone, lobby.length, OneAndDone.used(lobby.saved), players = each)
        lobby.held = lobby.words.words.firstOrNull()
        lobby.solved = true
        log.info("lobby {}: submitted, {} words", lobby.id, lobby.words.total)
        broadcast(lobby)
    }

    /** Sequence: anyone seated sets any slot of the board, to a number or to nothing. */
    private fun setSlot(peer: Peer, message: ClientMessage.SetSlot) {
        val seat = seats[peer] ?: return error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
        if (seat.lobby.mode != GameMode.SEQUENCE) return error(peer, ErrorCode.BAD_REQUEST, "this lobby has no board")
        change(peer, message.seq) { lobby, _ -> lobby.slots[message.slot] = message.value }
    }

    /** Jigsaw: anyone seated sets any region of the board, to a grid or to nothing. */
    private fun setRegion(peer: Peer, message: ClientMessage.SetRegion) {
        val seat = seats[peer] ?: return error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
        if (seat.lobby.mode != GameMode.JIGSAW) return error(peer, ErrorCode.BAD_REQUEST, "this lobby has no floor")
        change(peer, message.seq) { lobby, player ->
            lobby.regions[message.region] = message.cells
            lobby.regionBy[message.region] = if (message.cells == null) null else player.slot
        }
    }

    /** Mines: anyone seated corrects any button but the green, on a board there is. */
    private fun setMinesCell(peer: Peer, message: ClientMessage.SetMinesCell) {
        val seat = seats[peer] ?: return error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
        if (seat.lobby.mode != GameMode.MINES) return error(peer, ErrorCode.BAD_REQUEST, "this lobby has no wall")
        change(peer, message.seq) { lobby, _ ->
            val board = lobby.minesBoard ?: return@change
            val now = MinesBoard.at(board, message.col, message.row) ?: return@change
            if (now == MinesBoard.GREEN || now == message.kind[0]) return@change
            lobby.minesBoard = MinesBoard.with(board, message.col, message.row, message.kind[0])
            lobby.minesChanged()
        }
    }

    /** Mines: anyone seated sets the round's mines, or clears them. */
    private fun setBudget(peer: Peer, message: ClientMessage.SetBudget) {
        val seat = seats[peer] ?: return error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
        if (seat.lobby.mode != GameMode.MINES) return error(peer, ErrorCode.BAD_REQUEST, "this lobby has no wall")
        change(peer, message.seq) { lobby, _ ->
            if (lobby.budget == message.budget) return@change
            lobby.budget = message.budget
            lobby.minesChanged()
        }
    }

    /**
     * Inside Out: anyone seated sets any display's bands. A band in a colour not in play -- the
     * host has just taken it out, and this phone had not heard -- goes in unset.
     */
    private fun setRings(peer: Peer, message: ClientMessage.SetRings) {
        val seat = seats[peer] ?: return error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
        if (seat.lobby.mode != GameMode.INSIDE_OUT) return error(peer, ErrorCode.BAD_REQUEST, "this lobby has no displays")
        change(peer, message.seq) { lobby, _ ->
            lobby.ioRings[message.display] = InsideOutBoard.within(message.rings, InsideOutBoard.pool(lobby.ioPlayers))
        }
    }

    /** Inside Out: a player says which colour is theirs, one in play, or none. */
    private fun setColour(peer: Peer, message: ClientMessage.SetColour) {
        val seat = seats[peer] ?: return error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
        if (seat.lobby.mode != GameMode.INSIDE_OUT) return error(peer, ErrorCode.BAD_REQUEST, "this lobby has no colours")
        change(peer, message.seq) { lobby, player ->
            val colour = message.colour?.get(0)
            if (colour == null || colour in InsideOutBoard.pool(lobby.ioPlayers)) player.colour = colour
        }
    }

    /**
     * Whether [peer] hosts a lobby playing one of [modes], so may do what only its host [does];
     * says why not when not.
     */
    private fun boardHost(peer: Peer, does: String, vararg modes: GameMode): Boolean {
        val seat = seats[peer]
        when {
            seat == null -> error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
            seat.lobby.mode !in modes -> error(peer, ErrorCode.BAD_REQUEST, "this lobby has no board")
            seat.player.slot != seat.lobby.host -> error(peer, ErrorCode.NOT_HOST, "only the host $does")
            else -> return true
        }
        return false
    }

    /**
     * Applies a numbered change from a seated player, unless a later one of theirs is already
     * in -- a change that arrives late, or arrives again after a reconnect, is dropped.
     */
    private inline fun change(peer: Peer, seq: Long, apply: (Lobby, Player) -> Unit) {
        val seat = seats[peer] ?: return error(peer, ErrorCode.NOT_IN_LOBBY, "join a lobby first")
        if (seq <= seat.player.lastSeq) return
        val lengthBefore = seat.lobby.length
        seat.player.lastSeq = seq
        apply(seat.lobby, seat.player)
        broadcast(seat.lobby)
        if (seat.lobby.length != lengthBefore) publishLobbies()
    }

    // --- Seating -----------------------------------------------------------

    private fun seat(peer: Peer, lobby: Lobby, slot: Int) {
        val player = Player(slot, newToken())
        player.peer = peer
        lobby.players[slot] = player
        browsers.remove(peer)
        val seat = Seat(lobby, player)
        seats[peer] = seat
        log.info("lobby {}: player {} joined, {} seated", lobby.id, slot, lobby.players.size)
        welcome(peer, seat)
        broadcast(lobby)
        publishLobbies()
    }

    private fun welcome(peer: Peer, seat: Seat) {
        peer.send(
            Protocol.encode(
                ServerMessage.Joined(seat.lobby.id, seat.player.slot, seat.player.token, seat.player.lastSeq),
            ),
        )
        peer.send(stateOf(seat.lobby))
    }

    private fun newToken(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    // --- Telling people ----------------------------------------------------

    /** Sends the lobby's state to everyone connected to it, encoded once. */
    private fun broadcast(lobby: Lobby) {
        lobby.rev++
        val text = stateOf(lobby)
        for (player in lobby.players.values) player.peer?.send(text)
    }

    private fun stateOf(lobby: Lobby): String {
        val each = lobby.players.values.map { LetterMask.of(it.letters) }.toIntArray()
        val everyone = each.fold(0) { m, p -> m or p }
        if (lobby.mode == GameMode.SEQUENCE || lobby.mode == GameMode.JIGSAW || lobby.mode == GameMode.MINES ||
            lobby.mode == GameMode.LINK || lobby.mode == GameMode.SPOT || lobby.mode == GameMode.INSIDE_OUT ||
            lobby.mode == GameMode.UNDERCOVER
        ) {
            // Numbers, a floor or a wall, not letters: there are no words to look for.
        } else if (lobby.mode == GameMode.ONE_AND_DONE) {
            // Worked out only when the host submits: see [solve].
            if (everyone == 0 || lobby.done) lobby.letGo()
        } else {
            val key = each.toList() + lobby.length
            if (key != lobby.wordsKey) {
                lobby.words = when (lobby.mode) {
                    GameMode.TIC_TAC_TOE -> lexicon.find(everyone, lobby.length, players = each, oneOf = TicTacToe.LETTERS)
                    GameMode.LEVELS_6_PLUS -> lexicon.find(everyone, lobby.length, players = each, noRepeats = true)
                    else -> lexicon.find(everyone, lobby.length, players = each)
                }
                lobby.wordsKey = key
            }
            if (everyone == 0) lobby.held = null
            if (lobby.held == null) lobby.held = lobby.words.words.firstOrNull()
        }
        val held = lobby.held
        return Protocol.encode(
            ServerMessage.State(
                lobby = lobby.id,
                rev = lobby.rev,
                length = lobby.length,
                players = lobby.players.values.map {
                    PlayerState(it.slot, it.letters, it.shownOnline, it.lastSeq, it.colour?.toString())
                },
                // The held word first even in the list, so a phone that predates [word] and
                // shows the list's first shows the same word as everyone else.
                words = if (held == null) {
                    lobby.words.words
                } else {
                    (listOf(held) + (lobby.words.words - held)).take(Rules.MAX_WORDS)
                },
                total = lobby.words.total,
                word = held,
                mode = lobby.mode,
                host = lobby.host,
                saved = lobby.saved,
                solved = lobby.solved,
                slots = if (lobby.mode == GameMode.SEQUENCE) lobby.slots.toList() else emptyList(),
                counted = lobby.counted,
                regions = if (lobby.mode == GameMode.JIGSAW) lobby.regions.toList() else emptyList(),
                regionBy = if (lobby.mode == GameMode.JIGSAW) lobby.regionBy.toList() else emptyList(),
                minesBoard = lobby.minesBoard,
                minesRev = lobby.minesRev,
                budget = lobby.budget,
                minesPlan = lobby.minesPlan,
                linkBoard = lobby.linkBoard,
                linkRev = lobby.linkRev,
                linkPlan = lobby.linkPlan,
                linkStep = lobby.linkStep,
                spotTaken = lobby.spotTaken,
                spotResult = lobby.spotResult,
                spotPictures = lobby.pictureMask,
                ioPlayers = if (lobby.mode == GameMode.INSIDE_OUT) lobby.ioPlayers else 0,
                ioRings = if (lobby.mode == GameMode.INSIDE_OUT) lobby.ioRings.toList() else emptyList(),
                undercover = lobby.undercover,
            ),
        )
    }

    private fun lobbyList(game: Game): String = Protocol.encode(
        ServerMessage.Lobbies(
            lobbies.values.reversed()
                .filter { it.mode.game == game }
                .take(MAX_LISTED)
                .map { LobbySummary(it.id, it.players.size, it.length, it.mode) },
        ),
    )

    /** Tells everyone browsing, if what they would see has changed. */
    private fun publishLobbies() {
        for (game in Game.entries) {
            val text = lobbyList(game)
            if (text == lastLobbyList[game]) continue
            lastLobbyList[game] = text
            for ((peer, browsing) in browsers) if (browsing == game) peer.send(text)
        }
    }

    private fun error(peer: Peer, code: String, message: String) {
        peer.send(Protocol.encode(ServerMessage.Error(code, message)))
    }

    companion object {
        /** Private-use WebSocket close code: this seat was taken back by a newer connection. */
        const val CLOSE_REPLACED: Short = 4000

        private const val MAX_LISTED = 50
        private val log = LoggerFactory.getLogger(LobbyManager::class.java)
    }
}
