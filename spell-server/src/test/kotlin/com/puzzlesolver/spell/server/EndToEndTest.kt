package com.puzzlesolver.spell.server

import com.puzzlesolver.spell.Game
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.InsideOutBoard
import com.puzzlesolver.spell.JigsawBoard
import com.puzzlesolver.spell.LinkPlan
import com.puzzlesolver.spell.LinkTurn
import com.puzzlesolver.spell.MinesBoard
import com.puzzlesolver.spell.MinesPlan
import com.puzzlesolver.spell.SequenceBoard
import com.puzzlesolver.spell.SpotBoard
import com.puzzlesolver.spell.SpotPhoto
import com.puzzlesolver.spell.SpotResult
import com.puzzlesolver.spell.LetterMask
import com.puzzlesolver.spell.Lexicon
import com.puzzlesolver.spell.Protocol
import com.puzzlesolver.spell.Rules
import com.puzzlesolver.spell.UndercoverResult
import com.puzzlesolver.spell.client.JumbleSession
import com.puzzlesolver.spell.client.JumbleState
import com.puzzlesolver.spell.client.Link
import com.puzzlesolver.spell.client.SessionStore
import com.puzzlesolver.spell.client.SpellSession
import com.puzzlesolver.spell.client.SpellState
import com.puzzlesolver.spell.client.spellHttpClient
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The phone's connection code against the real server, over real sockets, through a
 * [FlakyProxy] that drops and stalls connections the way a phone on cellular does.
 *
 * Timings are shrunk -- pings every 150 ms, a link silent for 700 ms is dead -- so a test
 * that waits out a dead link takes a second rather than ten. The logic is the same.
 */
class EndToEndTest {

    private val lexicon = Lexicon.of("TOP", "POT", "OPT", "OOP", "TOO", "TOT", "POP", "TOOT", "XYST", "STOP")
    private val config = ServerConfig(
        port = 0,
        graceMillis = 10_000,
        offlineAfterMillis = 1_000,
        idleTimeoutMillis = 5_000,
    )
    private val timing = SpellSession.Timing(
        pingEveryMillis = 150,
        deadAfterMillis = 700,
        connectTimeoutMillis = 2_000,
        backoffMillis = listOf(0, 100, 200, 400),
        stableAfterMillis = 1_000,
    )
    private val http = spellHttpClient()
    private val cleanup = mutableListOf<() -> Unit>()

    @After
    fun tearDown() {
        for (c in cleanup.reversed()) runCatching { c() }
    }

    private fun server(config: ServerConfig = this.config): SpellServer =
        SpellServer(config, lexicon).start().also { cleanup += { it.stop() } }

    private fun proxy(to: SpellServer) = FlakyProxy(to.port).also { cleanup += { it.close() } }

    private fun session(port: Int, store: SessionStore = SessionStore.NONE, game: Game = Game.SPELLINATOR): SpellSession =
        SpellSession("ws://127.0.0.1:$port", http, store, timing, game = game).also {
            cleanup += { it.close() }
            it.start()
        }

    private fun SpellSession.await(what: String, timeoutMillis: Long = 5_000, predicate: (SpellState) -> Boolean): SpellState =
        runBlocking { withTimeoutOrNull(timeoutMillis) { state.first(predicate) } }
            ?: fail("timed out waiting for $what; last state: ${state.value}")

    // Both wait for the lobby's state as well as the seat. The seat comes first, and until
    // the state follows a phone sees only itself in the lobby -- which a test then asking
    // "is the other player gone?" would take for yes.
    private fun SpellSession.hostLobby(mode: GameMode = GameMode.CLASSIC): String {
        await("connected") { it.link is Link.Online }
        host(mode)
        return await("seated") { it.room?.seated == true && it.room!!.current }.room!!.lobby
    }

    private fun SpellSession.joinLobby(id: String): Int {
        await("lobby $id listed") { s -> s.lobbies.any { it.id == id } }
        join(id)
        return await("seated in $id") { it.room?.seated == true && it.room!!.current }.room!!.me!!
    }

    private fun SpellSession.typeAll(letters: String) = letters.forEach { type(it) }

    @Test
    fun `three phones, one letter each, length 3 - every phone sees TOP`() {
        val s = server()
        val a = session(s.port)
        val b = session(s.port)
        val c = session(s.port)
        val id = a.hostLobby()
        assertEquals(2, b.joinLobby(id))
        assertEquals(3, c.joinLobby(id))

        a.type('T')
        b.type('O')
        c.type('P')
        b.setLength(3)

        for (p in listOf(a, b, c)) {
            val room = p.await("TOP") { st -> st.room?.let { it.current && it.length == 3 && "TOP" in it.words } == true }.room!!
            assertEquals(listOf("T", "O", "P"), room.players.map { it.letters })
        }
    }

    @Test
    fun `the first word is held on every phone until someone clears their letters`() {
        val s = server()
        val a = session(s.port)
        val b = session(s.port)
        val id = a.hostLobby()
        b.joinLobby(id)
        a.setLength(3)
        a.typeAll("TO")
        a.await("TOO found") { it.room?.word == "TOO" && it.room!!.current }

        // With B's P, OOP would rank first; TOO stays on both phones.
        b.type('P')
        val held = b.await("B's P in") { st -> st.room?.current == true && st.room!!.players.any { it.letters == "P" } }
        assertEquals("TOO", held.room!!.word)
        assertEquals("TOO", a.await("A sees B's P") { st -> st.room?.players?.any { it.letters == "P" } == true }.room!!.word)

        // A clears: B's P alone spells nothing, then A's O makes OOP the new held word.
        a.clear()
        b.await("TOO let go") { st -> st.room?.word == null && st.room!!.players.none { it.letters.contains('T') } }
        a.type('O')
        for (p in listOf(a, b)) p.await("OOP found") { it.room?.word == "OOP" && it.room!!.current }
    }

    @Test
    fun `one and done through the phones - the host submits and saves, everyone sees it, its letters are spent`() {
        val s = server()
        val a = session(s.port)
        val b = session(s.port)
        a.await("connected") { it.link is Link.Online }
        a.host(GameMode.ONE_AND_DONE)
        val id = a.await("hosting") { it.room?.seated == true && it.room!!.current }.room!!.lobby
        b.joinLobby(id)
        assertEquals(GameMode.ONE_AND_DONE, b.state.value.room!!.mode)
        assertTrue(a.state.value.room!!.isHost)
        assertFalse(b.state.value.room!!.isHost)

        a.setLength(3)
        a.typeAll("TO")
        b.type('P')
        // Every letter in, on both phones, and still no word: nobody has submitted.
        val waiting = a.await("all letters in") { st ->
            st.room?.let { it.current && it.letters == "TO" && it.players.any { p -> p.letters == "P" } } == true
        }.room!!
        assertNull(waiting.word)
        assertFalse(waiting.solved)

        b.solve() // not the host: the phone does not even ask
        a.solve()
        // OPT, POT and TOP spend the same letters and use both players; OPT comes first.
        for (p in listOf(a, b)) p.await("OPT") { it.room?.word == "OPT" && it.room!!.solved }

        b.saveWord() // not the host either
        a.saveWord()
        for (p in listOf(a, b)) p.await("OPT saved") { it.room?.saved == listOf("OPT") }
        // O, P and T are spent, and they were all there was.
        assertNull(b.state.value.room!!.word)
        assertEquals(LetterMask.of("OPT"), b.state.value.room!!.used)

        // Undone, and waiting to be submitted again.
        a.undoSaved()
        val undone = b.await("undone") { it.room?.saved?.isEmpty() == true }.room!!
        assertNull(undone.word)
        a.solve()
        b.await("solved again") { it.room?.word == "OPT" }
    }

    @Test
    fun `sequence through the phones - anyone fills the board, the host counts, everyone sees it`() {
        val s = server()
        val words = session(s.port)
        val a = session(s.port, game = Game.SEQUENCE)
        val b = session(s.port, game = Game.SEQUENCE)
        a.await("connected") { it.link is Link.Online }
        a.host(GameMode.SEQUENCE)
        val id = a.await("hosting") { it.room?.seated == true && it.room!!.current }.room!!.lobby
        b.joinLobby(id)
        assertEquals(SequenceBoard.SLOTS, b.state.value.room!!.slots.size)
        // Listed to Sequence's phones only.
        words.await("connected") { it.link is Link.Online }
        val spellLobby = session(s.port).hostLobby()
        words.await("the word lobby listed") { st -> st.lobbies.any { it.id == spellLobby } }
        assertTrue(words.state.value.lobbies.none { it.id == id })

        b.setSlot(0, 12)
        a.setSlot(7, 3)
        b.setSlot(20, 40)
        for (p in listOf(a, b)) {
            p.await("the board") { st ->
                st.room?.let { it.current && it.slots[0] == 12 && it.slots[7] == 3 && it.slots[20] == 40 } == true
            }
        }

        b.count() // not the host: the phone does not even ask
        a.count()
        b.await("3 lit") { it.room?.counted == 3 }
        a.count()
        a.count()
        b.await("40 lit") { it.room?.counted == 40 }
        a.countBack()
        b.await("back to 12") { it.room?.counted == 12 && a.state.value.room!!.current }

        a.resetBoard()
        for (p in listOf(a, b)) {
            p.await("wiped") { st -> st.room?.let { r -> r.current && r.counted == null && r.slots.all { it == null } } == true }
        }
    }

    @Test
    fun `a number typed while the link is down goes through once it is back`() {
        val s = server()
        val proxy = proxy(s)
        val a = session(s.port, game = Game.SEQUENCE)
        val b = session(proxy.port, game = Game.SEQUENCE)
        a.await("connected") { it.link is Link.Online }
        a.host(GameMode.SEQUENCE)
        val id = a.await("hosting") { it.room?.seated == true && it.room!!.current }.room!!.lobby
        b.joinLobby(id)

        proxy.freeze()
        b.setSlot(5, 77)
        // Shown on the phone that typed it at once, link or no link.
        assertEquals(77, b.await("shown here") { it.room?.slots?.get(5) == 77 }.room!!.slots[5])
        a.await("arrived elsewhere", timeoutMillis = 10_000) { it.room?.slots?.get(5) == 77 }
    }

    @Test
    fun `jigsaw through the phones - anyone reads a region, everyone sees it, the host wipes it`() {
        val s = server()
        val board = session(s.port, game = Game.SEQUENCE)
        val a = session(s.port, game = Game.JIGSAW)
        val b = session(s.port, game = Game.JIGSAW)
        a.await("connected") { it.link is Link.Online }
        a.host(GameMode.JIGSAW)
        val id = a.await("hosting") { it.room?.seated == true && it.room!!.current }.room!!.lobby
        b.joinLobby(id)
        assertEquals(List(JigsawBoard.REGIONS) { null }, b.state.value.room!!.regions)
        // Not listed to Sequence's phones.
        board.await("connected") { it.link is Link.Online }
        val sequenceLobby = session(s.port, game = Game.SEQUENCE).hostLobby(GameMode.SEQUENCE)
        board.await("the board listed") { st -> st.lobbies.any { it.id == sequenceLobby } }
        assertTrue(board.state.value.lobbies.none { it.id == id })

        b.setRegion(JigsawBoard.BOX, "BB./.BB")
        a.setRegion(JigsawBoard.LEFT, "BB")
        b.setRegion(JigsawBoard.RIGHT, "")
        for (p in listOf(a, b)) {
            p.await("the floor") { st ->
                st.room?.let { it.current && it.regions == listOf("BB./.BB", "BB", "") } == true
            }
        }
        assertEquals(listOf(2, 1, 2), a.state.value.room!!.regionBy)

        b.resetBoard() // not the host: the phone does not even ask
        a.resetBoard()
        for (p in listOf(a, b)) {
            p.await("wiped") { st -> st.room?.let { r -> r.current && r.regions.all { it == null } } == true }
        }
    }

    @Test
    fun `mines through the phones - the host's scan, anyone's corrections and budget, the host's plan`() {
        val s = server()
        val a = session(s.port, game = Game.MINES)
        val b = session(s.port, game = Game.MINES)
        val id = a.hostLobby(GameMode.MINES)
        b.joinLobby(id)
        val wall = List(MinesBoard.ROWS) { if (it == 2) "GW.." else "...." }.joinToString("/")

        b.setMinesBoard(wall) // not the host: the phone does not even ask
        a.setMinesBoard(wall)
        b.await("the scan") { it.room?.let { r -> r.minesCurrent && r.minesBoard == wall } == true }

        b.setMinesCell(3, 2, 'B')
        b.setBudget(4)
        val fixed = MinesBoard.with(wall, 3, 2, 'B')
        val seen = a.await("the correction and the budget") { st ->
            st.room?.let { it.minesBoard == fixed && it.budget == 4 } == true
        }.room!!
        assertNull(seen.minesPlan)

        a.setMinesPlan(MinesPlan(seen.minesRev, listOf(listOf(9)), "1 mine in 1 detonation"))
        val planned = b.await("the plan") { it.room?.minesPlan != null }.room!!
        assertEquals(listOf(listOf(9)), planned.minesPlan!!.rounds)

        // A correction while the plan is up takes it down at once on the phone that made it.
        b.setMinesCell(1, 2, '.')
        assertNull(b.await("shown here") { it.room?.minesBoard == MinesBoard.with(fixed, 1, 2, '.') }.room!!.minesPlan)

        // A new round: no board, no budget, no plan, anywhere.
        a.setMinesBoard(null)
        for (p in listOf(a, b)) {
            p.await("a new round") { st -> st.room?.let { it.minesCurrent && it.minesBoard == null && it.budget == null } == true }
        }
    }

    @Test
    fun `link through the phones - the host's board, plan and steps, and everyone else following`() {
        val s = server()
        val a = session(s.port, game = Game.LINK)
        val b = session(s.port, game = Game.LINK)
        val c = session(s.port, game = Game.LINK)
        val id = a.hostLobby(GameMode.LINK)
        b.joinLobby(id)
        c.joinLobby(id)
        val wall = listOf("RGB.RGB.PPP.PPP", "RGB.RGB.PYP.PYP", "RGB.RGB.PPP.PPP").joinToString("/")

        b.setLinkBoard(wall) // not the host: the phone does not even ask
        a.setLinkBoard(wall)
        val seen = c.await("the scan") { it.room?.let { r -> r.linkCurrent && r.linkBoard == wall } == true }.room!!
        assertNull(seen.linkPlan)

        val plan = LinkPlan(seen.linkRev, listOf(1, 2, 3), listOf(LinkTurn(0, 1, 2), LinkTurn(2, 3, 3)), "three")
        a.setLinkPlan(plan)
        assertEquals(plan, b.await("the plan") { it.room?.linkPlan != null }.room!!.linkPlan)

        b.setLinkStep(1) // not the host
        a.setLinkStep(1)
        for (p in listOf(b, c)) p.await("the step") { it.room?.linkStep == 1 }

        // A new round takes everything with it, everywhere.
        a.setLinkBoard(null)
        for (p in listOf(a, b, c)) {
            p.await("a new round") { st -> st.room?.let { it.linkCurrent && it.linkBoard == null && it.linkPlan == null && it.linkStep == 0 } == true }
        }
    }

    @Test
    fun `undercover through the phones - the host's scan is everyone's answer`() {
        val s = server()
        val a = session(s.port, game = Game.UNDERCOVER)
        val b = session(s.port, game = Game.UNDERCOVER)
        val c = session(s.port, game = Game.UNDERCOVER)
        val id = a.hostLobby(GameMode.UNDERCOVER)
        b.joinLobby(id)
        val answer = UndercoverResult("RGRGB..RG..PRGBB", listOf(7, 8), listOf(listOf(0, 1), listOf(2, 3), listOf(12, 13)))

        b.setUndercover(answer.copy(finds = emptyList(), total = 0)) // not the host: the phone does not even ask
        a.setUndercover(answer)
        assertEquals(answer, b.await("the answer") { it.room?.undercover != null }.room!!.undercover)
        // Someone who joins once it is in has it too.
        c.joinLobby(id)
        assertEquals(answer, c.await("the answer") { it.room?.undercover != null }.room!!.undercover)

        a.setUndercover(null)
        for (p in listOf(a, b, c)) p.await("a new round") { st -> st.room?.let { it.current && it.undercover == null } == true }
    }

    /** A stand-in for a picture: anything that starts as a JPEG does. */
    private fun jpeg(size: Int) = ByteArray(size) { (it * 7).toByte() }.apply {
        this[0] = 0xFF.toByte(); this[1] = 0xD8.toByte(); this[2] = 0xFF.toByte()
    }

    @Test
    fun `spot through the phones - the host's count, answer and pictures, and everyone else fetching them`() {
        val s = server()
        val a = session(s.port, game = Game.SPOT)
        val b = session(s.port, game = Game.SPOT)
        val id = a.hostLobby(GameMode.SPOT)
        b.joinLobby(id)

        b.setSpotTaken(3) // not the host: the phone does not even ask
        a.setSpotTaken(3)
        b.await("the count") { it.room?.spotTaken == 3 }

        val result = SpotResult(
            "20261201-120000",
            listOf(SpotPhoto(listOf(0.1f, 0.2f, 0.3f, 0.4f)), SpotPhoto(note = SpotBoard.BLANK)),
        )
        a.setSpotResult(result)
        assertEquals(result, b.await("the answer") { it.room?.spotResult != null }.room!!.spotResult)
        val picture = jpeg(150_000)
        a.putSpotPicture(result.round, 0, picture)
        b.await("the picture's arrival") { it.room?.spotPictures == 1 }
        assertContentEquals(picture, runBlocking { b.spotPicture(result.round, 0) })
        assertNull(runBlocking { b.spotPicture(result.round, 1) }, "never sent")
        // The background, as a WebP, after the photos' crops.
        val background = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.US_ASCII) + ByteArray(20_000) { 3 }
        a.putSpotPicture(result.round, SpotBoard.BACKGROUND, background)
        b.await("the background") { it.room?.spotPictures == 1 or (1 shl SpotBoard.BACKGROUND) }
        assertContentEquals(background, runBlocking { b.spotPicture(result.round, SpotBoard.BACKGROUND) })

        a.setSpotResult(null)
        for (p in listOf(a, b)) {
            p.await("a new round") { st ->
                st.room?.let { it.spotCurrent && it.spotResult == null && it.spotTaken == 0 && it.spotPictures == 0 } == true
            }
        }
        assertNull(runBlocking { b.spotPicture(result.round, 0) }, "gone with its round")
    }

    @Test
    fun `pictures are refused without a seat, too big, not a JPEG, or from a browser`() {
        val s = server()
        val a = session(s.port, game = Game.SPOT)
        val id = a.hostLobby(GameMode.SPOT)
        val joined = a.state.value.room!!
        // The seat's real token is the session's alone; these ask without it.
        val url = "http://127.0.0.1:${s.port}${Protocol.SPOT_PATH}/$id/r1/0"
        fun put(body: ByteArray, headers: Map<String, String>): Int {
            val request = Request.Builder().url(url).put(body.toRequestBody(null)).apply {
                headers.forEach { (k, v) -> header(k, v) }
            }.build()
            return http.newCall(request).execute().use { it.code }
        }
        val noSeat = mapOf(Protocol.PLAYER_HEADER to "${joined.me}", Protocol.TOKEN_HEADER to "A".repeat(22))
        assertEquals(403, put(jpeg(100), noSeat))
        assertEquals(400, put(jpeg(100), emptyMap()))
        assertEquals(400, put(jpeg(100), noSeat + ("Origin" to "https://example.org")))
        val get = Request.Builder().url(url).header(Protocol.PLAYER_HEADER, "1").header(Protocol.TOKEN_HEADER, "A".repeat(22)).build()
        assertEquals(403, http.newCall(get).execute().use { it.code })
        // Through the session, which holds the token: too big and not a JPEG are never stored.
        a.putSpotPicture("r1", 0, ByteArray(SpotBoard.MAX_PICTURE_BYTES + 1))
        a.putSpotPicture("r1", 1, ByteArray(1_000) { 1 })
        a.setSpotResult(SpotResult("r1", listOf(SpotPhoto(), SpotPhoto())))
        Thread.sleep(500)
        assertEquals(0, a.state.value.room?.spotPictures)
    }

    @Test
    fun `pictures go up one at a time, in the order they were given`() {
        val s = server()
        val a = session(s.port, game = Game.SPOT)
        val b = session(s.port, game = Game.SPOT)
        val id = a.hostLobby(GameMode.SPOT)
        b.joinLobby(id)
        val result = SpotResult("r1", List(4) { SpotPhoto(listOf(0f, 0f, 1f, 1f)) })
        a.setSpotResult(result)
        b.await("the answer") { it.room?.spotResult == result }
        val seen = mutableListOf<Int>()
        val watching = Thread {
            runBlocking {
                withTimeoutOrNull(10_000) {
                    b.state.first { st ->
                        val mask = st.room?.spotPictures ?: 0
                        if (seen.lastOrNull() != mask) seen += mask
                        mask == 0b1111
                    }
                }
            }
        }.apply { start() }
        // Biggest first, so that sent all at once the last would come in well before it.
        for ((k, size) in listOf(300_000, 200_000, 100_000, 3_000).withIndex()) a.putSpotPicture("r1", k, jpeg(size))
        watching.join()
        assertEquals(0b1111, seen.last(), "all four came: $seen")
        // Every mask on the way is the first n pictures: none came before one given ahead of it.
        assertTrue(seen.all { it in listOf(0, 0b1, 0b11, 0b111, 0b1111) }, "in order: $seen")
    }

    @Test
    fun `a picture sent while the server cannot be reached goes up once it can`() {
        val s = server()
        val proxy = proxy(s)
        val a = session(proxy.port, game = Game.SPOT)
        val b = session(s.port, game = Game.SPOT)
        val id = a.hostLobby(GameMode.SPOT)
        b.joinLobby(id)
        val result = SpotResult("r1", listOf(SpotPhoto(listOf(0f, 0f, 1f, 1f))))
        a.setSpotResult(result)
        b.await("the answer") { it.room?.spotResult == result }

        // As if the server were restarting: nothing gets through to it for a while.
        proxy.target = ServerSocket(0).use { it.localPort }
        proxy.sever()
        a.putSpotPicture("r1", 0, jpeg(2_000))
        Thread.sleep(1_500)
        assertEquals(0, b.state.value.room?.spotPictures, "nothing through yet")
        proxy.target = s.port
        b.await("the picture, once it could go", timeoutMillis = 15_000) { it.room?.spotPictures == 1 }
    }

    @Test
    fun `the host's step made while the link is down goes through once it is back`() {
        val s = server()
        val proxy = proxy(s)
        val a = session(proxy.port, game = Game.LINK)
        val b = session(s.port, game = Game.LINK)
        val id = a.hostLobby(GameMode.LINK)
        b.joinLobby(id)
        val wall = listOf("RGB.RGB", "RGB.RGB", "RGB.RGB").joinToString("/")
        a.setLinkBoard(wall)
        val rev = b.await("the scan") { it.room?.linkBoard == wall }.room!!.linkRev
        a.setLinkPlan(LinkPlan(rev, listOf(1, 2), listOf(LinkTurn(0, 1, 2))))
        b.await("the plan") { it.room?.linkPlan != null }

        proxy.freeze()
        a.setLinkStep(1)
        a.await("shown here") { it.room?.linkStep == 1 }
        b.await("arrived elsewhere", timeoutMillis = 10_000) { it.room?.linkStep == 1 }
    }

    @Test
    fun `a correction made while the link is down goes through once it is back`() {
        val s = server()
        val proxy = proxy(s)
        val a = session(s.port, game = Game.MINES)
        val b = session(proxy.port, game = Game.MINES)
        val id = a.hostLobby(GameMode.MINES)
        b.joinLobby(id)
        val wall = List(MinesBoard.ROWS) { if (it == 2) "GW.." else "...." }.joinToString("/")
        a.setMinesBoard(wall)
        b.await("the scan") { it.room?.minesBoard == wall }

        proxy.freeze()
        b.setMinesCell(2, 4, 'R')
        b.setBudget(7)
        b.await("shown here") { it.room?.let { r -> r.budget == 7 && MinesBoard.at(r.minesBoard!!, 2, 4) == 'R' } == true }
        a.await("arrived elsewhere", timeoutMillis = 10_000) { st ->
            st.room?.let { r -> r.budget == 7 && MinesBoard.at(r.minesBoard!!, 2, 4) == 'R' } == true
        }
    }

    @Test
    fun `a region read while the link is down goes through once it is back`() {
        val s = server()
        val proxy = proxy(s)
        val a = session(s.port, game = Game.JIGSAW)
        val b = session(proxy.port, game = Game.JIGSAW)
        a.await("connected") { it.link is Link.Online }
        a.host(GameMode.JIGSAW)
        val id = a.await("hosting") { it.room?.seated == true && it.room!!.current }.room!!.lobby
        b.joinLobby(id)

        proxy.freeze()
        b.setRegion(JigsawBoard.RIGHT, "YYY/Y..")
        // Shown on the phone that read it at once, link or no link.
        b.await("shown here") { it.room?.regions?.get(JigsawBoard.RIGHT) == "YYY/Y.." }
        a.await("arrived elsewhere", timeoutMillis = 10_000) { it.room?.regions?.get(JigsawBoard.RIGHT) == "YYY/Y.." }
    }

    @Test
    fun `inside out through the phones - the host's players, anyone's rings, each their own colour`() {
        val s = server()
        val a = session(s.port, game = Game.INSIDE_OUT)
        val b = session(s.port, game = Game.INSIDE_OUT)
        val id = a.hostLobby(GameMode.INSIDE_OUT)
        b.joinLobby(id)
        assertEquals(InsideOutBoard.DEFAULT_PLAYERS, b.state.value.room!!.ioPlayers)
        assertEquals(List(InsideOutBoard.DISPLAYS) { InsideOutBoard.EMPTY }, b.state.value.room!!.ioRings)

        b.setInsideOutPlayers(3) // not the host: the phone does not even ask
        a.setInsideOutPlayers(3)
        // Pink is offered once it is in play; the server would not take it before.
        b.await("three play") { it.room?.ioPlayers == 3 }
        b.setRings(0, "BBPO-")
        a.setRings(7, "PPPPP")
        b.setColour('P')
        a.setColour('B')
        for (p in listOf(a, b)) {
            p.await("the room") { st ->
                st.room?.let { r ->
                    r.current && r.ioPlayers == 3 && r.ioRings[0] == "BBPO-" && r.ioRings[7] == "PPPPP" &&
                        r.players.map { it.colour } == listOf("B", "P")
                } == true
            }
        }
        assertEquals('P', b.state.value.room!!.colour)

        // Two play again: pink goes, with its bands and its player.
        a.setInsideOutPlayers(2)
        for (p in listOf(a, b)) {
            p.await("pink gone") { st ->
                st.room?.let { r -> r.current && r.ioRings[0] == "BB.O-" && r.ioRings[7] == InsideOutBoard.EMPTY } == true
            }
        }
        b.await("no colour") { it.room?.let { r -> r.current && r.colour == null } == true }

        a.resetBoard()
        for (p in listOf(a, b)) {
            p.await("wiped") { st -> st.room?.let { r -> r.current && r.ioRings.all { it == InsideOutBoard.EMPTY } } == true }
        }
        assertEquals('B', a.state.value.room!!.colour)
    }

    @Test
    fun `a display set while the link is down goes through once it is back`() {
        val s = server()
        val proxy = proxy(s)
        val a = session(s.port, game = Game.INSIDE_OUT)
        val b = session(proxy.port, game = Game.INSIDE_OUT)
        val id = a.hostLobby(GameMode.INSIDE_OUT)
        b.joinLobby(id)

        proxy.freeze()
        b.setRings(4, "OBOB.")
        b.setColour('O')
        b.await("shown here") { it.room?.let { r -> r.ioRings[4] == "OBOB." && r.colour == 'O' } == true }
        a.await("arrived elsewhere", timeoutMillis = 10_000) { st ->
            st.room?.let { r -> r.ioRings[4] == "OBOB." && r.players.any { it.colour == "O" } } == true
        }
    }

    @Test
    fun `levels 6+ through the phones - no word uses a letter twice`() {
        val s = server()
        val a = session(s.port)
        val b = session(s.port)
        a.await("connected") { it.link is Link.Online }
        a.host(GameMode.LEVELS_6_PLUS)
        val id = a.await("hosting") { it.room?.seated == true && it.room!!.current }.room!!.lobby
        b.await("listed as levels 6+") { st -> st.lobbies.any { it.id == id && it.mode == GameMode.LEVELS_6_PLUS } }
        b.joinLobby(id)
        assertEquals(GameMode.LEVELS_6_PLUS, b.state.value.room!!.mode)

        // T, O and P make OOP, TOO, TOT and POP too, which classic would offer first.
        a.setLength(3)
        a.typeAll("TO")
        b.type('P')
        val room = b.await("OPT") { it.room?.word == "OPT" && it.room!!.current }.room!!
        assertTrue(room.words.all { w -> w.toSet().size == w.length })
    }

    @Test
    fun `tic-tac-toe through the phones - every word has an O or an X`() {
        val s = server()
        val a = session(s.port)
        val b = session(s.port)
        a.await("connected") { it.link is Link.Online }
        a.host(GameMode.TIC_TAC_TOE)
        val id = a.await("hosting") { it.room?.seated == true && it.room!!.current }.room!!.lobby
        b.await("listed as tic-tac-toe") { st -> st.lobbies.any { it.id == id && it.mode == GameMode.TIC_TAC_TOE } }
        b.joinLobby(id)
        assertEquals(GameMode.TIC_TAC_TOE, b.state.value.room!!.mode)

        // XYST has an X; STOP an O. Neither player's letters alone make either.
        a.setLength(4)
        a.typeAll("XY")
        b.typeAll("ST")
        val room = b.await("XYST") { it.room?.word == "XYST" && it.room!!.current }.room!!
        assertTrue(room.words.all { w -> 'O' in w || 'X' in w })
    }

    @Test
    fun `a keypress reaches the other phones in milliseconds`() {
        val s = server()
        val a = session(s.port)
        val b = session(s.port)
        val id = a.hostLobby()
        b.joinLobby(id)

        val samples = mutableListOf<Double>()
        var expected = ""
        runBlocking {
            repeat(60) { i ->
                // Ten a second: fast typing, and inside the server's rate limit.
                Thread.sleep(100)
                val next = if (expected.length == Rules.MAX_LETTERS) "" else expected + ('A' + i % 26)
                val seen = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    b.state.first { st -> st.room?.players?.firstOrNull { it.id == 1 }?.letters == next }
                    System.nanoTime()
                }
                val t0 = System.nanoTime()
                if (next.isEmpty()) a.clear() else a.type(next.last())
                val t1 = withTimeoutOrNull(2_000) { seen.await() } ?: fail("keypress $i never arrived")
                samples += (t1 - t0) / 1e6
                expected = next
            }
        }
        samples.sort()
        val median = samples[samples.size / 2]
        val p95 = samples[(samples.size * 95) / 100]
        println("keypress to other phone over loopback: median %.2f ms, p95 %.2f ms, max %.2f ms".format(median, p95, samples.last()))
        // Over loopback this is the code's own cost: queueing, encoding, the word lookup,
        // broadcasting. A real link adds its round trip on top and nothing else.
        assertTrue(p95 < 50, "p95 was $p95 ms")
    }

    @Test
    fun `cut every connection - both phones are back in their own seats, and what was typed meanwhile arrives`() {
        val s = server()
        val proxy = proxy(s)
        val a = session(proxy.port)
        val b = session(proxy.port)
        val id = a.hostLobby()
        assertEquals(2, b.joinLobby(id))
        a.typeAll("TO")
        b.await("A's letters") { st -> st.room?.players?.firstOrNull { it.id == 1 }?.letters == "TO" }

        // Pointed at nothing first, so the phones stay down until it is put back: they
        // reconnect so fast otherwise that "while the link was down" is a race.
        proxy.target = 1
        proxy.sever()
        a.await("A offline") { it.link is Link.Offline && it.room?.seated == false }
        // Typed while the link was down: shown at once on A, and sent when it is back.
        a.type('P')
        assertEquals("TOP", a.await("local echo") { it.room?.letters == "TOP" }.room!!.letters)
        proxy.target = s.port

        val back = b.await("A's offline letter at B") { st ->
            st.room?.seated == true && st.room!!.players.firstOrNull { it.id == 1 }?.letters == "TOP"
        }.room!!
        assertEquals(2, back.me)
        val aRoom = a.await("A reseated") { it.room?.seated == true && it.room!!.current }.room!!
        assertEquals(1, aRoom.me)
        assertEquals(id, aRoom.lobby)
    }

    @Test
    fun `a connection that goes silent without closing is noticed and replaced`() {
        val s = server()
        val proxy = proxy(s)
        val a = session(proxy.port)
        val b = session(s.port)
        val id = a.hostLobby()
        b.joinLobby(id)

        val t0 = System.nanoTime()
        // New connections go nowhere until the silence has been noticed; otherwise the
        // reconnect is so quick that the moment A is offline can come and go unseen.
        proxy.target = 1
        proxy.freeze()
        a.await("A gives up on the silent link", timeoutMillis = 3_000) { it.link is Link.Offline }
        val noticed = (System.nanoTime() - t0) / 1e6
        val t1 = System.nanoTime()
        proxy.target = s.port
        a.await("A reseated", timeoutMillis = 3_000) { it.room?.seated == true }
        val recovered = (System.nanoTime() - t1) / 1e6
        println("silent link: noticed after %.0f ms, back in the seat %.0f ms after the way was open".format(noticed, recovered))

        // The server never saw the old connection close; the resume took the seat from it.
        a.type('Z')
        b.await("A's letter after recovery") { st -> st.room?.players?.firstOrNull { it.id == 1 }?.letters == "Z" }
        assertEquals(1, a.state.value.room!!.me)
    }

    @Test
    fun `a dropped player shows offline to the others only after a moment, and online again on return`() {
        val s = server()
        val proxy = proxy(s)
        val a = session(proxy.port)
        val b = session(s.port)
        val id = a.hostLobby()
        b.joinLobby(id)

        // Brief: reconnects well inside offlineAfterMillis, so B never sees A drop.
        val flickers = AtomicInteger()
        val watcher = Thread {
            runBlocking {
                withTimeoutOrNull(1_500) {
                    b.state.collect { st ->
                        if (st.room?.players?.firstOrNull { it.id == 1 }?.online == false) flickers.incrementAndGet()
                    }
                }
            }
        }.apply { start() }
        proxy.sever()
        a.await("A back") { it.room?.seated == true }
        watcher.join()
        assertEquals(0, flickers.get(), "a reconnect within a second should not show")

        // Long: the proxy refuses to reconnect A by pointing at nothing.
        proxy.target = 1
        proxy.sever()
        b.await("A shown offline") { st -> st.room?.players?.firstOrNull { it.id == 1 }?.online == false }
        proxy.target = s.port
        a.reconnectNow()
        b.await("A shown online again") { st -> st.room?.players?.firstOrNull { it.id == 1 }?.online == true }
    }

    @Test
    fun `a seat held too long is given up, and the phone rejoins the same lobby with its letters`() {
        val s = server(config.copy(graceMillis = 600))
        val a = session(s.port)
        val b = session(s.port)
        val id = a.hostLobby()
        b.joinLobby(id)
        a.typeAll("STOP")
        b.await("A's letters") { st -> st.room?.players?.any { it.id == 1 && it.letters == "STOP" } == true }

        a.stop()
        b.await("A's seat given up") { st -> st.room?.players?.none { it.id == 1 } == true }
        a.start()
        val room = a.await("A rejoined") { it.room?.seated == true && it.room!!.current }.room!!
        assertEquals(id, room.lobby)
        assertEquals("STOP", room.letters)
        assertNotNull(a.state.value.notice, "the player is told their seat timed out")
        b.await("A's letters back") { st -> st.room?.players?.any { it.letters == "STOP" } == true }
    }

    @Test
    fun `a restarted server has no lobbies, and the phones say so and go back to the list`() {
        val first = server()
        val proxy = proxy(first)
        val a = session(proxy.port)
        val id = a.hostLobby()

        val second = server()
        proxy.target = second.port
        first.stop()
        proxy.sever()

        val after = a.await("back to the list") { it.room == null && it.link is Link.Online }
        assertTrue(after.notice?.text?.contains(id) == true, "notice: ${after.notice}")
        a.host()
        assertNotEquals(id, a.await("hosting again") { it.room?.seated == true }.room!!.lobby)
    }

    @Test
    fun `a phone killed in the background takes its seat back when it starts again`() {
        val s = server()
        val store = MemoryStore()
        val a = session(s.port, store)
        val b = session(s.port)
        val id = a.hostLobby()
        b.joinLobby(id)
        a.typeAll("OPT")
        // The letters themselves, acknowledged: "current" alone is already true before the
        // typing has been taken in, and closing then would lose a race no real kill can,
        // since a phone saves each letter as it is typed.
        a.await("sent") { it.room?.letters == "OPT" && it.room!!.current }
        a.close()

        val again = session(s.port, store)
        val room = again.await("restored") { it.room?.seated == true && it.room!!.current }.room!!
        assertEquals(1, room.me)
        assertEquals("OPT", room.letters)
        again.type('S')
        b.await("new letter") { st -> st.room?.players?.firstOrNull { it.id == 1 }?.letters == "OPTS" }
    }

    @Test
    fun `leaving clears the seat and the letters, and the lobby closes behind the last one out`() {
        val s = server()
        val a = session(s.port)
        val watcher = session(s.port)
        val id = a.hostLobby()
        watcher.await("listed") { st -> st.lobbies.any { it.id == id } }
        a.typeAll("TOP")
        a.leave()
        val after = a.await("left") { it.room == null }
        assertFalse(after.joining)
        watcher.await("lobby gone from the list") { st -> st.lobbies.none { it.id == id } }
        a.host()
        assertEquals("", a.await("new lobby") { it.room?.seated == true }.room!!.letters)
    }

    @Test
    fun `hosting while the link is down happens when it comes back`() {
        val s = server()
        val proxy = proxy(s)
        proxy.target = 1
        val a = session(proxy.port)
        a.await("failing to connect") { it.link is Link.Offline }
        a.host()
        assertTrue(a.await("joining") { it.joining }.joining)
        proxy.target = s.port
        a.reconnectNow()
        a.await("hosted") { it.room?.seated == true }
    }

    // --- The server's defences, from a raw socket -------------------------------

    private class Raw : WebSocketListener() {
        val opened = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val code = AtomicInteger(-1)
        val messages = java.util.concurrent.LinkedBlockingQueue<String>()
        val failure = AtomicReference<Throwable?>()
        override fun onOpen(webSocket: WebSocket, response: Response) = opened.countDown()
        override fun onMessage(webSocket: WebSocket, text: String) { messages += text }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            this.code.set(code)
            webSocket.close(1000, null)
            closed.countDown()
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            failure.set(t)
            closed.countDown()
        }
    }

    private fun raw(port: Int, origin: String? = null): Pair<WebSocket, Raw> {
        val listener = Raw()
        val request = Request.Builder().url("ws://127.0.0.1:$port${Protocol.PATH}")
            .apply { if (origin != null) header("Origin", origin) }
            .build()
        val ws = http.newWebSocket(request, listener)
        cleanup += { ws.cancel() }
        return ws to listener
    }

    @Test
    fun `a browser page cannot connect`() {
        val s = server()
        val (_, l) = raw(s.port, origin = "https://evil.example")
        assertTrue(l.closed.await(3, TimeUnit.SECONDS))
        assertEquals(1008, l.code.get())
    }

    @Test
    fun `an oversized message closes the connection`() {
        val s = server()
        val (ws, l) = raw(s.port)
        assertTrue(l.opened.await(3, TimeUnit.SECONDS))
        ws.send("""{"t":"letters","seq":1,"letters":"${"A".repeat(Rules.MAX_FRAME_BYTES)}"}""")
        assertTrue(l.closed.await(3, TimeUnit.SECONDS))
        assertEquals(1009, l.code.get())
    }

    @Test
    fun `junk is answered with an error, and enough of it closes the connection`() {
        val s = server()
        val (ws, l) = raw(s.port)
        assertTrue(l.opened.await(3, TimeUnit.SECONDS))
        ws.send("not json")
        val reply = l.messages.poll(3, TimeUnit.SECONDS) ?: fail("no reply")
        assertTrue("bad_request" in reply, reply)
        ws.send("""{"t":"letters","seq":1,"letters":"lowercase"}""")
        assertTrue("bad_request" in (l.messages.poll(3, TimeUnit.SECONDS) ?: fail("no reply")))
        repeat(30) { ws.send("""{"t":"what"}""") }
        assertTrue(l.closed.await(3, TimeUnit.SECONDS))
        assertEquals(1008, l.code.get())
    }

    @Test
    fun `one address cannot hold every connection`() {
        val s = server(config.copy(maxConnectionsPerAddress = 2))
        val (_, one) = raw(s.port)
        val (_, two) = raw(s.port)
        assertTrue(one.opened.await(3, TimeUnit.SECONDS) && two.opened.await(3, TimeUnit.SECONDS))
        val (_, three) = raw(s.port)
        assertTrue(three.closed.await(3, TimeUnit.SECONDS))
        assertEquals(1013, three.code.get())
    }

    @Test
    fun `a change the rate limit refused is sent again, so the server does not stay behind`() {
        val s = server(config.copy(messagesPerSecond = 2.0))
        val a = session(s.port)
        val b = session(s.port)
        val id = a.hostLobby()
        b.joinLobby(id)
        // Far faster than two a second with a burst of four: most of these are refused.
        a.typeAll("TOPSTOPS")
        val room = b.await("A's letters, in the end", timeoutMillis = 10_000) { st ->
            st.room?.players?.firstOrNull { it.id == 1 }?.letters == "TOPSTOPS"
        }.room!!
        assertEquals("TOPSTOPS", room.letters.ifEmpty { room.players.first { it.id == 1 }.letters })
        a.await("A's words current") { it.room?.current == true }
    }

    @Test
    fun `a full word list - far bigger than anything a phone may send - reaches the phones`() {
        // Every three-letter string over A-H: 512 "words", more than one update carries.
        val letters = "ABCDEFGH"
        val many = Lexicon.of(*letters.flatMap { x -> letters.flatMap { y -> letters.map { z -> "$x$y$z" } } }.toTypedArray())
        val s = SpellServer(config, many).start().also { cleanup += { it.stop() } }
        val a = session(s.port)
        a.hostLobby()
        a.setLength(3)
        a.typeAll(letters)
        val room = a.await("the full list") { it.room?.current == true && it.room!!.length == 3 && it.room!!.total == 512 }.room!!
        assertEquals(Rules.MAX_WORDS, room.words.size)
        assertEquals("AAA", room.words.first())
    }

    @Test
    fun `a flood is rate limited`() {
        val s = server()
        val (ws, l) = raw(s.port)
        assertTrue(l.opened.await(3, TimeUnit.SECONDS))
        repeat(100) { ws.send("""{"t":"ping","at":$it}""") }
        // A flood that keeps going is cut off, and told why before it is.
        assertTrue(l.closed.await(3, TimeUnit.SECONDS))
        assertEquals(1008, l.code.get())
        val replies = generateSequence { l.messages.poll() }.toList()
        assertTrue(replies.any { "rate_limited" in it }, "no rate limiting in ${replies.size} replies")
    }

    // --- Jumble -------------------------------------------------------------

    private fun jumble(port: Int): JumbleSession =
        JumbleSession("ws://127.0.0.1:$port", http, timing).also {
            cleanup += { it.close() }
            it.start()
        }

    private fun JumbleSession.await(what: String, timeoutMillis: Long = 5_000, predicate: (JumbleState) -> Boolean): JumbleState =
        runBlocking { withTimeoutOrNull(timeoutMillis) { state.first(predicate) } }
            ?: fail("timed out waiting for $what; last state: ${state.value}")

    @Test
    fun `jumble - every word using all the letters comes back, and a backspace is answered at once`() {
        val s = server()
        val j = jumble(s.port)
        j.await("connected") { it.link is Link.Online }
        "PTO".forEach { j.type(it) }
        assertEquals(listOf("OPT", "POT", "TOP"), j.await("OPT, POT, TOP") { it.letters == "PTO" && it.current }.words)

        j.type('S')
        assertEquals(listOf("STOP"), j.await("STOP") { it.letters == "PTOS" && it.current }.words)
        j.type('S')
        val none = j.await("nothing from PTOSS") { it.letters == "PTOSS" && it.current }
        assertEquals(0, none.total)

        // PTOS was answered already, so the server need not be asked again.
        s.stop()
        j.backspace()
        val back = j.await("PTOS from the phone's own copy") { it.letters == "PTOS" }
        assertTrue(back.current)
        assertEquals(listOf("STOP"), back.words)
    }

    @Test
    fun `jumble - letters typed while the link is down are answered when it is back`() {
        val s = server()
        val proxy = proxy(s)
        val j = jumble(proxy.port)
        j.await("connected") { it.link is Link.Online }

        proxy.target = 1
        proxy.sever()
        j.await("offline") { it.link is Link.Offline }
        "TOOT".forEach { j.type(it) }
        val waiting = j.await("typed while down") { it.letters == "TOOT" }
        assertFalse(waiting.current)

        proxy.target = s.port
        assertEquals(listOf("TOOT"), j.await("TOOT once back") { it.letters == "TOOT" && it.current }.words)
    }

    @Test
    fun `the health check answers`() {
        val s = server()
        val response = http.newCall(Request.Builder().url("http://127.0.0.1:${s.port}/healthz").build()).execute()
        response.use {
            assertEquals(200, it.code)
            assertEquals("ok", it.body!!.string())
        }
    }

    private class MemoryStore : SessionStore {
        @Volatile private var saved: SessionStore.Saved? = null
        override fun load() = saved
        override fun save(saved: SessionStore.Saved) { this.saved = saved }
        override fun clear() { saved = null }
    }
}
