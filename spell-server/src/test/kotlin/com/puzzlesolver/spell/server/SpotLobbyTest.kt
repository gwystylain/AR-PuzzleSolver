package com.puzzlesolver.spell.server

import com.puzzlesolver.spell.ClientMessage
import com.puzzlesolver.spell.ErrorCode
import com.puzzlesolver.spell.Game
import com.puzzlesolver.spell.GameMode
import com.puzzlesolver.spell.Lexicon
import com.puzzlesolver.spell.Protocol
import com.puzzlesolver.spell.ServerMessage
import com.puzzlesolver.spell.SpotBoard
import com.puzzlesolver.spell.SpotPhoto
import com.puzzlesolver.spell.SpotResult
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A Spot lobby: the host's count of photos kept, the host's answer once they are compared,
 * and the pictures that go with it -- which come over HTTP, so are put and fetched here
 * directly, by seat and token, as the server's routes do.
 */
class SpotLobbyTest {

    private class FakePeer : Peer {
        val received = mutableListOf<ServerMessage>()
        override fun send(text: String) {
            received += Protocol.decodeServer(text)
        }
        override fun close(code: Short, reason: String) = Unit
        fun state(): ServerMessage.State = received.filterIsInstance<ServerMessage.State>().last()
        fun joined(): ServerMessage.Joined = received.filterIsInstance<ServerMessage.Joined>().last()
        fun lobbies(): List<String> = received.filterIsInstance<ServerMessage.Lobbies>().last().lobbies.map { it.id }
        fun lastError(): String? = (received.lastOrNull() as? ServerMessage.Error)?.code
    }

    private fun manager(maxPictureBytes: Long = ServerConfig().maxPictureBytes) = LobbyManager(
        Lexicon.of("TOP"),
        ServerConfig(graceMillis = 60_000, maxPictureBytes = maxPictureBytes),
        clock = { 1_000_000L },
    )

    private var lobbies = manager()

    private fun FakePeer.say(m: ClientMessage) = lobbies.onMessage(this, m)

    private fun room(): Pair<FakePeer, FakePeer> {
        val p1 = FakePeer().apply { say(ClientMessage.Host(GameMode.SPOT)) }
        val p2 = FakePeer().apply { say(ClientMessage.Join(p1.state().lobby)) }
        return p1 to p2
    }

    private fun result(round: String = "r1") = SpotResult(
        round,
        listOf(SpotPhoto(listOf(0.1f, 0.2f, 0.3f, 0.4f)), SpotPhoto(note = SpotBoard.BLANK), SpotPhoto(listOf(0f, 0f, 1f, 1f), faint = true)),
    )

    private fun jpeg(size: Int = 100, fill: Int = 0) = ByteArray(size) { fill.toByte() }.apply {
        this[0] = 0xFF.toByte(); this[1] = 0xD8.toByte(); this[2] = 0xFF.toByte()
    }

    private fun FakePeer.put(round: String, photo: Int, bytes: ByteArray = jpeg()) =
        lobbies.putPicture(state().lobby, joined().player, joined().token, round, photo, bytes)

    private fun FakePeer.get(round: String, photo: Int) =
        lobbies.picture(state().lobby, joined().player, joined().token, round, photo)

    @Test
    fun `spot lobbies are listed only to phones browsing for them`() {
        val words = FakePeer().apply { say(ClientMessage.Browse()) }
        val spot = FakePeer().apply { say(ClientMessage.Browse(Game.SPOT)) }
        val link = FakePeer().apply { say(ClientMessage.Browse(Game.LINK)) }
        val (p1, _) = room()
        assertEquals(listOf(p1.state().lobby), spot.lobbies())
        assertTrue(words.received.filterIsInstance<ServerMessage.Lobbies>().all { it.lobbies.isEmpty() })
        assertTrue(link.received.filterIsInstance<ServerMessage.Lobbies>().all { it.lobbies.isEmpty() })
        assertEquals(GameMode.SPOT, p1.state().mode)
        assertNull(p1.state().spotResult)
        assertEquals(0, p1.state().spotTaken)
        assertTrue(p1.state().words.isEmpty(), "no words looked for in a Spot lobby")
    }

    @Test
    fun `only the host counts the photos and sends the answer`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetSpotTaken(1, 3))
        assertEquals(3, p2.state().spotTaken)
        p2.say(ClientMessage.SetSpotTaken(1, 5))
        assertEquals(ErrorCode.NOT_HOST, p2.lastError())
        p2.say(ClientMessage.SetSpotResult(2, result()))
        assertEquals(ErrorCode.NOT_HOST, p2.lastError())
        assertEquals(3, p1.state().spotTaken)
        assertNull(p1.state().spotResult)

        p1.say(ClientMessage.SetSpotResult(2, result()))
        assertEquals(result(), p2.state().spotResult)
        assertEquals(3, p2.state().spotTaken, "the photos compared")
        // A late copy of an earlier change is dropped.
        p1.say(ClientMessage.SetSpotTaken(1, 0))
        assertEquals(3, p2.state().spotTaken)
    }

    @Test
    fun `a new round clears the count, the answer and the pictures`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetSpotResult(1, result()))
        assertEquals(LobbyManager.Access.OK, p1.put("r1", 0))
        assertEquals(1, p2.state().spotPictures)
        p1.say(ClientMessage.SetSpotResult(2, null))
        val state = p2.state()
        assertNull(state.spotResult)
        assertEquals(0, state.spotTaken)
        assertEquals(0, state.spotPictures)
        assertEquals(LobbyManager.Access.NONE, p2.get("r1", 0).first)
    }

    @Test
    fun `the host puts the pictures and everyone seated fetches them`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetSpotResult(1, result()))
        assertEquals(0, p2.state().spotPictures)
        val picture = jpeg(fill = 7)
        assertEquals(LobbyManager.Access.OK, p1.put("r1", 2, picture))
        assertEquals(0b100, p2.state().spotPictures, "everyone is told it is there")
        assertEquals(LobbyManager.Access.OK, p1.put("r1", 0))
        assertEquals(0b101, p2.state().spotPictures)
        val (answer, bytes) = p2.get("r1", 2)
        assertEquals(LobbyManager.Access.OK, answer)
        assertContentEquals(picture, bytes)
        assertEquals(LobbyManager.Access.NONE, p2.get("r1", 1).first)
        assertEquals(LobbyManager.Access.NONE, p2.get("r2", 0).first)
    }

    @Test
    fun `the background is one more picture, after the photos' crops`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetSpotResult(1, result()))
        assertEquals(LobbyManager.Access.OK, p1.put("r1", SpotBoard.BACKGROUND))
        assertEquals(1 shl SpotBoard.BACKGROUND, p2.state().spotPictures)
        assertEquals(LobbyManager.Access.OK, p2.get("r1", SpotBoard.BACKGROUND).first)
    }

    @Test
    fun `pictures put before the answer count once it names their round`() {
        val (p1, p2) = room()
        assertEquals(LobbyManager.Access.OK, p1.put("r1", 0))
        assertEquals(LobbyManager.Access.OK, p1.put("r1", 1))
        assertEquals(0, p2.state().spotPictures, "no answer yet")
        p1.say(ClientMessage.SetSpotResult(1, result()))
        assertEquals(0b11, p2.state().spotPictures)
    }

    @Test
    fun `only the host puts, and only someone seated fetches`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetSpotResult(1, result()))
        assertEquals(LobbyManager.Access.NOT_HOST, p2.put("r1", 0))
        val lobby = p1.state().lobby
        val token = p1.joined().token
        assertEquals(LobbyManager.Access.NOT_SEATED, lobbies.putPicture(lobby, 1, token.reversed(), "r1", 0, jpeg()))
        assertEquals(LobbyManager.Access.NOT_SEATED, lobbies.putPicture(lobby, 3, token, "r1", 0, jpeg()))
        assertEquals(LobbyManager.Access.NO_LOBBY, lobbies.putPicture("ZZZZ", 1, token, "r1", 0, jpeg()))
        assertEquals(0, p2.state().spotPictures)
        p1.put("r1", 0)
        assertEquals(LobbyManager.Access.NOT_SEATED, lobbies.picture(lobby, 3, token, "r1", 0).first)
        assertEquals(LobbyManager.Access.NOT_SEATED, lobbies.picture(lobby, 2, token, "r1", 0).first, "p1's token is not p2's")
    }

    @Test
    fun `pictures only go in a spot lobby`() {
        val host = FakePeer().apply { say(ClientMessage.Host(GameMode.LINK)) }
        assertEquals(LobbyManager.Access.NO_LOBBY, host.put("r1", 0))
        host.say(ClientMessage.SetSpotTaken(1, 2))
        assertEquals(ErrorCode.BAD_REQUEST, host.lastError())
    }

    @Test
    fun `a lobby keeps the answer's pictures and the next round's, no more`() {
        val (p1, p2) = room()
        p1.say(ClientMessage.SetSpotResult(1, result("r1")))
        p1.put("r1", 0)
        p1.put("r2", 0)
        p1.put("r3", 0)
        assertEquals(LobbyManager.Access.OK, p2.get("r1", 0).first, "the answer's stay")
        assertEquals(LobbyManager.Access.NONE, p2.get("r2", 0).first, "overtaken by r3")
        assertEquals(LobbyManager.Access.OK, p2.get("r3", 0).first)
        p1.say(ClientMessage.SetSpotResult(2, result("r3")))
        assertEquals(LobbyManager.Access.NONE, p2.get("r1", 0).first, "an answer moves on")
        assertEquals(1, p2.state().spotPictures)
    }

    @Test
    fun `pictures past the server's allowance are refused, not stored`() {
        lobbies = manager(maxPictureBytes = 250)
        val (p1, p2) = room()
        p1.say(ClientMessage.SetSpotResult(1, result()))
        assertEquals(LobbyManager.Access.OK, p1.put("r1", 0, jpeg(100)))
        assertEquals(LobbyManager.Access.OK, p1.put("r1", 1, jpeg(100)))
        assertEquals(LobbyManager.Access.FULL, p1.put("r1", 2, jpeg(100)))
        assertEquals(LobbyManager.Access.OK, p1.put("r1", 1, jpeg(150)), "a picture replaced frees its own room")
        assertEquals(0b011, p2.state().spotPictures)
    }
}
