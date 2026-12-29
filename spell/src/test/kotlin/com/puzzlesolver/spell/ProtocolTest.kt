package com.puzzlesolver.spell

import kotlinx.serialization.SerializationException
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolTest {

    @Test
    fun `every client message survives the wire`() {
        val messages = listOf(
            ClientMessage.Browse(),
            ClientMessage.Solve,
            ClientMessage.Host(),
            ClientMessage.Host(GameMode.ONE_AND_DONE),
            ClientMessage.Host(GameMode.TIC_TAC_TOE),
            ClientMessage.Host(GameMode.LEVELS_6_PLUS),
            ClientMessage.SetSaved(4, listOf("DAB", "COT")),
            ClientMessage.Join("KQZT"),
            ClientMessage.Resume("KQZT", 3, "A".repeat(Token.LENGTH)),
            ClientMessage.Leave,
            ClientMessage.SetLetters(7, "TOP"),
            ClientMessage.SetLength(8, 6),
            ClientMessage.Ping(123456789L),
            ClientMessage.Jumble("TTEELR"),
            ClientMessage.Browse(Game.SEQUENCE),
            ClientMessage.Host(GameMode.SEQUENCE),
            ClientMessage.SetSlot(9, 23, 42),
            ClientMessage.SetSlot(10, 0, null),
            ClientMessage.SetCount(11, 7),
            ClientMessage.SetCount(12, null),
            ClientMessage.ResetBoard(13),
            ClientMessage.Browse(Game.JIGSAW),
            ClientMessage.Host(GameMode.JIGSAW),
            ClientMessage.SetRegion(14, JigsawBoard.BOX, "WW./.WB"),
            ClientMessage.SetRegion(15, JigsawBoard.RIGHT, ""),
            ClientMessage.SetRegion(16, JigsawBoard.LEFT, null),
            ClientMessage.Browse(Game.INSIDE_OUT),
            ClientMessage.Host(GameMode.INSIDE_OUT),
            ClientMessage.SetInsideOutPlayers(17, 4),
            ClientMessage.SetRings(18, 7, "BG-.N"),
            ClientMessage.SetColour(19, "O"),
            ClientMessage.SetColour(20, null),
            ClientMessage.Browse(Game.UNDERCOVER),
            ClientMessage.Host(GameMode.UNDERCOVER),
            ClientMessage.SetUndercover(21, UndercoverResult("RG.B.RB", listOf(3), listOf(listOf(6)), UndercoverFit.TURNED)),
            ClientMessage.SetUndercover(22, null),
        )
        for (m in messages) assertEquals(m, Protocol.decodeClient(Protocol.encode(m)))
    }

    @Test
    fun `a jigsaw region is rows of one length, of the room's colours, within the limit`() {
        val good = listOf(
            "", "W", "WW./.WB", "WYORKPB", ".......",
            List(JigsawBoard.MAX_SIDE) { "B".repeat(JigsawBoard.MAX_SIDE) }.joinToString("/"),
        )
        for (g in good) {
            assertTrue(JigsawBoard.isValid(g), g)
            assertNull(ClientMessage.SetRegion(1, JigsawBoard.BOX, g).problem(), g)
        }
        val bad = listOf(
            "WW/W", // ragged
            "/", "W/", "//", // an empty row
            "G", // green is the box, never a piece
            "w", "X", "W W",
            "B".repeat(JigsawBoard.MAX_SIDE + 1),
            List(JigsawBoard.MAX_SIDE + 1) { "B" }.joinToString("/"),
        )
        for (g in bad) {
            assertTrue(!JigsawBoard.isValid(g), g)
            assertNotNull(ClientMessage.SetRegion(1, JigsawBoard.BOX, g).problem(), g)
        }
        assertNull(ClientMessage.SetRegion(1, JigsawBoard.RIGHT, null).problem())
        assertNotNull(ClientMessage.SetRegion(1, JigsawBoard.REGIONS, "W").problem())
        assertNotNull(ClientMessage.SetRegion(1, -1, "W").problem())
        assertNotNull(ClientMessage.SetRegion(-1, 0, "W").problem())
        assertEquals(listOf("WW.", ".WB"), JigsawBoard.rows("WW./.WB"))
        assertEquals(emptyList(), JigsawBoard.rows(""))
    }

    @Test
    fun `the largest jigsaw region fits in a frame the server reads`() {
        val full = List(JigsawBoard.MAX_SIDE) { "W".repeat(JigsawBoard.MAX_SIDE) }.joinToString("/")
        val text = Protocol.encode(ClientMessage.SetRegion(Long.MAX_VALUE, JigsawBoard.RIGHT, full))
        assertTrue(text.toByteArray().size <= Rules.MAX_FRAME_BYTES, "${text.length} bytes")
    }

    @Test
    fun `every server message survives the wire`() {
        val messages = listOf(
            ServerMessage.Lobbies(listOf(LobbySummary("KQZT", 2, 5), LobbySummary("BCDF", 1, 3, GameMode.ONE_AND_DONE), LobbySummary("CDFG", 2, 4, GameMode.TIC_TAC_TOE), LobbySummary("DFGH", 3, 6, GameMode.LEVELS_6_PLUS))),
            ServerMessage.State(
                "BCDF", 2, 3, listOf(PlayerState(2, "FIN", true, 1)), listOf("FIN"), 1,
                word = "FIN", mode = GameMode.ONE_AND_DONE, host = 2, saved = listOf("DAB", "COT"), solved = true,
            ),
            ServerMessage.Joined("KQZT", 2, "b".repeat(Token.LENGTH), 41),
            ServerMessage.State(
                "KQZT", 9, 3,
                listOf(PlayerState(1, "T", true, 3), PlayerState(2, "OP", false, 0)),
                listOf("TOP", "POT"), 7, word = "TOP",
            ),
            ServerMessage.State(
                "GHJK", 4, 5, listOf(PlayerState(1, "", true, 6)), emptyList(), 0,
                mode = GameMode.SEQUENCE, host = 1,
                slots = List(SequenceBoard.SLOTS) { if (it % 5 == 0) it * 4 else null }, counted = 20,
            ),
            ServerMessage.State(
                "HJKL", 6, 5, listOf(PlayerState(1, "", true, 2), PlayerState(3, "", true, 1)), emptyList(), 0,
                mode = GameMode.JIGSAW, host = 1,
                regions = listOf("WW./.WB", null, ""), regionBy = listOf(3, null, 1),
            ),
            ServerMessage.Left,
            ServerMessage.Error(ErrorCode.LOBBY_FULL, "full"),
            ServerMessage.Pong(5),
            ServerMessage.Jumbled("TTEELR", listOf("LETTER"), 1),
            ServerMessage.Jumbled("XQ", emptyList(), 0),
        )
        for (m in messages) assertEquals(m, Protocol.decodeServer(Protocol.encode(m)))
    }

    @Test
    fun `the tag is short and the payload is plain`() {
        assertEquals("""{"t":"letters","seq":7,"letters":"TOP"}""", Protocol.encode(ClientMessage.SetLetters(7, "TOP")))
        assertEquals("""{"t":"browse","game":"spellinator"}""", Protocol.encode(ClientMessage.Browse()))
        assertEquals("""{"t":"slot","seq":3,"slot":5,"value":12}""", Protocol.encode(ClientMessage.SetSlot(3, 5, 12)))
    }

    @Test
    fun `a browse from a phone that predates Sequence asks for Spellinator's lobbies`() {
        assertEquals(ClientMessage.Browse(Game.SPELLINATOR), Protocol.decodeClient("""{"t":"browse"}"""))
        assertEquals(ClientMessage.Browse(Game.SEQUENCE), Protocol.decodeClient("""{"t":"browse","game":"sequence"}"""))
        assertEquals(Game.SEQUENCE, GameMode.SEQUENCE.game)
        assertEquals(Game.JIGSAW, GameMode.JIGSAW.game)
        assertEquals(Game.MINES, GameMode.MINES.game)
        assertEquals(Game.LINK, GameMode.LINK.game)
        assertEquals(Game.SPOT, GameMode.SPOT.game)
        assertEquals(Game.INSIDE_OUT, GameMode.INSIDE_OUT.game)
        assertEquals(Game.UNDERCOVER, GameMode.UNDERCOVER.game)
        val boards = setOf(GameMode.SEQUENCE, GameMode.JIGSAW, GameMode.MINES, GameMode.LINK, GameMode.SPOT, GameMode.INSIDE_OUT, GameMode.UNDERCOVER)
        assertTrue(GameMode.entries.filter { it !in boards }.all { it.game == Game.SPELLINATOR })
    }

    @Test
    fun `sequence messages must name a real slot, a two-digit number and a count in range`() {
        // Four walls of seven.
        assertEquals(4, SequenceBoard.ROWS)
        assertEquals(7, SequenceBoard.COLUMNS)
        assertNull(ClientMessage.SetSlot(1, 27, 5).problem())
        assertNotNull(ClientMessage.SetSlot(1, 28, 5).problem())
        val good = listOf(
            ClientMessage.SetSlot(1, 0, 0),
            ClientMessage.SetSlot(1, SequenceBoard.SLOTS - 1, 99),
            ClientMessage.SetSlot(1, 7, null),
            ClientMessage.SetCount(1, null),
            ClientMessage.SetCount(1, 0),
            ClientMessage.SetCount(1, 100),
            ClientMessage.ResetBoard(1),
        )
        for (m in good) assertNull(m.problem(), m.toString())
        val bad = listOf(
            ClientMessage.SetSlot(1, -1, 5),
            ClientMessage.SetSlot(1, SequenceBoard.SLOTS, 5),
            ClientMessage.SetSlot(1, 3, 100),
            ClientMessage.SetSlot(1, 3, -1),
            ClientMessage.SetSlot(-1, 3, 5),
            ClientMessage.SetCount(1, -1),
            ClientMessage.SetCount(1, 101),
            ClientMessage.ResetBoard(-1),
        )
        for (m in bad) assertNotNull(m.problem(), m.toString())
    }

    @Test
    fun `the count steps up through the numbers, lowest first, ties together, and past the last`() {
        val slots = MutableList<Int?>(SequenceBoard.SLOTS) { null }
        assertNull(SequenceBoard.next(slots, null), "nothing to count on an empty board")
        slots[0] = 12
        slots[7] = 3
        slots[13] = 40
        slots[20] = 12
        val steps = generateSequence(SequenceBoard.next(slots, null)) { at ->
            SequenceBoard.next(slots, at).takeIf { it != at }
        }.toList()
        assertEquals(listOf(3, 12, 40, 41), steps)
        assertTrue(SequenceBoard.finished(slots, 41))
        assertTrue(!SequenceBoard.finished(slots, 40))
        // And back down again, to not started.
        assertEquals(40, SequenceBoard.previous(slots, 41))
        assertEquals(12, SequenceBoard.previous(slots, 40))
        assertEquals(3, SequenceBoard.previous(slots, 12))
        assertNull(SequenceBoard.previous(slots, 3))
        // A number typed below the count mid-way is shaded; one above it is still to come.
        slots[1] = 5
        slots[2] = 20
        assertEquals(20, SequenceBoard.next(slots, 12))
        // A number past the end of a finished count brings it back to life.
        slots[3] = 99
        assertEquals(99, SequenceBoard.next(slots, 41))
        assertEquals(100, SequenceBoard.next(slots, 99))
    }

    @Test
    fun `a state from a server that predates the held word reads as having none`() {
        val old = """{"t":"state","lobby":"KQZT","rev":1,"length":3,"players":[],"words":["OOP"],"total":1}"""
        assertNull((Protocol.decodeServer(old) as ServerMessage.State).word)
        assertEquals(false, (Protocol.decodeServer(old) as ServerMessage.State).solved)
    }

    @Test
    fun `hosting from an app that predates modes, or naming a mode this side does not know, means classic`() {
        assertEquals(ClientMessage.Host(GameMode.CLASSIC), Protocol.decodeClient("""{"t":"host"}"""))
        assertEquals(ClientMessage.Host(GameMode.CLASSIC), Protocol.decodeClient("""{"t":"host","mode":"chess"}"""))
        assertEquals(
            ClientMessage.Host(GameMode.ONE_AND_DONE),
            Protocol.decodeClient("""{"t":"host","mode":"one_and_done"}"""),
        )
    }

    @Test
    fun `saved words must be words that use no letter twice, three at most`() {
        assertNull(ClientMessage.SetSaved(1, emptyList()).problem())
        assertNull(ClientMessage.SetSaved(1, listOf("DAB", "COT", "FIN")).problem())
        for (bad in listOf(
            listOf("DAB", "COT", "FIN", "JUG"), // four
            listOf("BOOK"), // O twice in one word
            listOf("DAB", "BOT"), // B in both
            listOf("dab"),
            listOf("DA"),
            listOf("DAB1"),
        )) {
            assertNotNull(ClientMessage.SetSaved(1, bad).problem(), bad.toString())
        }
        assertNotNull(ClientMessage.SetSaved(-1, emptyList()).problem())
    }

    @Test
    fun `unknown fields are ignored so either side can grow`() {
        assertEquals(
            ClientMessage.Join("KQZT"),
            Protocol.decodeClient("""{"t":"join","lobby":"KQZT","extra":1}"""),
        )
    }

    @Test
    fun `junk is refused at decode`() {
        for (text in listOf("", "{", "[]", """{"t":"nope"}""", """{"lobby":"KQZT"}""", """{"t":"join"}""")) {
            assertFailsWith<SerializationException>(text) { Protocol.decodeClient(text) }
        }
    }

    @Test
    fun `well-formed but out of range is caught by problem()`() {
        val bad = listOf(
            ClientMessage.Join("ABCD"), // vowels are never in a code
            ClientMessage.Join("KQZ"),
            ClientMessage.Join("kqzt"),
            ClientMessage.Resume("KQZT", 0, "A".repeat(Token.LENGTH)),
            ClientMessage.Resume("KQZT", 6, "A".repeat(Token.LENGTH)),
            ClientMessage.Resume("KQZT", 1, "short"),
            ClientMessage.Resume("KQZT", 1, "A".repeat(Token.LENGTH - 1) + "="),
            ClientMessage.SetLetters(1, "top"),
            ClientMessage.SetLetters(1, "T O"),
            ClientMessage.SetLetters(1, "É"),
            ClientMessage.SetLetters(1, "A".repeat(Rules.MAX_LETTERS + 1)),
            ClientMessage.SetLetters(-1, "TOP"),
            ClientMessage.SetLength(1, 2),
            ClientMessage.SetLength(1, 9),
            ClientMessage.Jumble("listen"),
            ClientMessage.Jumble("LIST N"),
            ClientMessage.Jumble("A".repeat(Rules.MAX_LETTERS + 1)),
        )
        for (m in bad) assertNotNull(m.problem(), m.toString())

        val good = listOf(
            ClientMessage.Join("KQZT"),
            ClientMessage.SetLetters(0, ""),
            ClientMessage.SetLetters(1, "A".repeat(Rules.MAX_LETTERS)),
            ClientMessage.SetLength(1, 3),
            ClientMessage.SetLength(1, 8),
            ClientMessage.Jumble(""),
            ClientMessage.Jumble("A".repeat(Rules.MAX_LETTERS)),
        )
        for (m in good) assertNull(m.problem(), m.toString())
    }

    @Test
    fun `an update carrying the most words still fits comfortably in a few packets`() {
        val state = ServerMessage.State(
            "KQZT", 1, 8,
            (1..5).map { PlayerState(it, "A".repeat(Rules.MAX_LETTERS), true, Long.MAX_VALUE) },
            List(Rules.MAX_WORDS) { "ABCDEFGH" }, 40_000,
        )
        val bytes = Protocol.encode(state).length
        // Four packets at a typical 1,400-byte MTU. The board games' empty fields ride along.
        assertTrue(bytes < 5_200, "a full update is $bytes bytes")
    }

    @Test
    fun `link messages carry a board of whole rows, a plan for seated players, and a step`() {
        val wall = listOf("RGB.P?Y", "RGB.PPY", "RGB.PPY").joinToString("/")
        assertTrue(LinkBoard.isValid(wall))
        assertNull(ClientMessage.SetLinkBoard(1, wall).problem())
        assertNull(ClientMessage.SetLinkBoard(1, null).problem())
        assertNotNull(ClientMessage.SetLinkBoard(1, "RGB/RG").problem(), "rows the same length")
        assertNotNull(ClientMessage.SetLinkBoard(1, wall.replace('P', 'W')).problem(), "five colours")
        val plan = LinkPlan(4, listOf(1, 3), listOf(LinkTurn(0, 1, 3)), "two")
        assertNull(ClientMessage.SetLinkPlan(1, plan).problem())
        assertNotNull(ClientMessage.SetLinkPlan(1, plan.copy(turns = listOf(LinkTurn(0, 1, 2)))).problem(), "a player not in the plan")
        assertNotNull(ClientMessage.SetLinkPlan(1, plan.copy(players = listOf(1, 1))).problem(), "a player twice")
        assertNotNull(ClientMessage.SetLinkPlan(1, plan.copy(turns = listOf(LinkTurn(-1, 1, 1)))).problem())
        assertNull(ClientMessage.SetLinkStep(1, 0).problem())
        assertNotNull(ClientMessage.SetLinkStep(1, -1).problem())
        val message = ClientMessage.SetLinkPlan(2, plan)
        assertEquals(message, Protocol.decodeClient(Protocol.encode(message)))
    }

    @Test
    fun `an undercover answer names buttons on its own wall, and the biggest fits in one message`() {
        val good = UndercoverResult("RG..RG/BB..BB", listOf(0, 1, 6), listOf(listOf(4, 5, 10)))
        assertNull(ClientMessage.SetUndercover(1, good).problem())
        assertNull(ClientMessage.SetUndercover(1, good.copy(shape = emptyList(), finds = emptyList(), total = 0)).problem(), "no shape seen")
        assertNotNull(ClientMessage.SetUndercover(1, good.copy(board = "RG/R")).problem(), "rows the same length")
        assertNotNull(ClientMessage.SetUndercover(1, good.copy(board = good.board.replace('R', 'W'))).problem(), "five colours")
        assertNotNull(ClientMessage.SetUndercover(1, good.copy(shape = listOf(0, 1, 12))).problem(), "off the wall")
        assertNotNull(ClientMessage.SetUndercover(1, good.copy(finds = listOf(listOf(4, 5)))).problem(), "a find is the whole shape")
        assertNotNull(ClientMessage.SetUndercover(1, good.copy(total = 0)).problem())

        val cells = List(UndercoverBoard.MAX_SHAPE) { 610 + it }
        val biggest = UndercoverResult(
            List(9) { "R".repeat(70) }.joinToString("/"), cells, List(UndercoverBoard.MAX_FINDS) { cells }, UndercoverFit.TURNED, 100,
        )
        val message = ClientMessage.SetUndercover(1_000_000, biggest)
        assertNull(message.problem())
        val bytes = Protocol.encode(message).length
        assertTrue(bytes <= Rules.MAX_FRAME_BYTES, "$bytes bytes")
    }

    @Test
    fun `inside out messages name a real display, five bands of the room's colours, and two to five players`() {
        for (n in InsideOutBoard.PLAYERS) assertNull(ClientMessage.SetInsideOutPlayers(1, n).problem())
        assertNotNull(ClientMessage.SetInsideOutPlayers(1, 1).problem(), "two at least")
        assertNotNull(ClientMessage.SetInsideOutPlayers(1, 6).problem(), "five at most")
        assertNull(ClientMessage.SetRings(1, 0, "BGOPN").problem())
        assertNull(ClientMessage.SetRings(1, InsideOutBoard.DISPLAYS - 1, "..-B.").problem())
        assertNotNull(ClientMessage.SetRings(1, InsideOutBoard.DISPLAYS, "BBBBB").problem(), "eight displays")
        assertNotNull(ClientMessage.SetRings(1, 0, "BBBB").problem(), "five bands")
        assertNotNull(ClientMessage.SetRings(1, 0, "BBBBR").problem(), "red is G")
        assertNull(ClientMessage.SetColour(1, "N").problem())
        assertNotNull(ClientMessage.SetColour(1, "BG").problem())
        assertNotNull(ClientMessage.SetColour(1, ".").problem())
        assertEquals("BO", InsideOutBoard.pool(2), "blue, orange")
        assertEquals("BOP", InsideOutBoard.pool(3), "and pink")
        assertEquals("BOPGN", InsideOutBoard.pool(5))
        assertEquals("BG..B", InsideOutBoard.within("BGOPB", "BG"))
        assertTrue(InsideOutBoard.complete(List(InsideOutBoard.DISPLAYS) { "BG-GB" }))
        // Bands left unset are ones the round does not use; a display is in once any band is set.
        assertTrue(InsideOutBoard.complete(List(InsideOutBoard.DISPLAYS) { if (it == 3) "BG..." else "BBBBB" }))
        assertTrue(InsideOutBoard.complete(List(InsideOutBoard.DISPLAYS) { if (it == 3) "-...." else "BBBBB" }))
        assertTrue(!InsideOutBoard.complete(List(InsideOutBoard.DISPLAYS) { if (it == 3) InsideOutBoard.EMPTY else "BBBBB" }))
        assertTrue(!InsideOutBoard.isSet(InsideOutBoard.EMPTY))
        // A state from a server that predates colours reads as nobody having said.
        val old = Protocol.decodeServer(
            "{\"t\":\"state\",\"lobby\":\"KQZT\",\"rev\":1,\"length\":5,\"players\":[{\"id\":1,\"letters\":\"\",\"online\":true,\"ack\":0}],\"words\":[],\"total\":0}",
        ) as ServerMessage.State
        assertNull(old.players[0].colour)
        assertEquals(0, old.ioPlayers)
    }

    @Test
    fun `mines messages name a real button, a colour the wall has, and a budget of at least one`() {
        val wall = List(MinesBoard.ROWS) { if (it == 2) "GWBR#." else "......" }.joinToString("/")
        assertTrue(MinesBoard.isValid(wall))
        assertNull(ClientMessage.SetMinesBoard(1, wall).problem())
        assertNull(ClientMessage.SetMinesBoard(1, null).problem())
        assertNotNull(ClientMessage.SetMinesBoard(1, "GW/B.").problem(), "seven rows")
        assertNotNull(ClientMessage.SetMinesBoard(1, wall.replace('B', 'X')).problem(), "no magenta on the wall")
        for (kind in "WBR.") assertNull(ClientMessage.SetMinesCell(1, 3, 2, kind.toString()).problem())
        assertNotNull(ClientMessage.SetMinesCell(1, 3, 2, "X").problem(), "a tap never makes magenta")
        assertNotNull(ClientMessage.SetMinesCell(1, 3, 2, "G").problem(), "nor a green")
        assertNotNull(ClientMessage.SetMinesCell(1, 3, MinesBoard.ROWS, "W").problem())
        assertNull(ClientMessage.SetBudget(1, 1).problem())
        assertNull(ClientMessage.SetBudget(1, null).problem())
        assertNotNull(ClientMessage.SetBudget(1, 0).problem())
        assertNull(ClientMessage.SetMinesPlan(1, MinesPlan(3, listOf(listOf(0, 9), listOf(4)))).problem())
        assertNotNull(ClientMessage.SetMinesPlan(1, MinesPlan(3, listOf(listOf(-1)))).problem())
        assertEquals("GBBR#.", MinesBoard.with(wall, 1, 2, 'B').split('/')[2])
        assertEquals('G', MinesBoard.at(MinesBoard.with(wall, 0, 2, 'W'), 0, 2), "the green stays")
        assertEquals(listOf('W', 'B', 'R', '.', 'W'), listOf('.', 'W', 'B', 'R', '#').map { MinesBoard.next(it) })
        val plan = ClientMessage.SetMinesPlan(2, MinesPlan(5, listOf(listOf(1), listOf(9)), "x", within = false))
        assertEquals(plan, Protocol.decodeClient(Protocol.encode(plan)))
    }

    @Test
    fun `spot messages carry a count, and an answer of boxes on the screen`() {
        val result = SpotResult(
            "20261124-190926",
            listOf(
                SpotPhoto(listOf(0.034f, 0.239f, 0.084f, 0.365f)),
                SpotPhoto(listOf(0.948f, 0.468f, 0.975f, 0.505f), faint = true),
                SpotPhoto(note = SpotBoard.BLANK),
            ),
        )
        assertTrue(SpotBoard.isValid(result))
        assertNull(ClientMessage.SetSpotResult(1, result).problem())
        assertNull(ClientMessage.SetSpotResult(1, null).problem())
        assertNull(ClientMessage.SetSpotTaken(1, 0).problem())
        assertNull(ClientMessage.SetSpotTaken(1, SpotBoard.PHOTOS).problem())
        assertNotNull(ClientMessage.SetSpotTaken(1, SpotBoard.PHOTOS + 1).problem())
        assertNotNull(ClientMessage.SetSpotTaken(1, -1).problem())
        fun bad(r: SpotResult, why: String) = assertNotNull(ClientMessage.SetSpotResult(1, r).problem(), why)
        bad(result.copy(round = ""), "a round has a name")
        bad(result.copy(round = "../etc"), "a name that is safe in a path")
        bad(result.copy(round = "x".repeat(33)), "a short name")
        bad(result.copy(photos = emptyList()), "a photo at least")
        bad(result.copy(photos = List(SpotBoard.PHOTOS + 1) { SpotPhoto() }), "seven at most")
        bad(result.copy(photos = listOf(SpotPhoto(listOf(0.5f, 0.5f, 0.4f, 0.6f)))), "left of right")
        bad(result.copy(photos = listOf(SpotPhoto(listOf(0f, 0f, 1.2f, 1f)))), "on the screen")
        bad(result.copy(photos = listOf(SpotPhoto(listOf(0f, 0f, 1f)))), "four sides")
        bad(result.copy(photos = listOf(SpotPhoto(note = "gone"))), "a known reason")
        bad(result.copy(photos = listOf(SpotPhoto(crop = listOf(0.5f, 0.5f, 0.4f, 0.6f)))), "a crop is a rectangle too")
        bad(result.copy(aspect = 9f), "a screen, not a strip")
        assertNull(ClientMessage.SetSpotResult(1, result.copy(aspect = 1.78f, photos = listOf(SpotPhoto(listOf(0.1f, 0.1f, 0.2f, 0.2f), crop = listOf(0f, 0f, 0.3f, 0.3f))))).problem())
        // The background is the picture after the last photo's crop.
        assertTrue(SpotBoard.isPicture(SpotBoard.BACKGROUND))
        assertTrue(!SpotBoard.isPicture(SpotBoard.PICTURES))
        assertTrue(SpotBoard.isJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
        assertTrue(SpotBoard.isWebp("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.US_ASCII)))
        assertTrue(!SpotBoard.isImage("GIF89a......".toByteArray(Charsets.US_ASCII)))
        val message = ClientMessage.SetSpotResult(2, result)
        assertEquals(message, Protocol.decodeClient(Protocol.encode(message)))
        assertEquals(ClientMessage.SetSpotTaken(3, 4), Protocol.decodeClient(Protocol.encode(ClientMessage.SetSpotTaken(3, 4))))
    }

    @Test
    fun `the largest spot answer fits in a frame the server reads`() {
        // Boxes and crops to the thousandth, as the app sends them, and every photo faint and
        // noted: more than a real answer ever carries.
        val rect = listOf(0.999f, 0.999f, 0.999f, 0.999f)
        val photo = SpotPhoto(rect, faint = true, note = SpotBoard.UNLINED, crop = rect)
        val result = SpotResult("x".repeat(32), List(SpotBoard.PHOTOS) { photo }, aspect = 1.7777778f)
        val text = Protocol.encode(ClientMessage.SetSpotResult(Long.MAX_VALUE, result))
        assertTrue(text.toByteArray().size <= Rules.MAX_FRAME_BYTES, "${text.length} bytes")
    }

    @Test
    fun `tokens compare equal only when equal`() {
        val t = "abcdefghijklmnopqrstuv"
        assertTrue(Token.matches(t, t))
        assertTrue(!Token.matches(t, t.replaceFirst('a', 'b')))
        assertTrue(!Token.matches(t, t.dropLast(1)))
    }
}
