package com.puzzlesolver.spell

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The messages between a phone and the lobby server: JSON text frames over one WebSocket,
 * tagged by `t`.
 *
 * The design is about two things, latency and dropped connections:
 *
 * - **The server sends whole state, never diffs.** A lobby is five short strings and a
 *   number, so a full snapshot costs nothing, and it means a phone that missed messages
 *   while its connection was down is correct again after the first one it receives.
 * - **A phone sends whole values, numbered.** "My letters are now TOP" rather than "add P":
 *   resending one after a reconnect is harmless, and the number ([ClientMessage.SetLetters.seq])
 *   lets the server drop one that arrives late and lets the phone see, from the `ack` echoed
 *   back in [PlayerState], which of its changes the words on screen already include.
 */
object Protocol {
    /**
     * The WebSocket path. The version is in it so a future protocol can be served
     * alongside this one rather than breaking every phone not yet updated.
     */
    const val PATH = "/v1/ws"

    /**
     * Where a Spot lobby's pictures are put and fetched, over plain HTTP beside the socket:
     * `PUT` and `GET` on `/v1/spot/{lobby}/{round}/{picture}`, with the seat's [PLAYER_HEADER]
     * and [TOKEN_HEADER]. A picture is a photo's crop round its difference (0 on) or the
     * round's background ([SpotBoard.BACKGROUND]). A socket message is held to
     * [Rules.MAX_FRAME_BYTES]; a picture is ten to fifty times that. See [SpotBoard].
     */
    const val SPOT_PATH = "/v1/spot"
    const val PLAYER_HEADER = "X-Spell-Player"
    const val TOKEN_HEADER = "X-Spell-Token"

    val json: Json = Json {
        classDiscriminator = "t"
        // New fields can be added to either side without breaking the other.
        ignoreUnknownKeys = true
        encodeDefaults = true
        // And new values: a mode this side has never heard of reads as the default.
        coerceInputValues = true
    }

    fun encode(message: ClientMessage): String = json.encodeToString(ClientMessage.serializer(), message)

    fun encode(message: ServerMessage): String = json.encodeToString(ServerMessage.serializer(), message)

    /** Throws on malformed JSON or an unknown `t`; check the result with [ClientMessage.problem]. */
    fun decodeClient(text: String): ClientMessage = json.decodeFromString(ClientMessage.serializer(), text)

    fun decodeServer(text: String): ServerMessage = json.decodeFromString(ServerMessage.serializer(), text)
}

@Serializable
sealed interface ClientMessage {

    /**
     * Send me the open lobbies of [game], now and whenever they change, until I join one.
     * A phone from before Sequence names no game, and is sent Spellinator's.
     */
    @Serializable
    @SerialName("browse")
    data class Browse(val game: Game = Game.SPELLINATOR) : ClientMessage

    /** Open a lobby playing [mode] and seat me in it, as its host. */
    @Serializable
    @SerialName("host")
    data class Host(val mode: GameMode = GameMode.CLASSIC) : ClientMessage

    @Serializable
    @SerialName("join")
    data class Join(val lobby: String) : ClientMessage

    /** Give me back the seat I had before my connection dropped. */
    @Serializable
    @SerialName("resume")
    data class Resume(val lobby: String, val player: Int, val token: String) : ClientMessage

    @Serializable
    @SerialName("leave")
    data object Leave : ClientMessage

    /**
     * My letters are now [letters]. [seq] numbers every change a phone makes, letters and
     * length alike, and only ever goes up.
     */
    @Serializable
    @SerialName("letters")
    data class SetLetters(val seq: Long, val letters: String) : ClientMessage

    /** Everyone's word length is now [length]. */
    @Serializable
    @SerialName("length")
    data class SetLength(val seq: Long, val length: Int) : ClientMessage

    /**
     * One and Done 2.0, from the host only: the round's saved words are now [words]. The
     * whole list rather than "add this one", so saving, undoing the last one and starting a
     * new round are one message, and a resend is harmless.
     */
    @Serializable
    @SerialName("saved")
    data class SetSaved(val seq: Long, val words: List<String>) : ClientMessage

    /**
     * One and Done 2.0, from the host only: every letter is in, find the word. Nothing is
     * looked for before this, because a word taken as soon as one can be made spends letters
     * -- the vowels above all -- that a look at the whole pool would have saved.
     */
    @Serializable
    @SerialName("solve")
    data object Solve : ClientMessage

    /**
     * Sequence: [slot] of the board (row by row, see [SequenceBoard]) now holds [value], or
     * nothing. Anyone in the lobby may set any slot; the whole value, so a resend is harmless.
     */
    @Serializable
    @SerialName("slot")
    data class SetSlot(val seq: Long, val slot: Int, val value: Int? = null) : ClientMessage

    /**
     * Sequence, from the host only: the count now stands at [at] -- every slot holding [at]
     * is lit and every lower number is shaded -- or, when null, has not started. The value
     * rather than "step on", so a resend never counts twice.
     */
    @Serializable
    @SerialName("count")
    data class SetCount(val seq: Long, val at: Int? = null) : ClientMessage

    /**
     * From the host only: wipe the board. Sequence: every number, and the count starts again.
     * Jigsaw: every region, for the next round. Inside Out: every display's bands, keeping who
     * plays which colour.
     */
    @Serializable
    @SerialName("reset")
    data class ResetBoard(val seq: Long) : ClientMessage

    /**
     * Jigsaw: [region] of the board ([JigsawBoard.BOX], [JigsawBoard.LEFT] or
     * [JigsawBoard.RIGHT]) is now [cells], a grid as [JigsawBoard] encodes it, or has not been
     * read when null. Anyone in the lobby may set any region; the whole grid, so a resend is
     * harmless. The photo it was read from stays on the phone that took it.
     */
    @Serializable
    @SerialName("region")
    data class SetRegion(val seq: Long, val region: Int, val cells: String? = null) : ClientMessage

    /**
     * Mines, from the host only: the wall as their scan read it, [MinesBoard]'s text, or null
     * for a new round -- which clears the budget and the plan with the board.
     */
    @Serializable
    @SerialName("mines_board")
    data class SetMinesBoard(val seq: Long, val board: String? = null) : ClientMessage

    /**
     * Mines: the button at [col], [row] is really [kind], one of [MinesBoard.EDITABLE]. Anyone
     * in the lobby may correct any button but the green; one button at a time, so two players
     * correcting different buttons at once both stand.
     */
    @Serializable
    @SerialName("mines_cell")
    data class SetMinesCell(val seq: Long, val col: Int, val row: Int, val kind: String) : ClientMessage

    /** Mines: the room gives this many mines for the round, or none is set yet. Anyone sets it. */
    @Serializable
    @SerialName("budget")
    data class SetBudget(val seq: Long, val budget: Int? = null) : ClientMessage

    /**
     * Mines, from the host only: the plan for the board and budget at [MinesPlan.rev], or
     * none. Kept only while that is still the lobby's; a plan for a board since corrected is
     * dropped.
     */
    @Serializable
    @SerialName("mines_plan")
    data class SetMinesPlan(val seq: Long, val plan: MinesPlan? = null) : ClientMessage

    /**
     * Link, from the host only: the wall as their scan read it ([LinkBoard]'s text) or as they
     * corrected it, or null for a new round. Either way the plan and the step go with it.
     */
    @Serializable
    @SerialName("link_board")
    data class SetLinkBoard(val seq: Long, val board: String? = null) : ClientMessage

    /**
     * Link, from the host only: who presses what, in what order, for the board at
     * [LinkPlan.rev] and the players in [LinkPlan.players]. Kept only while that board is the
     * lobby's; a newer plan for the same board replaces it, since the team changes while it
     * waits to start.
     */
    @Serializable
    @SerialName("link_plan")
    data class SetLinkPlan(val seq: Long, val plan: LinkPlan? = null) : ClientMessage

    /**
     * Link, from the host only: the pair being pressed now is turn [step] of the plan, from 0,
     * or the plan's length once every pair is done. A value, so a resend never steps twice.
     */
    @Serializable
    @SerialName("link_step")
    data class SetLinkStep(val seq: Long, val step: Int) : ClientMessage

    /**
     * Spot, from the host only: how many photos of the round they have kept, so everyone else
     * can see it coming. A value, so a resend never counts twice.
     */
    @Serializable
    @SerialName("spot_taken")
    data class SetSpotTaken(val seq: Long, val taken: Int) : ClientMessage

    /**
     * Spot, from the host only: the round's answer, or null for a new round -- which also
     * puts the count back to nothing and drops the round's pictures. The pictures themselves
     * go over HTTP; see [Protocol.SPOT_PATH].
     */
    @Serializable
    @SerialName("spot_result")
    data class SetSpotResult(val seq: Long, val result: SpotResult? = null) : ClientMessage

    /**
     * Inside Out, from the host only: [players] play this round, so the colours in play are the
     * first that many of [InsideOutBoard.COLOURS]. Bands and players in a colour taken out of
     * play go back to unset. A value, so a resend is harmless.
     */
    @Serializable
    @SerialName("io_players")
    data class SetInsideOutPlayers(val seq: Long, val players: Int) : ClientMessage

    /**
     * Inside Out: display [display]'s bands are now [rings], inner first, as [InsideOutBoard]
     * spells them. Anyone in the lobby may set any display; the whole display, so a resend is
     * harmless and two players setting different displays at once both stand.
     */
    @Serializable
    @SerialName("io_rings")
    data class SetRings(val seq: Long, val display: Int, val rings: String) : ClientMessage

    /**
     * Inside Out: the colour this player plays, one of [InsideOutBoard.COLOURS] in play, or none.
     * Each player sets their own.
     */
    @Serializable
    @SerialName("io_colour")
    data class SetColour(val seq: Long, val colour: String? = null) : ClientMessage

    /**
     * Undercover, from the host only: the wall as their scan read it with the shape and where it
     * is hidden, or null for a new round. The whole answer in one, so there is nothing to put
     * together at the other end.
     */
    @Serializable
    @SerialName("undercover")
    data class SetUndercover(val seq: Long, val result: UndercoverResult? = null) : ClientMessage

    /** Echoed straight back as [ServerMessage.Pong], to time the round trip and prove the link is alive. */
    @Serializable
    @SerialName("ping")
    data class Ping(val at: Long) : ClientMessage

    /**
     * Jumble: which words use exactly [letters], every one of them once? Answered with
     * [ServerMessage.Jumbled], to this phone alone. Needs no lobby and changes nothing on the
     * server, so it is sent whole each time the letters change, and sending one twice is
     * harmless.
     */
    @Serializable
    @SerialName("jumble")
    data class Jumble(val letters: String) : ClientMessage

    /** Why the server should refuse this message, or null if it is well formed. */
    fun problem(): String? = when (this) {
        Leave, Solve, is Browse, is Host, is Ping -> null
        is Jumble -> if (Rules.isValidLetters(letters)) null else "letters must be at most ${Rules.MAX_LETTERS} of A-Z"
        is Join -> if (LobbyCode.isValid(lobby)) null else "bad lobby code"
        is Resume -> when {
            !LobbyCode.isValid(lobby) -> "bad lobby code"
            !Rules.isValidPlayer(player) -> "bad player"
            !Token.isValid(token) -> "bad token"
            else -> null
        }
        is SetLetters -> when {
            seq < 0 -> "bad seq"
            !Rules.isValidLetters(letters) -> "letters must be at most ${Rules.MAX_LETTERS} of A-Z"
            else -> null
        }
        is SetLength -> when {
            seq < 0 -> "bad seq"
            !Rules.isValidLength(length) -> "length must be ${Rules.MIN_LENGTH}-${Rules.MAX_LENGTH}"
            else -> null
        }
        is SetSaved -> when {
            seq < 0 -> "bad seq"
            words.size > Rules.ONE_AND_DONE_WORDS -> "at most ${Rules.ONE_AND_DONE_WORDS} words"
            words.any { it.length !in Rules.LENGTHS || !it.all { c -> c in 'A'..'Z' } } -> "not a word"
            !OneAndDone.allLettersOnce(words) -> "a letter is used twice"
            else -> null
        }
        is SetSlot -> when {
            seq < 0 -> "bad seq"
            slot !in 0 until SequenceBoard.SLOTS -> "bad slot"
            value != null && value !in SequenceBoard.VALUES ->
                "numbers are ${SequenceBoard.VALUES.first}-${SequenceBoard.VALUES.last}"
            else -> null
        }
        is SetCount -> when {
            seq < 0 -> "bad seq"
            at != null && at !in SequenceBoard.COUNTS -> "bad count"
            else -> null
        }
        is ResetBoard -> if (seq < 0) "bad seq" else null
        is SetRegion -> when {
            seq < 0 -> "bad seq"
            region !in 0 until JigsawBoard.REGIONS -> "bad region"
            cells != null && !JigsawBoard.isValid(cells) -> "bad grid"
            else -> null
        }
        is SetMinesBoard -> when {
            seq < 0 -> "bad seq"
            board != null && !MinesBoard.isValid(board) -> "bad board"
            else -> null
        }
        is SetMinesCell -> when {
            seq < 0 -> "bad seq"
            row !in 0 until MinesBoard.ROWS || col !in 0 until MinesBoard.MAX_COLUMNS -> "bad cell"
            kind.length != 1 || kind[0] !in MinesBoard.EDITABLE -> "a button is black, white, blue or red"
            else -> null
        }
        is SetBudget -> when {
            seq < 0 -> "bad seq"
            budget != null && budget !in MinesBoard.BUDGETS -> "the budget is ${MinesBoard.BUDGETS.first}-${MinesBoard.BUDGETS.last}"
            else -> null
        }
        is SetMinesPlan -> when {
            seq < 0 -> "bad seq"
            plan != null && !MinesBoard.isValid(plan) -> "bad plan"
            else -> null
        }
        is SetLinkBoard -> when {
            seq < 0 -> "bad seq"
            board != null && !LinkBoard.isValid(board) -> "bad board"
            else -> null
        }
        is SetLinkPlan -> when {
            seq < 0 -> "bad seq"
            plan != null && !LinkBoard.isValid(plan) -> "bad plan"
            else -> null
        }
        is SetLinkStep -> when {
            seq < 0 -> "bad seq"
            step !in 0..LinkBoard.MAX_TURNS -> "bad step"
            else -> null
        }
        is SetSpotTaken -> when {
            seq < 0 -> "bad seq"
            taken !in 0..SpotBoard.PHOTOS -> "bad count"
            else -> null
        }
        is SetSpotResult -> when {
            seq < 0 -> "bad seq"
            result != null && !SpotBoard.isValid(result) -> "bad result"
            else -> null
        }
        is SetInsideOutPlayers -> when {
            seq < 0 -> "bad seq"
            players !in InsideOutBoard.PLAYERS -> "${InsideOutBoard.PLAYERS.first}-${InsideOutBoard.PLAYERS.last} players"
            else -> null
        }
        is SetRings -> when {
            seq < 0 -> "bad seq"
            display !in 0 until InsideOutBoard.DISPLAYS -> "bad display"
            !InsideOutBoard.isValidRings(rings) -> "bad rings"
            else -> null
        }
        is SetColour -> when {
            seq < 0 -> "bad seq"
            colour != null && !InsideOutBoard.isColour(colour) -> "bad colour"
            else -> null
        }
        is SetUndercover -> when {
            seq < 0 -> "bad seq"
            result != null && !UndercoverBoard.isValid(result) -> "bad result"
            else -> null
        }
    }
}

@Serializable
sealed interface ServerMessage {

    @Serializable
    @SerialName("lobbies")
    data class Lobbies(val lobbies: List<LobbySummary>) : ServerMessage

    /**
     * You are [player] in [lobby]. [token] takes the seat back after a dropped connection;
     * [ack] is the last change of yours the server has, so a phone that lost count can
     * carry on numbering above it.
     */
    @Serializable
    @SerialName("joined")
    data class Joined(val lobby: String, val player: Int, val token: String, val ack: Long) : ServerMessage

    /**
     * The whole lobby, sent to everyone in it on every change. [words] are the best of
     * [total] words of [length] letters spelt from everyone's letters together, best first
     * as [Lexicon.find] ranks them: fewest different letters, then the most players --
     * except that the held [word], when there is one, is moved to the front.
     */
    @Serializable
    @SerialName("state")
    data class State(
        val lobby: String,
        val rev: Long,
        val length: Int,
        val players: List<PlayerState>,
        val words: List<String>,
        val total: Int,
        /**
         * The word to show: the first one found, held until a player clears their letters
         * or the length changes, even if better ones turn up meanwhile. Null when there is
         * none. Absent from servers that predate it, which is why it defaults.
         */
        val word: String? = null,
        val mode: GameMode = GameMode.CLASSIC,
        /** The host's player number; in One and Done 2.0 only they save words. */
        val host: Int = 0,
        /** One and Done 2.0: the words saved so far this round, in order. */
        val saved: List<String> = emptyList(),
        /**
         * One and Done 2.0: the host has submitted this wave's letters, so [word] is the answer
         * -- and if it is null, there is none. False while the letters are still coming in.
         */
        val solved: Boolean = false,
        /**
         * Sequence: the board, [SequenceBoard.SLOTS] numbers or nulls, row by row. Empty in
         * every other mode.
         */
        val slots: List<Int?> = emptyList(),
        /** Sequence: where the count stands, as in [ClientMessage.SetCount]; null before it starts. */
        val counted: Int? = null,
        /**
         * Jigsaw: the board, [JigsawBoard.REGIONS] grids as [JigsawBoard] encodes them, or null
         * where none has been read yet. Empty in every other mode.
         */
        val regions: List<String?> = emptyList(),
        /** Jigsaw: who set each region last, by player number; null beside a region not set. */
        val regionBy: List<Int?> = emptyList(),
        /** Mines: the wall as scanned and corrected, [MinesBoard]'s text; null before a scan. */
        val minesBoard: String? = null,
        /**
         * Mines: counts every change to the board or the budget, so a plan says which it
         * answers. A plan for an earlier one is never kept.
         */
        val minesRev: Long = 0,
        /** Mines: the round's mines, or null until someone sets it. Nothing is planned without one. */
        val budget: Int? = null,
        /** Mines: the host's plan for [minesRev], or null while there is none yet. */
        val minesPlan: MinesPlan? = null,
        /** Link: the wall as scanned and corrected, [LinkBoard]'s text; null before a scan. */
        val linkBoard: String? = null,
        /** Link: counts every change of board, so a plan says which it is for. */
        val linkRev: Long = 0,
        /** Link: the host's plan for [linkRev], or null while there is none yet. */
        val linkPlan: LinkPlan? = null,
        /** Link: the turn of the plan being pressed now, from 0; the plan's length once it is done. */
        val linkStep: Int = 0,
        /** Spot: how many photos of this round the host has kept. */
        val spotTaken: Int = 0,
        /** Spot: the round's answer, once the host has compared the photos; null until then. */
        val spotResult: SpotResult? = null,
        /**
         * Spot: which of [spotResult]'s pictures the server has, bit `n` for picture `n` --
         * photo `n`'s crop, or the background at [SpotBoard.BACKGROUND] -- so a phone knows
         * what it can fetch. 0 with no result.
         */
        val spotPictures: Int = 0,
        /** Inside Out: how many play this round; 0 in any other lobby. */
        val ioPlayers: Int = 0,
        /**
         * Inside Out: the room's displays, [InsideOutBoard.DISPLAYS] of them in the room's order,
         * each its bands inner first as [InsideOutBoard] spells them. Empty in any other lobby.
         */
        val ioRings: List<String> = emptyList(),
        /**
         * Undercover: the wall as scanned and where its shape is hidden; null before a scan. Left
         * out when null, so no other lobby's updates carry it.
         */
        @OptIn(ExperimentalSerializationApi::class)
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val undercover: UndercoverResult? = null,
    ) : ServerMessage

    /** You have left; you are browsing again. */
    @Serializable
    @SerialName("left")
    data object Left : ServerMessage

    @Serializable
    @SerialName("error")
    data class Error(val code: String, val message: String) : ServerMessage

    @Serializable
    @SerialName("pong")
    data class Pong(val at: Long) : ServerMessage

    /**
     * The answer to a [ClientMessage.Jumble]: [words] are the first of [total] words that use
     * exactly [letters], alphabetical, as [Lexicon.anagrams] finds them. [letters] are
     * echoed as they were asked, so the phone can tell which of its questions this answers.
     */
    @Serializable
    @SerialName("jumbled")
    data class Jumbled(val letters: String, val words: List<String>, val total: Int) : ServerMessage
}

@Serializable
data class LobbySummary(
    val id: String,
    val players: Int,
    val length: Int,
    val mode: GameMode = GameMode.CLASSIC,
)

/** How a lobby plays, chosen by its host when it is opened. */
@Serializable
enum class GameMode {
    /** One word at a time from everyone's letters, letters reusable. */
    @SerialName("classic")
    CLASSIC,

    /**
     * Three words in three waves, no letter used twice across them: each saved word's
     * letters are out of play for the rest of the round. See [OneAndDone].
     */
    @SerialName("one_and_done")
    ONE_AND_DONE,

    /**
     * Classic, except that every word must have an O or an X in it -- the noughts and
     * crosses. See [TicTacToe].
     */
    @SerialName("tic_tac_toe")
    TIC_TAC_TOE,

    /** For the room's levels 6 and up: classic, except that no word uses a letter twice. */
    @SerialName("levels_6_plus")
    LEVELS_6_PLUS,

    /**
     * Not a word game at all: a board of numbers, one row per wall of the room, that the host
     * counts through from the lowest. Listed apart from the word lobbies. See [SequenceBoard].
     */
    @SerialName("sequence")
    SEQUENCE,

    /**
     * Not a word game either: the floor room, read from photos into the shapes inside the
     * green box and the pieces either side of it. Listed apart. See [JigsawBoard].
     */
    @SerialName("jigsaw")
    JIGSAW,

    /**
     * The wall of buttons: the host scans it, everyone sees the plan and corrects the board,
     * and anyone sets the round's mines. Listed apart. See [MinesBoard].
     */
    @SerialName("mines")
    MINES,

    /**
     * The wall of lit panels: the host scans it and plans who presses what, everyone sees
     * their own panels, and the host steps through the pairs. Listed apart. See [LinkBoard].
     */
    @SerialName("link")
    LINK,

    /**
     * The screen of pictures: the host photographs every picture and compares them, and the
     * answer -- each photo with its difference boxed -- goes to everyone. Listed apart. See
     * [SpotBoard].
     */
    @SerialName("spot")
    SPOT,

    /**
     * The room of ringed displays: anyone sets each display's bands from the players' colours,
     * and every phone shows who hits which display when, outer bands first. Listed apart. See
     * [InsideOutBoard].
     */
    @SerialName("inside_out")
    INSIDE_OUT,

    /**
     * The wall of six boards and one shape: the host scans it, and everyone sees where in the
     * boards the shape is hidden. Listed apart. See [UndercoverBoard].
     */
    @SerialName("undercover")
    UNDERCOVER,
    ;

    /** Whose lobby list a lobby playing this appears in. */
    val game: Game
        get() = when (this) {
            SEQUENCE -> Game.SEQUENCE
            JIGSAW -> Game.JIGSAW
            MINES -> Game.MINES
            LINK -> Game.LINK
            SPOT -> Game.SPOT
            INSIDE_OUT -> Game.INSIDE_OUT
            UNDERCOVER -> Game.UNDERCOVER
            else -> Game.SPELLINATOR
        }
}

/**
 * The lobby lists a phone can browse: Spellinator's word games, or Sequence's boards. Each
 * screen sees only its own, so a phone from before Sequence never sees a lobby it cannot play.
 */
@Serializable
enum class Game {
    @SerialName("spellinator")
    SPELLINATOR,

    @SerialName("sequence")
    SEQUENCE,

    @SerialName("jigsaw")
    JIGSAW,

    @SerialName("mines")
    MINES,

    @SerialName("link")
    LINK,

    @SerialName("spot")
    SPOT,

    @SerialName("inside_out")
    INSIDE_OUT,

    @SerialName("undercover")
    UNDERCOVER,
}

/**
 * The board of a Sequence lobby: a row of [COLUMNS] slots for each of the room's [ROWS]
 * walls -- north (the door), east, south, west -- each empty or holding a number of one or
 * two digits. Slot `row * COLUMNS + column`.
 *
 * The host counts through the numbers from the lowest up. The count is a number, not a
 * place in a list: every slot holding it is lit and every lower one shaded, so a number
 * typed or changed mid-count simply falls where it belongs.
 */
object SequenceBoard {
    const val ROWS = 4
    const val COLUMNS = 7
    const val SLOTS = ROWS * COLUMNS

    /** The numbers a slot holds: what fits in two digits. */
    val VALUES: IntRange = 0..99

    /** Where the count can stand: on any number, or one past the largest, when all are counted. */
    val COUNTS: IntRange = 0..VALUES.last + 1

    /**
     * Where one more press of Count puts it: the lowest number above [at] (the lowest of all
     * when the count has not started); after the last number, one past it, so that it too is
     * shaded. Unchanged once everything is counted, and null for an empty board.
     */
    fun next(slots: List<Int?>, at: Int?): Int? {
        val higher = slots.filterNotNull().filter { at == null || it > at }.minOrNull()
        return when {
            higher != null -> higher
            at != null && at in slots -> at + 1
            else -> at
        }
    }

    /** One press back: the highest number below [at], or null -- not started -- when there is none. */
    fun previous(slots: List<Int?>, at: Int?): Int? =
        if (at == null) null else slots.filterNotNull().filter { it < at }.maxOrNull()

    /** Every number on the board is counted: the count stands past them all. */
    fun finished(slots: List<Int?>, at: Int?): Boolean =
        at != null && slots.any { it != null } && slots.none { it != null && it >= at }
}

/**
 * The board of a Jigsaw lobby: three photos of the floor, each read on the phone that took
 * it into a grid of lit cells -- the shapes inside the green box ([BOX]), and the pieces on
 * either side of it ([LEFT], [RIGHT]). The phones work out which pieces make which shape
 * from these; the server only keeps them.
 *
 * A grid is its rows top to bottom, joined by [ROW_BREAK], every row the same length, each
 * cell a colour from [COLOURS] or [OFF]: `"WW./.WB"` is two rows of three. The empty string
 * is a region read and found to hold nothing. Green, the box itself, is never sent.
 */
object JigsawBoard {
    const val BOX = 0
    const val LEFT = 1
    const val RIGHT = 2
    const val REGIONS = 3

    /**
     * The most rows or columns a grid has. The floor is 16 cells across and each end of it
     * eight deep; this leaves room for a photo that takes in more, and keeps the largest
     * message well under the server's frame limit.
     */
    const val MAX_SIDE = 24

    /** White, yellow, orange, red, pink, purple, blue. */
    const val COLOURS = "WYORKPB"
    const val OFF = '.'
    const val ROW_BREAK = '/'

    fun isValid(cells: String): Boolean {
        if (cells.isEmpty()) return true
        if (cells.length > MAX_SIDE * (MAX_SIDE + 1)) return false
        val rows = cells.split(ROW_BREAK)
        if (rows.size > MAX_SIDE) return false
        val width = rows[0].length
        if (width == 0 || width > MAX_SIDE) return false
        return rows.all { row -> row.length == width && row.all { it == OFF || it in COLOURS } }
    }

    /** The rows of a valid grid, top to bottom; none for an empty one. */
    fun rows(cells: String): List<String> = if (cells.isEmpty()) emptyList() else cells.split(ROW_BREAK)
}

/**
 * The board of a Mines lobby: the wall of buttons, [ROWS] high, as the host's scan read it
 * and the lobby has corrected it.
 *
 * Its rows top to bottom joined by [ROW_BREAK], every row the same length, each button one of
 * [CELLS]: unlit `.`, the green `G` the count starts from, white `W` (one hit), blue `B` (two),
 * red `R` (never to be hit), or `#` for one the scan could not read. The wall has nothing else
 * -- no magenta: mines are not on it when it is scanned -- so a correction sets one of
 * [EDITABLE], and the green is never changed.
 */
object MinesBoard {
    const val ROWS = 7

    /** The wall is 64 columns; this leaves room for a scan that counted a few too many. */
    const val MAX_COLUMNS = 96

    const val CELLS = ".GWBR#"
    const val EDITABLE = ".WBR"
    const val GREEN = 'G'
    const val ROW_BREAK = '/'

    /** The mines a round can give. */
    val BUDGETS: IntRange = 1..99

    /** The most detonations a plan may have, and mines in all. */
    const val MAX_ROUNDS = 8
    const val MAX_MINES = 99

    fun isValid(board: String): Boolean {
        val rows = board.split(ROW_BREAK)
        if (rows.size != ROWS) return false
        val width = rows[0].length
        if (width == 0 || width > MAX_COLUMNS) return false
        return rows.all { row -> row.length == width && row.all { it in CELLS } }
    }

    fun isValid(plan: MinesPlan): Boolean =
        plan.rev >= 0 && plan.rounds.size <= MAX_ROUNDS && plan.rounds.sumOf { it.size } <= MAX_MINES &&
            plan.rounds.all { round -> round.all { it in 0 until ROWS * MAX_COLUMNS } } &&
            plan.note.length <= MAX_NOTE

    /** Columns of a valid board. */
    fun columns(board: String): Int = board.indexOf(ROW_BREAK).let { if (it < 0) board.length else it }

    /** The button at [col], [row] of a valid board, or null outside it. */
    fun at(board: String, col: Int, row: Int): Char? {
        val cols = columns(board)
        if (col !in 0 until cols || row !in 0 until ROWS) return null
        return board[row * (cols + 1) + col]
    }

    /** [board] with the button at [col], [row] made [kind]; unchanged outside it, or at the green. */
    fun with(board: String, col: Int, row: Int, kind: Char): String {
        val cols = columns(board)
        if (col !in 0 until cols || row !in 0 until ROWS) return board
        val i = row * (cols + 1) + col
        if (board[i] == GREEN) return board
        return board.substring(0, i) + kind + board.substring(i + 1)
    }

    /** The next colour a tap gives a button: black, white, blue, red, round again. Unknown starts at white. */
    fun next(kind: Char): Char = when (kind) {
        '.' -> 'W'
        'W' -> 'B'
        'B' -> 'R'
        'R' -> '.'
        else -> 'W'
    }

    const val MAX_NOTE = 200
}

/**
 * A Mines plan: [rounds] of mines, each a list of buttons as `row * columns + column`, to be
 * pressed and then green, one detonation after another. [rev] is the [ServerMessage.State.minesRev]
 * of the board and budget it was planned for. [note] says what it is, as the planner put it.
 *
 * Only ever the planner's last word for that board and budget. A plan the team has started
 * pressing must not change under them, so nothing provisional is sent: the lobby shows that a
 * plan is being worked out until this arrives, and the server keeps the first plan for a
 * revision, never a second.
 */
@Serializable
data class MinesPlan(
    val rev: Long,
    val rounds: List<List<Int>>,
    val note: String = "",
    /** It fits the budget. False for the cheapest plan found when none did, shown for what it is. */
    val within: Boolean = true,
)

/**
 * The board of a Link lobby: the lit panels as the host's scan read them, a letter for each
 * lit button -- `R Y G B P`, or `?` for one it could not name -- and `.` for a dark one, rows
 * top to bottom joined by [ROW_BREAK], every row the same length. Panels are numbered as the
 * app's LinkWall numbers them: by column, then by row, of their top-left button.
 */
object LinkBoard {
    const val CELLS = ".RYGBP?"
    const val ROW_BREAK = '/'

    /** Two bands of three and the gutter are seven rows; this leaves room for a scan that read more. */
    const val MAX_ROWS = 15

    /** Sixteen slots of four are 63 columns. */
    const val MAX_COLUMNS = 96

    /** As many 3x3 panels as fit, and pairs of them. */
    const val MAX_PANELS = (MAX_ROWS / 3) * (MAX_COLUMNS / 3)
    const val MAX_TURNS = MAX_PANELS / 2

    const val MAX_NOTE = 200

    fun isValid(board: String): Boolean {
        val rows = board.split(ROW_BREAK)
        if (rows.size !in 3..MAX_ROWS) return false
        val width = rows[0].length
        if (width !in 3..MAX_COLUMNS) return false
        return rows.all { row -> row.length == width && row.all { it in CELLS } }
    }

    fun isValid(plan: LinkPlan): Boolean =
        plan.rev >= 0 &&
            plan.players.size in 1..Rules.MAX_PLAYERS && plan.players.all { Rules.isValidPlayer(it) } &&
            plan.players.distinct().size == plan.players.size &&
            plan.turns.size <= MAX_TURNS &&
            plan.turns.all { it.host in 0 until MAX_PANELS && it.other in 0 until MAX_PANELS && it.by in plan.players } &&
            plan.note.length <= MAX_NOTE
}

/**
 * A Link plan: [turns] in pressing order, for the board at [rev] and the seats in [players]
 * (the host first, then everyone else as they take turns). Worked out on the host's phone,
 * which has the board first, having scanned it; every phone draws its own panels from it.
 */
@Serializable
data class LinkPlan(
    val rev: Long,
    val players: List<Int>,
    val turns: List<LinkTurn>,
    /** What it is, as the planner put it: how far each walks. */
    val note: String = "",
)

/**
 * One pair: the host presses panel [host], and player [by] presses its twin, panel [other] --
 * the host again when they play alone. Panels are numbered as [LinkBoard] says.
 */
@Serializable
data class LinkTurn(val host: Int, val other: Int, val by: Int)

/**
 * What an Undercover lobby shows: the wall in [LinkBoard]'s letters and rows, the shape by
 * itself in the middle of it, and where in the boards that shape is hidden. A button is named
 * by `row * columns + column`.
 *
 * Held to what fits in one socket message ([Rules.MAX_FRAME_BYTES]): the room's wall is seven
 * rows of some 64, and a shape about four buttons.
 */
object UndercoverBoard {
    const val MAX_ROWS = 12
    const val MAX_COLUMNS = 96
    /** Characters of board, row breaks and all. */
    const val MAX_TEXT = 640
    const val MAX_SHAPE = 12
    const val MAX_FINDS = 4

    fun isValid(result: UndercoverResult): Boolean {
        val rows = result.board.split(LinkBoard.ROW_BREAK)
        val width = rows[0].length
        if (result.board.length > MAX_TEXT || rows.size > MAX_ROWS || width !in 1..MAX_COLUMNS) return false
        if (!rows.all { row -> row.length == width && row.all { it in LinkBoard.CELLS } }) return false
        val cells = 0 until rows.size * width
        return result.shape.size <= MAX_SHAPE && result.shape.all { it in cells } &&
            result.finds.size <= MAX_FINDS && result.total >= result.finds.size &&
            result.finds.all { find -> find.size == result.shape.size && find.all { it in cells } }
    }
}

/** How well a place in the boards fits an Undercover wall's shape. */
@Serializable
enum class UndercoverFit {
    /** Every button the same, the way up the shape is shown. */
    @SerialName("exact")
    EXACT,

    /** Every button the same, with the shape turned. */
    @SerialName("turned")
    TURNED,

    /** The nearest there is, a button or more out: something was misread. */
    @SerialName("near")
    NEAR,
}

/** An Undercover wall and its answer, worked out on the host's phone. See [UndercoverBoard]. */
@Serializable
data class UndercoverResult(
    val board: String,
    /** The buttons of the shape by itself; empty when the scan saw none. */
    val shape: List<Int> = emptyList(),
    /** Each place it was found, the best first; empty when it was not. */
    val finds: List<List<Int>> = emptyList(),
    val fit: UndercoverFit = UndercoverFit.EXACT,
    /** Places that fit as well in all, of which [finds] may be only the first few. */
    val total: Int = finds.size,
)

/**
 * A Spot lobby's round: the host's photos of the screen, one per picture the room shows, and
 * the answer for each once they have been compared on the host's phone.
 *
 * The answer is small and goes in the lobby's state; the pictures go over HTTP to
 * [Protocol.SPOT_PATH], since a socket message is held to [Rules.MAX_FRAME_BYTES]. A round is
 * named by the host ([SpotResult.round]), so a picture can be put before or after the answer
 * that it belongs to.
 *
 * The pictures are not the photos. Every photo is the same picture but for one thing, so the
 * round's picture is sent once -- the [BACKGROUND], the photos' per-pixel median, which is
 * the picture with no difference in it -- and each photo only as the part of it round its
 * difference, at full resolution ([SpotPhoto.crop]). A phone puts each photo back together
 * as the background with that photo's crop laid over it. In the room the link can be 50 KB/s:
 * seven whole photos were 660 KB, a quarter of a minute each way; this is 40 to 70 KB.
 */
object SpotBoard {
    /** Photos in a round: one per picture the room shows. */
    const val PHOTOS = 7

    /** The background's picture number; the photos' crops are 0 to [PHOTOS] - 1. */
    const val BACKGROUND = PHOTOS

    /** Pictures in a round: a crop for each photo, and the background. */
    const val PICTURES = PHOTOS + 1

    /** The largest picture the server keeps. A whole screen 960 wide as a JPEG is about 100 KB. */
    const val MAX_PICTURE_BYTES = 400_000

    fun isPicture(picture: Int): Boolean = picture in 0 until PICTURES

    /** Whether [bytes] are an image this lobby passes on: a JPEG, or a WebP. */
    fun isImage(bytes: ByteArray): Boolean = isJpeg(bytes) || isWebp(bytes)

    fun isJpeg(bytes: ByteArray): Boolean =
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()

    /** `RIFF`, four bytes of length, `WEBP`. */
    fun isWebp(bytes: ByteArray): Boolean =
        bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"

    /** Why a photo was left out of the comparison: no picture on the screen in it. */
    const val BLANK = "blank"

    /** ...it could not be lined up with the others. */
    const val UNLINED = "unlined"

    /** ...the screen was not found in it. */
    const val LOST = "lost"

    val NOTES = setOf(BLANK, UNLINED, LOST)

    private val ROUND = Regex("[0-9A-Za-z_-]{1,32}")

    fun isValidRound(round: String): Boolean = ROUND.matches(round)

    fun isValid(result: SpotResult): Boolean =
        isValidRound(result.round) && result.photos.size in 1..PHOTOS && result.photos.all { isValid(it) } &&
            (result.aspect == 0f || result.aspect in 0.2f..5f)

    private fun isValid(photo: SpotPhoto): Boolean {
        if (photo.note != null && photo.note !in NOTES) return false
        return isRect(photo.box) && isRect(photo.crop)
    }

    /** Null, or `left, top, right, bottom` on the screen, each a fraction of it. */
    private fun isRect(rect: List<Float>?): Boolean =
        rect == null || (rect.size == 4 && rect.all { it in 0f..1f } && rect[0] <= rect[2] && rect[1] <= rect[3])
}

/**
 * A Spot round's answer: [photos] in the order taken, for the round the host named [round],
 * on a screen [aspect] times as wide as it is tall -- 0 where that is not known -- so a card
 * can be laid out before its background has come.
 */
@Serializable
data class SpotResult(val round: String, val photos: List<SpotPhoto>, val aspect: Float = 0f)

/**
 * One photo's answer: its difference as `left, top, right, bottom`, each a fraction of the
 * straightened screen, or null where there is none; whether that is [faint] and worth
 * checking by eye; why it was left out of the comparison ([SpotBoard.NOTES]), if it was;
 * and where on the screen its picture -- the crop round the difference -- goes, if it has one.
 */
@Serializable
data class SpotPhoto(
    val box: List<Float>? = null,
    val faint: Boolean = false,
    val note: String? = null,
    val crop: List<Float>? = null,
)

/**
 * The board of an Inside Out lobby: the room's [DISPLAYS] displays, each framed by [RINGS] bands
 * of light, every band one player's colour. A display is its bands inner first, a letter each:
 * a colour of [COLOURS], [OFF] for one that is not lit, or [UNSET] for one nobody has set --
 * which is also how a band the round does not use is left: some rounds light only two of a
 * display's five. A display is in once any of its bands is set.
 * Displays are in the room's order: 1 on the north wall, 2-3 east, 4-6 south, 7-8 west,
 * clockwise.
 *
 * The colours in play are the first of [COLOURS], as many as the host says play ([pool]);
 * each player says which is theirs. The phones work out the plan from the board, each its
 * own, the same on every one; the server only keeps the board.
 */
object InsideOutBoard {
    const val DISPLAYS = 8
    const val RINGS = 5

    /**
     * Blue, orange, pink, red, brown (N: B is blue): the room's colours, in the order players
     * are added -- two play blue and orange, three add pink. Red is G because it was first
     * taken for green. The server goes by this order too, so it and the phones must match.
     */
    const val COLOURS = "BOPGN"
    const val UNSET = '.'
    const val OFF = '-'

    val PLAYERS: IntRange = 2..5
    const val DEFAULT_PLAYERS = 2

    /** A display nobody has set. */
    val EMPTY: String = UNSET.toString().repeat(RINGS)

    /** The colours in play when [players] play. */
    fun pool(players: Int): String = COLOURS.take(players.coerceIn(PLAYERS))

    fun isValidRings(rings: String): Boolean =
        rings.length == RINGS && rings.all { it == UNSET || it == OFF || it in COLOURS }

    fun isColour(colour: String): Boolean = colour.length == 1 && colour[0] in COLOURS

    /** [rings] with every band of a colour not in [pool] unset. */
    fun within(rings: String, pool: String): String =
        String(CharArray(rings.length) { i -> rings[i].let { if (it in COLOURS && it !in pool) UNSET else it } })

    /** Whether anyone has set [display]: any of its bands a colour, or off. The rest are not in use. */
    fun isSet(display: String): Boolean = display.any { it != UNSET }

    /** Every display set, so the plan can be made: bands still unset are ones the round does not use. */
    fun complete(displays: List<String>): Boolean =
        displays.size == DISPLAYS && displays.all { it.length == RINGS && isSet(it) }
}

/** The rule of a Tic-Tac-Toe lobby. */
object TicTacToe {
    /** A word must have at least one of these, as a [LetterMask]. */
    val LETTERS: Int = LetterMask.of("OX")
}

/** The rule of a One and Done 2.0 round: every letter at most once, across all its words. */
object OneAndDone {
    fun allLettersOnce(words: List<String>): Boolean {
        var seen = 0
        for (word in words) {
            for (c in word) {
                val bit = 1 shl (c - 'A')
                if (seen and bit != 0) return false
                seen = seen or bit
            }
        }
        return true
    }

    /** The letters [words] have used up, as a [LetterMask]. */
    fun used(words: List<String>): Int = words.fold(0) { m, w -> m or LetterMask.of(w) }
}

/**
 * One seat. [online] goes false a moment after the player's connection drops, not at once,
 * so a phone switching from Wi-Fi to cellular does not flicker on everyone else's screen.
 * [ack] is the last of their changes applied.
 */
@Serializable
data class PlayerState(
    val id: Int,
    val letters: String,
    val online: Boolean,
    val ack: Long,
    /**
     * Inside Out: the colour they play, one of [InsideOutBoard.COLOURS]; null until they say.
     * Left out when null, so a word lobby's five seats cost nothing for it.
     */
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val colour: String? = null,
)

/** The `code` of a [ServerMessage.Error]. */
object ErrorCode {
    const val BAD_REQUEST = "bad_request"
    const val RATE_LIMITED = "rate_limited"
    const val SERVER_FULL = "server_full"
    const val LOBBY_NOT_FOUND = "lobby_not_found"
    const val LOBBY_FULL = "lobby_full"
    /** The seat has gone -- held too long without a connection -- or the token is wrong. */
    const val RESUME_FAILED = "resume_failed"
    const val NOT_IN_LOBBY = "not_in_lobby"
    const val ALREADY_IN_LOBBY = "already_in_lobby"
    /**
     * Only a One and Done 2.0 lobby's host saves its words, only a Sequence lobby's host counts
     * or resets, only a Jigsaw lobby's host resets, only a Mines lobby's host sends the
     * board and the plan, only a Link lobby's host sends the board and the plan and steps
     * through it, only a Spot lobby's host sends the count, the answer and the pictures,
     * only an Inside Out lobby's host says how many play and wipes the displays, and only an
     * Undercover lobby's host sends the answer.
     */
    const val NOT_HOST = "not_host"
}
