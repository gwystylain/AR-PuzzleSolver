package com.puzzlesolver.spell.client

import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.LetterMask
import com.puzzlesolver.spell.OneAndDone
import com.puzzlesolver.spell.Rules
import com.puzzlesolver.spell.LobbySummary
import com.puzzlesolver.spell.PlayerState

/** Everything the Spellinator screen draws, published by [SpellSession]. */
data class SpellState(
    val link: Link = Link.Idle,
    /** Open lobbies, newest first, while browsing. */
    val lobbies: List<LobbySummary> = emptyList(),
    /** A host or join is waiting on the server. */
    val joining: Boolean = false,
    /** The lobby this phone is in, or is getting back into after a dropped connection. */
    val room: Room? = null,
    val notice: Notice? = null,
)

sealed interface Link {
    /** Not started, or stopped. */
    data object Idle : Link

    data object Connecting : Link

    /** [rttMillis] is smoothed, and null until the first reply to a ping. */
    data class Online(val rttMillis: Int?) : Link

    /** Lost, and [attempt] tries into getting it back. */
    data class Offline(val reason: String, val attempt: Int) : Link
}

data class Room(
    val lobby: String,
    /** This phone's player number; null for a moment while rejoining after losing the seat. */
    val me: Int?,
    /** This phone's letters as typed, ahead of the server's copy. */
    val letters: String,
    /** The word length as last chosen here, or as the server has it. */
    val length: Int,
    val players: List<PlayerState>,
    /**
     * The word on everyone's screen, held by the server until a player clears their letters
     * or the length changes; null when there is none.
     */
    val word: String?,
    val words: List<String>,
    val total: Int,
    /** Whether [words] already take in every change made on this phone. */
    val current: Boolean,
    /** Whether the server has this phone seated right now, as opposed to reconnecting. */
    val seated: Boolean,
    val mode: GameMode = GameMode.CLASSIC,
    /** The host's player number. */
    val host: Int = 0,
    /** One and Done 2.0: the round's saved words so far. */
    val saved: List<String> = emptyList(),
    /**
     * One and Done 2.0: the host has submitted this wave's letters, so [word] is the answer,
     * or there is none. False while the letters are still coming in.
     */
    val solved: Boolean = false,
    /**
     * Sequence: the board, [com.puzzlesolver.spell.SequenceBoard.SLOTS] numbers or nulls, row
     * by row, with this phone's changes shown before the server has them. Empty in a word lobby.
     */
    val slots: List<Int?> = emptyList(),
    /** Sequence: where the count stands -- that number lit, every lower one shaded; null before it starts. */
    val counted: Int? = null,
    /**
     * Jigsaw: the floor, [com.puzzlesolver.spell.JigsawBoard.REGIONS] grids or nulls -- the
     * box, then the pieces either side -- with this phone's changes shown before the server
     * has them. Empty in any other lobby.
     */
    val regions: List<String?> = emptyList(),
    /** Jigsaw: who read each region, by player number. */
    val regionBy: List<Int?> = emptyList(),
    /**
     * Mines: the wall as scanned and corrected, [com.puzzlesolver.spell.MinesBoard]'s text,
     * with this phone's corrections shown before the server has them; null before a scan.
     */
    val minesBoard: String? = null,
    /** Mines: the server's revision of the board and budget, which a plan names. */
    val minesRev: Long = 0,
    /** Mines: the round's mines, as set here or as the server has them; null until set. */
    val budget: Int? = null,
    /**
     * Mines: the plan for the board and budget on screen, or null -- none yet, or this phone
     * has changes the server has not taken in, which make whatever it has out of date.
     */
    val minesPlan: com.puzzlesolver.spell.MinesPlan? = null,
    /** Mines: the board and budget on screen are the server's, with nothing of this phone's still to go. */
    val minesCurrent: Boolean = true,
    /**
     * Link: the wall as scanned and corrected, [com.puzzlesolver.spell.LinkBoard]'s text, with
     * the host's own change shown before the server has it; null before a scan.
     */
    val linkBoard: String? = null,
    /** Link: the server's revision of the board, which a plan names. */
    val linkRev: Long = 0,
    /** Link: who presses what, for the board on screen; null while there is none yet. */
    val linkPlan: com.puzzlesolver.spell.LinkPlan? = null,
    /** Link: the turn of the plan being pressed now, from 0; the plan's length once done. */
    val linkStep: Int = 0,
    /** Link: the board on screen is the server's, with no board of this phone's still to go. */
    val linkCurrent: Boolean = true,
    /** Spot: how many photos of the round the host has kept. */
    val spotTaken: Int = 0,
    /** Spot: the round's answer once the host has compared the photos; null until then. */
    val spotResult: com.puzzlesolver.spell.SpotResult? = null,
    /** Spot: which of [spotResult]'s pictures can be fetched, bit `n` for photo `n`. */
    val spotPictures: Int = 0,
    /** Spot: nothing of the host's count or answer is still to reach the server. */
    val spotCurrent: Boolean = true,
    /** Inside Out: how many play this round, as set here or as the server has it; 0 in any other lobby. */
    val ioPlayers: Int = 0,
    /**
     * Inside Out: every display's bands, inner first, as [com.puzzlesolver.spell.InsideOutBoard]
     * spells them, with this phone's changes shown before the server has them. Empty in any
     * other lobby.
     */
    val ioRings: List<String> = emptyList(),
    /**
     * Undercover: the wall as scanned and where its shape is hidden, as sent from here or as the
     * server has it; null before a scan.
     */
    val undercover: com.puzzlesolver.spell.UndercoverResult? = null,
) {
    /** Every letter anyone in the lobby has, as a [LetterMask]. */
    val everyone: Int get() = players.fold(LetterMask.of(letters)) { m, p -> m or LetterMask.of(p.letters) }

    val isHost: Boolean get() = me != null && me == host

    /** Inside Out: the colour this phone plays, as said here or as the server has it; null until said. */
    val colour: Char? get() = players.firstOrNull { it.id == me }?.colour?.firstOrNull()

    /** One and Done 2.0: the letters the saved words have used up, as a [LetterMask]. */
    val used: Int get() = OneAndDone.used(saved)

    /** One and Done 2.0: all three words saved. */
    val done: Boolean get() = mode == GameMode.ONE_AND_DONE && saved.size >= Rules.ONE_AND_DONE_WORDS
}

/** Everything the Jumble screen draws, published by [JumbleSession]. */
data class JumbleState(
    val link: Link = Link.Idle,
    /** The letters as typed, in the order typed. */
    val letters: String = "",
    /** The first of [total] words that use exactly [letters], each once; alphabetical. */
    val words: List<String> = emptyList(),
    val total: Int = 0,
    /**
     * Whether [words] are the answer for [letters]. False while the server is being asked;
     * true with no words for too few letters to be a word, since there is nothing to ask.
     */
    val current: Boolean = true,
    /** The server is older than Jumble and cannot answer it. */
    val unsupported: Boolean = false,
)

/** Something to tell the player once, e.g. that their lobby has closed. */
data class Notice(val id: Long, val text: String)

/**
 * Where the seat is kept between runs of the app, so a phone that the system killed in the
 * background -- or that was restarted -- takes its seat back instead of losing it.
 */
interface SessionStore {
    data class Saved(
        val server: String,
        val lobby: String,
        val player: Int,
        val token: String,
        val letters: String,
        val lettersSeq: Long,
        val seq: Long,
    )

    fun load(): Saved?
    fun save(saved: Saved)
    fun clear()

    companion object {
        val NONE: SessionStore = object : SessionStore {
            override fun load(): Saved? = null
            override fun save(saved: Saved) = Unit
            override fun clear() = Unit
        }
    }
}
