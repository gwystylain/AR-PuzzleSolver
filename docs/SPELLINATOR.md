# Spellinator

A team word room. Every player can see some letters; the answer is a word of a given
length spelt from all of them together. In the app, each player types the letters in
front of them on their own phone, anyone picks the word length, and every phone shows a
word of that length the team's letters spell, each letter in the colour of the player who
has it, as each letter is typed.

It is **online**. The phones meet in a lobby on a small server you run yourself, on the
NAS. Nothing else in the app touches the network except [Jumble](#jumble), the same word
list played alone, [Sequence](SEQUENCE.md), a board of numbers shared the same way, and
[Jigsaw](JIGSAW.md), a floor read from photos and shared the same way, and the
[Mines](BOMB_PUZZLE.md#played-as-a-lobby) wall, scanned by the host and planned for everyone,
the [Link](LINK_PUZZLE.md) wall, scanned by the host and split between the team, and the
[Spot](SPOT_PUZZLE.md#played-as-a-lobby) screen, photographed by the host and compared for
everyone, [Inside Out](INSIDE_OUT.md)'s displays, filled in by everyone and planned on
every phone, and the [Undercover](UNDERCOVER.md) wall, scanned and solved by the host and
shown to everyone; all nine talk only to that server.

## Playing

1. Everyone picks **Spellinator** on the landing page.
2. One player taps **Host a lobby**. The lobby appears on everyone else's phone at once,
   as a four-letter code such as `KQZT`, with a dot per player; they tap it to join. No
   accounts, no names: players are P1 to P5 in the order they arrive, in the same colours
   as the Strategy guide.
3. Nobody waits for anybody. Players can join and leave at any time, up to five; a
   player's letters count while they are in, and stop counting when they leave.
4. Each player types their letters on the app's own keypad. Repeats and order do not
   matter, and a letter can be used more than once in a word: T, O and P give TOP, POT,
   OPT, TOO, TOT, POP and the rest.
5. **Letters**, 3 to 8, sets the word length for everyone.
6. **Clear all** empties your own letters; ⌫ takes back the last one. **Leave** needs two
   taps, so a stray thumb does not give up the seat.

The phone shows one word of the chosen length that the team's letters spell: the one with
the **fewest different letters** (fewer letters to find), then, of those, the one using
letters from **the most players**, then the first alphabetically. For T, O and P at length
3 that is OOP: six words tie on two different letters and two players, and OOP comes
first. Each letter is a tile in the colour of the player who has it, so
everyone can see which letters are theirs to put in; a letter more than one player has is
split between their colours, since any of them can supply it. Under the word, a line per
player lists their letters of it ("You  T", "P2  O"), for anyone who cannot tell two
colours apart. A small spinner in the corner means the word does not yet include your
latest keypress, which it will a round trip later.

**The first word found is held.** Once a word is on the screen it stays there, on every
phone, however many letters are typed after it and whatever better word they make: a word
the team has started spelling never changes under them. It is let go when

- any player clears their letters -- **Clear all**, or backspacing the last one away;
- anyone changes the word length; or
- nobody has any letters left.

The next word found is then held in its place. A held word also stays if a player whose
letter it needs leaves; that letter's tile goes grey, since nobody has it any more. The
server does the holding, so every phone shows the same word, and one that reconnects gets
it back.

(The server ranks every word and sends the best 400 with each update; the phone shows the
first. The rest cost a few kilobytes an update and leave room to show more again without
touching the server. The ranking is done by counting, not sorting -- see `Lexicon.find` --
so it costs nothing measurable even when tens of thousands of words match.)

On the keypad, your own letters are lit in your colour and letters someone else has are
raised, so a glance at it shows what the team has between you.

**Why the app's own keypad.** What is typed is a string of unrelated letters, exactly what
the phone's keyboard tries to correct, predict and capitalise into a word. The keypad also
fires on touch-down rather than on release.

## Variants

Three other ways to play, each for particular levels of the room, are chosen by whoever
hosts: each has a switch at the foot of the lobby list, marked with the level it is for, and
at most one is on. With one on, **Host** opens a lobby playing it, tagged with its name and
level in everyone's list; the phones that join play whatever the lobby plays. With none on,
a lobby is classic.

## One and Done 2.0 (level 4)

The goal is three words, one per wave, with **no letter used twice** -- not inside a word,
and not across the three. A round goes:

1. Everyone types the letters in front of them. No word appears yet.
2. Once every letter is in, the **host** taps **Submit**, and the word that spends the rarest
   letters comes back and is held. If a letter comes in late, **Solve again** takes it in.
3. Once it has been spelt, the host taps **Save word**. It fills the first of three slots
   under the players, and its letters are spent for the rest of the round: they are never
   suggested again, and the keypad shows them dark and struck through.
4. Everyone clears and types the next wave's letters, and the host submits again. The word
   found avoids every spent letter.
5. After the third word the round is complete, and the host can start a **New round**.

Clearing, a new length, Undo and New round all go back to waiting for a submit; nothing is
solved until the host says the letters are in.

**Why wait.** A word taken as soon as one can be made is a word chosen from the first few
letters typed, which spends common letters, the vowels above all, that later waves need. In a
simulation of three-wave rounds on the real word list (random letters per wave, weighted like
a Scrabble bag, so a guide and not a measurement of the room), four-letter words from ten
letters per wave completed all three words 66% of the time taking the first word found, and
92% waiting for every letter; the first word used 1.64 vowels on average, against 1.02.
Ranking by fewest vowels on top of that added almost nothing, so the ranking below is
unchanged.

The **host** is whoever opened the lobby. If they leave, or their seat times out, it passes
to the lowest-numbered player left; a connection that has only dropped keeps it. The host
also has **Undo**, which takes back the last saved word and puts its letters back in play.

**Which word is suggested.** Every letter spent is gone for the waves to come, so the word
to take is the one whose letters the rest of the word list needs least. Each letter costs
the number of words of the chosen length that contain it, counting only words still
possible later -- no repeated letter, nothing spent -- and a word costs the sum over its
letters. The cheapest comes first; then, as in the classic game, the one using the most
players' letters; then the first alphabetically. So Q, J, X and Z go early and E, S and A
are kept: with every letter in play the best eight-letter words are WHIPJACK, SHOWJUMP and
HUMPBACK. Costing and sorting every candidate takes under 2 ms even then. (`findOneAndDone`
in `Lexicon.kt`.)

The server keeps the round, so a phone that reconnects gets the saved words back. A server
restart ends it, like any lobby.

## Tic-Tac-Toe (level 2)

Classic in every way -- letters reusable, the first word found held, the same ranking --
except that **every word has an O or an X in it**: a word with neither is never suggested,
however good. The O and X keys are outlined on the keypad so they are found fast, and until
someone has typed one the lobby says that every word needs one. (`find` in `Lexicon.kt`,
with `oneOf`.)

## Levels 6+

Classic in every way, except that **no word uses a letter twice**: OPT, POT or TOP from T, O
and P, never TOO, TOT or POP. Its switch carries no level tag, since its name says which
levels it is for. (`find` in `Lexicon.kt`, with `noRepeats`.)

## Jumble

A third word room, and the one played alone: **Jumble**, its own card on the landing page.
One player types the jumbled letters in front of them, and the phone shows every word that
uses **all of them, each exactly once**. There is no word length to pick: the word is as
long as the letters typed, three to fifteen. Unlike Spellinator, repeats count -- E, E, L,
R, T and T give LETTER (and LETTRE, which Collins also has), and one T fewer gives nothing
-- so a letter that is there twice is typed twice, and its key shows the count. When no
word uses them all, the phone says so, which usually means a letter missed or typed twice.

The answers are alphabetical, the first in big tiles and any others under it. Most jumbles
have one; some letters make several (LISTEN also gives ENLIST, INLETS, SILENT, TINSEL and
more), and the phone cannot know which one the room wants, so it shows them all.

It needs no lobby and keeps nothing on the server. The word list cannot be on the phone
(see *The word list*), so the phone asks the Spellinator server, over a connection of its
own: `jumble {letters}` every time the letters change, answered with `jumbled` to that phone
alone. An answer depends only on which letters were asked, so the phone keeps the last 64
by their letters sorted: a backspace, or the same letters typed in another order, is
answered at once without asking again. A dropped link loses nothing -- once it is back,
letters without an answer are asked about again -- and is kept up as Spellinator's is (see
*When a phone drops*). The lookup is `Lexicon.anagrams`: one compare against each word's
letter mask rules out nearly all of a length's words before any letter is counted, so even
nine letters, the largest bucket, takes about 60 µs against the whole list.

A server from before Jumble does not know the question and answers it with an error; the
phone then says the server needs updating, rather than waiting for ever. Jumble uses
whatever server Spellinator does, and setting it from either room sets it for both.

## Why the server is on the NAS and not a phone

The obvious design is for the host's phone to be the server. It cannot work here: phones on
cellular sit behind their carrier's NAT and accept no incoming connections, so the other
phones would have nothing to connect to unless everyone was on the same Wi-Fi. A lobby on
one phone would also end when that phone lost its signal. A server on the NAS is reachable
from anywhere, outlives any phone dropping, and is the natural place for the word list to
live (see below).

## The word list

Collins Scrabble Words 2024 (CSW24): 280,887 words, of which the server loads the 280,760
of 3 to 15 letters -- all but the two-letter ones: Spellinator asks for 3 to 8, and Jumble
for as many as are typed. A lookup is a scan of one length's words against a 26-bit mask of
the team's letters, and a second scan to rank them (see *Playing*). Even Spellinator's
longest, eight letters at 42,341 words, all matching and all ranked against five players,
takes about 0.3 ms, so the word list adds nothing measurable to an update.

**It is not in this repository, the APK or the server image, and must not be.** The list
is HarperCollins' copyright, licensed for private, non-commercial use, and the repository,
the APK and the image are all public. It lives only on the NAS, mounted read-only into the
container. A git-ignored copy sits at `spell-server/data/csw24.txt` for tests and local
runs.

The copy in use came from `csw24.txt` in
[chuck-sys/scrabble-checker-android](https://github.com/chuck-sys/scrabble-checker-android)
at commit `2ad82c76`: 2,838,540 bytes, SHA-256
`4200a40a888042ac4fa95d42ed3de82952301401df62c395180cdc2e67d63893`. It has the published
CSW24 word count exactly, all upper case A-Z, sorted, no duplicates. The authoritative
source is Collins' own **Collins Zyzzyva** (a free download from Collins, which includes
CSW24); any list with one word per line will do, and a list with a definition after each
word, as Zyzzyva exports, reads the same.

## How it works

```
phone ─┐
phone ─┼─ wss:// (TLS) ─► reverse proxy ─► spell-server
phone ─┘  cellular/Wi-Fi  (TLS, DuckDNS)   (Docker, on the NAS)
```

Three modules, all plain Kotlin on the JVM:

| Module | What it is |
| --- | --- |
| `spell/` | What both ends agree on: the messages (`Protocol.kt`), the limits (`Rules.kt`), and the word finder (`Lexicon.kt`). |
| `spell-client/` | The phone's connection: `SpellSession`, and `JumbleSession` for Jumble. Plain JVM rather than Android, so it is tested against the real server. |
| `spell-server/` | The lobby server: Ktor on Netty, one WebSocket endpoint, lobbies in memory (`LobbyManager`). |

The app adds only `SpellController` (the network callback and where the seat is saved),
`SpellScreen` and `JumbleScreen`.

### The protocol

JSON text frames on one WebSocket at `/v1/ws`, tagged by `t`. The version is in the path so
a future protocol can be served alongside this one.

| Phone sends | Meaning |
| --- | --- |
| `browse {game}` | Send me the lobby list, now and on every change: `spellinator` (the default), [`sequence`](SEQUENCE.md), [`jigsaw`](JIGSAW.md), [`mines`](BOMB_PUZZLE.md#played-as-a-lobby), [`link`](LINK_PUZZLE.md), [`spot`](SPOT_PUZZLE.md#played-as-a-lobby), [`inside_out`](INSIDE_OUT.md) or [`undercover`](UNDERCOVER.md) |
| `host {mode}` / `join {lobby}` | Seat me; `host` opens a lobby playing `classic`, `one_and_done`, `tic_tac_toe` or `levels_6_plus` |
| `resume {lobby, player, token}` | Give me back my seat after a dropped connection |
| `letters {seq, letters}` | My letters are now these |
| `length {seq, length}` | Everyone's word length is now this |
| `solve` | One and Done 2.0, host only: every letter is in, find the word |
| `saved {seq, words}` | One and Done 2.0, host only: the round's saved words are now these |
| `jumble {letters}` | Jumble: which words use exactly these letters? Needs no lobby |
| `slot`, `count`, `reset` | [Sequence](SEQUENCE.md)'s board |
| `region`, `reset` | [Jigsaw](JIGSAW.md)'s floor |
| `mines_board`, `mines_cell`, `budget`, `mines_plan` | [Mines](BOMB_PUZZLE.md#played-as-a-lobby)' wall: the host's scan, anyone's correction of a button, anyone's budget, the host's plan |
| `link_board`, `link_plan`, `link_step` | [Link](LINK_PUZZLE.md)'s wall, host only: the scan (or a correction), who presses what, the pair being pressed now |
| `undercover {seq, result}` | [Undercover](UNDERCOVER.md)'s wall, host only: the boards, the shape and where it is hidden, in one -- or null for a new round |
| `io_players`, `io_rings`, `io_colour`, `reset` | [Inside Out](INSIDE_OUT.md)'s displays: the host's count of players, anyone's display, each player's own colour, the host's wipe |
| `spot_taken`, `spot_result` | [Spot](SPOT_PUZZLE.md#played-as-a-lobby)'s round, host only: how many photos are in, and the answer -- one box a photo -- or null for a new round |
| `leave`, `ping {at}` | |

| Server sends | Meaning |
| --- | --- |
| `lobbies` | The open lobbies, newest first |
| `joined {lobby, player, token, ack}` | You are seated; `token` takes the seat back later |
| `state` | The whole lobby: length, every player's letters, online and `ack`, the held `word`, the ranked words, the `mode` and `host`, and for One and Done the `saved` words and whether the letters are `solved` |
| `jumbled {letters, words, total}` | Jumble: the words that use exactly `letters`, alphabetical, to the asker alone |
| `error {code}`, `left`, `pong {at}` | |

Two choices carry most of the weight:

- **The server sends whole state, never diffs.** A lobby is five short strings and a number,
  so a snapshot costs nothing, and a phone that missed messages while its link was down is
  right again after the next one. The largest possible update is under 5 KB.
- **A phone sends whole values, numbered.** "My letters are now TOP", not "add P". Sending
  one twice is harmless, and the number (`seq`) lets the server drop one that arrives late
  and lets the phone tell, from the `ack` the server echoes back, which of its changes the
  words on screen already include. That is what the spinner shows.

**Spot's pictures are the one thing too big for a message,** so they go beside the socket,
over plain HTTP on the same address: `PUT` and `GET` on `/v1/spot/{lobby}/{round}/{picture}`,
with the seat in `X-Spell-Player` and its token in `X-Spell-Token`. Pictures 0 to 6 are each
photo's crop round its difference and 7 is the round's background, all WebP (see
[SPOT_PUZZLE.md](SPOT_PUZZLE.md#played-as-a-lobby) for why: 36 to 68 KB a round). The host
names each round, so a picture can go up before or after the answer it belongs to; the
lobby's `state` carries `spotPictures`, a bit for each of the answer's pictures the server
has, and the other phones fetch whatever they see there and do not have, the crops first.
Pictures go up one at a time in the order given, and one that cannot -- the link down, the
server restarting -- is tried again for two minutes.

### Latency

The latency budget is the network, and nothing else is allowed into it:

- **Typing never waits.** A letter appears the instant the key is touched and is sent at
  once; only the word list waits for the server.
- **One round trip.** A keypress goes to the server, which applies it, looks the words up
  and sends the new state to every phone in the lobby, each encoded once.
- **No Nagle.** Every message is tiny and wants to leave now. With Nagle's algorithm on, a
  write can wait up to 200 ms for the previous one's ACK. TCP_NODELAY is set on the phone's
  sockets (`NoDelaySocketFactory`); Netty sets it on the server's.
- **No slow phone holds up the rest.** Each connection has its own short send queue. A
  phone so far behind that its queue fills is dropped, and catches up from one snapshot
  when it reconnects.

Measured over loopback, which leaves only the code's own cost, a keypress on one phone
shows on another in a **median of 1.1 ms** (p95 1.4 ms). On a real link everything else is
the round trip to the NAS, shown live in the lobby's corner. The link indicator turns
amber at 150 ms and red at 400 ms.

### When a phone drops

On cellular this is the normal case: walking between rooms, switching masts, or moving
from the venue's Wi-Fi to cellular. The design assumes it will happen mid-game.

- **The seat is held for two minutes.** A dropped player's letters still count, and for the
  first three seconds they still show as online, so a phone that switches networks and
  comes straight back does not flicker on anyone's screen.
- **Silence is noticed.** A phone that walks out of coverage leaves a TCP connection that
  never closes; it just goes quiet. The app pings every 2 s and gives up on a link that has
  said nothing for 6 s. The server closes a connection idle for 20 s, and Ktor's own
  protocol pings back that up.
- **Reconnecting starts at once.** The first retry has no delay, then 0.25, 0.5, 1, 2, 3 and
  5 s, with jitter. The backoff is capped at 5 s because the player is standing there
  waiting. Android's default-network callback cuts it short: a new network means a retry
  right now.
- **The seat comes back.** The phone presents its token and gets the same seat and number.
  The server may still think the old connection is up; the token wins, and the old
  connection is closed. Anything typed meanwhile is sent, oldest first. Changes the server
  has not acknowledged after a second on a live link are sent again; that only happens if
  the rate limit refused them, and stops the server's copy staying behind.
- **If the seat has gone** (more than two minutes away), the phone joins the same lobby
  afresh, says so, and sends its letters. If the lobby has gone too, it goes back to the
  list and says that.
- **If the app itself is killed** in the background, the seat, token and letters are in
  the app's private preferences, and reopening Spellinator takes the seat back.

All of that is tested end to end (`EndToEndTest`): the real server and the phone's real
connection code over real sockets, through `FlakyProxy`, which can cut every connection,
stall them silently without closing them, or point them at a restarted server. With the
test timings, a silent link is noticed and the seat is back in about 750 ms. With the
app's timings, measured on a phone with the server frozen mid-game, it was noticed after
5.5 s, and the phone was back in its seat a tenth of a second after the server answered
again. That 6 s is the price of not treating every cellular hiccup as a dead link.

### Security

The server faces the internet without accounts, so what it protects is the NAS and the
lobbies' integrity, not secrets. Letters are not sensitive.

- **TLS only.** The app refuses a `ws://` address, and its network security config
  forbids cleartext, with one exception: `localhost`, which never leaves the phone and is
  how a release build is tested over `adb reverse` (see *Testing*). A debug build allows
  cleartext anywhere, for a server on the same desk. TLS ends at the reverse proxy, and the
  container's port is reachable only from the LAN.
- **Seats are proved, not claimed.** Player numbers are public; each seat has a 128-bit
  random token from `SecureRandom`, compared in constant time and never logged. Lobby codes
  are not secrets: every lobby is listed to anyone browsing, by design.
- **Every message is validated** against a strict shape: letters A-Z only, at most 16;
  length 3 to 8; codes and tokens by pattern. Anything else is answered with an error, and
  twenty such answers close the connection. Frames over 1 KB are refused outright; no
  real message is over 200 bytes but Spot's answer, which is at most 850.
- **Spot's pictures are held to the same rules.** Only the seated host of a Spot lobby
  puts one, by its seat's token, which is checked before the body is read; only someone
  seated in the lobby fetches one. A picture is a JPEG or WebP of at most 400 KB, read no
  further whatever its length claims; a lobby keeps its answer's round and the next, and the server
  holds 64 MB of pictures across every lobby at most, after which it refuses more. They
  live in memory only, like everything else, and go with the round or the lobby.
- **Limits everywhere.** 20 messages a second per connection (bursts of 40); 50 lobbies;
  250 connections, 20 from any one address. The per-address limit is not lower because a
  carrier puts many phones behind one address. Behind the proxy, the address is the last
  `X-Forwarded-For` entry, the one the proxy wrote, never one the client could supply.
- **No browsers.** The app sends no `Origin` header and a browser always does, so any
  connection with one is refused. A web page cannot use a visitor's browser to reach the
  server.
- **Nothing stored, nothing to leak.** Lobbies are in memory only. The server writes
  nothing to disk and logs lobby codes and seat numbers, never tokens.
- **A locked-down container.** Non-root (the NAS's apps user), read-only filesystem, every
  Linux capability dropped, no privilege escalation, 384 MB memory cap; the word list is
  mounted read-only. Netty is pinned past the 2025 fixes to its HTTP parsing.

## Deploying it

### 1. The image

`.github/workflows/spell-server.yml` tests the server and publishes
`ghcr.io/gwystylain/puzzlesolver-spell-server:latest` on every push to `main` that touches
it. If the package comes out private, as new ones usually do, make it public (GitHub → your
profile → Packages → puzzlesolver-spell-server → Package settings → Change visibility) so
TrueNAS can pull it without credentials. It contains no word list, so there is nothing in it
to protect.

### 2. TrueNAS

The word list goes in the `SSD/ApplicationsDataset/ActivateAppServer` dataset. From the
repo on the PC (Windows has `scp` built in), copy it to your home directory on the NAS:

```bash
scp spell-server/data/csw24.txt truenas_admin@<NAS address>:~/
```

then, in a shell on the NAS, move it into the dataset and hand it to the apps user:

```bash
sudo mv ~/csw24.txt /mnt/SSD/ApplicationsDataset/ActivateAppServer/
sudo chown 568:568 /mnt/SSD/ApplicationsDataset/ActivateAppServer/csw24.txt
sha256sum /mnt/SSD/ApplicationsDataset/ActivateAppServer/csw24.txt
```

The checksum should be the one under *The word list* above. The file has to be in place
before the app is first started: Docker answers a missing file mount by making an empty
directory in its place, and the server then stops at once, saying so in its log. If that
has happened, `sudo rmdir` the directory, copy the file in, and start the app again.

Then Apps → Discover Apps → Custom App → Install via YAML, and paste
[`spell-server/truenas.yaml`](../spell-server/truenas.yaml). It publishes port 8422, mounts
only the word list, read-only, and runs as the apps user with a read-only filesystem and
no capabilities. Its log should open with `280760 words from csw24.txt`.

### 3. A hostname, and TLS

DuckDNS resolves any name under your subdomain, so `spellinator.<you>.duckdns.org` already
points home. In the reverse proxy that serves your other apps, add a proxy host for it:

- forward to `http://<NAS LAN address>:8422`, every path -- Spot's pictures come over plain
  HTTP beside the WebSocket, and nginx's default 1 MB request limit is more than they need;
- **WebSocket support on.** In Nginx Proxy Manager it is the *Websockets Support* switch.
  In plain nginx it is `proxy_http_version 1.1` with the `Upgrade` and `Connection`
  headers passed through;
- a Let's Encrypt certificate, with HTTP redirected to HTTPS;
- `X-Forwarded-For` set by the proxy. Nginx Proxy Manager does this already.

The proxy's idle timeout is no concern: the app pings every two seconds. Do **not** forward
port 8422 on the router.

### 4. Pointing the app at it

Set the address once, as a repository variable, and every APK CI builds has it:

```bash
gh variable set SPELL_SERVER_URL --repo gwystylain/AR-PuzzleSolver --body "wss://spellinator.<you>.duckdns.org"
```

A variable rather than a secret, since it is readable in the APK anyway; it just keeps the
address out of the source. Without it, the app asks for a server the first time
Spellinator is opened, and the address can be changed at any time from the foot of the
lobby list; saving it empty goes back to the address built into the app. For a local
build, put `spellServerUrl=wss://...` in `~/.gradle/gradle.properties`.

### 5. Checking it from outside

From any machine with the repo, against the real deployment:

```bash
./gradlew :spell-server:test --tests '*LiveServerTest*' -Dspell.live=spellinator.<you>.duckdns.org
```

It opens a lobby, joins it from a second connection, checks that T, O and P give TOP and
that the first word found is held when a better one turns up, and prints the real
keypress-to-other-phone time and ping from where it ran. Run from the house, it may go
straight to the NAS if local DNS answers the name with its LAN address. Run from a laptop
tethered to a phone, it measures what the players will get.

## Configuration

Environment variables on the container; the defaults are what the YAML relies on.

| Variable | Default | |
| --- | --- | --- |
| `SPELL_DICTIONARY` | `/data/csw24.txt` | The word list |
| `SPELL_PORT` | `8080` | Inside the container |
| `SPELL_TRUST_FORWARDED` | `false` | Read the client address from `X-Forwarded-For`; set by the YAML |
| `SPELL_GRACE_SECONDS` | `120` | How long a dropped player's seat is held |
| `SPELL_MAX_LOBBIES` | `50` | |
| `SPELL_MAX_CONNECTIONS` | `250` | |
| `SPELL_MAX_CONNECTIONS_PER_ADDRESS` | `20` | |
| `SPELL_MAX_PICTURE_MB` | `64` | Spot's pictures held across every lobby |

## Testing

```bash
./gradlew :spell:test :spell-client:test :spell-server:test
```

- `LexiconTest`: the word finder, including the brief's example, Jumble's anagrams, and
  against the real CSW24 list when it is present (skipped in CI, where it is not).
- `ProtocolTest`: every message round-trips; junk and out-of-range values are refused.
- `LobbyManagerTest`: seats, the grace period, resuming and taking over, the caps, against
  a fake clock and no sockets. `SequenceTest`, `JigsawTest`, `MinesLobbyTest`, `LinkLobbyTest`,
  `UndercoverLobbyTest` and `SpotLobbyTest` the same for each board's own messages -- Spot's pictures included, put
  and fetched by seat and token as the HTTP routes do.
- `EndToEndTest`: everything above, for real, through `FlakyProxy`, Jumble's session
  included; plus the server's defences tried from a raw socket.
- `LiveServerTest`: the deployed server, when pointed at one.

To run the server locally, from the repo:

```bash
./gradlew :spell-server:installDist
SPELL_DICTIONARY=spell-server/data/csw24.txt spell-server/build/install/spell-server/bin/spell-server
```

A debug build of the app can then use `ws://<this machine's LAN address>:8080`. A release
build can too, through USB rather than the LAN, since it allows cleartext to the phone
itself:

```bash
adb reverse tcp:8080 tcp:8080
```

and a server address of `ws://localhost:8080`. Save the address empty afterwards to go
back to the built-in one. That is how this mode was first tried on a phone: the server in
Docker on a laptop, extra players scripted with `SpellSession`, and the link cut with
`adb kill-server` and stalled with `docker pause`.
