# Inside Out

A team room of eight displays. Each display is framed by five bands of light, every band
one player's colour; a player clears a band by hitting the display, and only the
**outermost band still lit** can be cleared -- by the player whose colour it is. So a
display whose outer band is blue and inner band red needs blue first, then red, and
two blue bands in a row are two hits from the same visit. The team wants every band gone
as soon as possible.

The host scans the displays with the camera, which fills them in on a map of the room for
everyone; anyone can correct one by hand. Once every display is in, each player steps through their own route on their own
phone: the map shows the display to hit next, and nothing is spelt out in words.

It is **online**, on the same lobby server as [Spellinator](SPELLINATOR.md), and plays the
same way: one phone hosts, the rest join from the list.

## The room

Eight displays, numbered clockwise from the north wall. The map does not name them (it is
the room from above, north up); the names are for these docs and the phone's log:

| Display | Wall | Where |
| --- | --- | --- |
| **N** | north | the middle of the wall |
| **E1**, **E2** | east | north to south, a third of the way along and two thirds |
| **S1**, **S2**, **S3** | south | east to west, a quarter, a half and three quarters of the way along |
| **W1**, **W2** | west | south to north, a third and two thirds |

The colours are **blue, orange, pink, red and brown**, in that order: with two players
the colours in play are blue and orange, with three blue, orange and pink, and so on.

## Playing

1. Everyone picks **Inside Out** on the landing page, under *No camera needed*.
2. One player taps **Host a lobby**; the rest tap its code to join. Inside Out's lobbies are
   listed only in Inside Out.
3. The **host** sets how many play, **2** to **5** (two to start). Dropping the count takes
   the colours out of play with it: their bands go back to unset, and a player who had one
   picks again.
4. **Each player taps their own colour.** It is shown on every phone beside their seat, and
   tapped again it is given back. Two phones can share a colour -- a phone that is only
   watching, say.
5. The **host** taps **Scan the room** and points the phone at each display in turn, starting
   with the **north wall** and turning **right**: the screen names the one it wants. Fit the
   whole display in, rings and all, and hold still. Each is taken by itself in about half a
   second, with a buzz, and is on every phone's map at once; the next is not looked for until
   that one is out of view. The eight along the bottom fill in as they go: tap one to take it
   again. The order is all that tells the displays apart, so starting at the wrong wall puts
   every display in the wrong place. Set how many play **first**: only colours in play are
   looked for. **Close** keeps what has been taken.

   **Anyone can correct a display**, or fill it in by hand: tap it on the map, and its five
   bands come up from the bottom, inner on the left, under where the display is ("South wall,
   middle"). Tap the colours: each tap fills the band picked out and moves on to the next one still
   unset. **Leave the bands the round does not use empty** -- some rounds light only two of
   a display's five -- and tap **Next ›** to go on to the next display clockwise, the way
   round the room. A band tapped is picked instead, to fix it. **⌫ Back** unsets the last
   band set and **Clear** all five. Every tap goes to the lobby at once; a display someone
   else filled in can be changed like any other. On the map each display is a dark screen
   framed by five rectangles, the inner band nearest the screen; unused bands are hairlines.
6. Once **every display has at least one band set**, the plan is made on every phone, and
   each player steps through **their own route** with **Next ›** and **‹ Back**, a visit a
   step, the count between them (**3 / 9**, then **Done**). The map shows the step and
   nothing else: on the display to hit, the bands to hit are in your colour with **a light
   running round** each, so two running bands are two hits, and **one arrow**, pulsing,
   comes in from the display before (none at the first step, or when you stay where you
   are for a band of yours further in). The bands the plan has cleared by then are faint,
   so the ones running are always the outermost lit: if the display in the room still shows
   someone else's colour outside yours, wait for them. Each phone keeps its own place; a
   change to the board starts every route from the top again.
7. **Wipe** (the host's, two taps) clears every display for the next round; the players'
   colours stay. **Leave** needs two taps, as in Spellinator.

The map is the room from above, north up: as the room is laid out, not as you are facing.

## The plan

The plan is the **quickest the whole room can be cleared** -- the time the last band goes --
and, among plans as quick, the one with the least walking in all. Within that:

- **Only the outermost band still lit can be hit,** by its own colour. Bands of one colour in
  a row on one display are hit in one visit, one hit after another; a band left empty
  between two of a colour joins them.
- **A player waiting on someone else's band waits at the display,** and hits the moment the
  band outside theirs is gone.
- **Everyone starts where they are needed first**: nobody walks to their first display.

It needs the room's size and how long things take, and these are **guesses** in
`InsideOutTiming` (`core`): a **5 m square** room, a walk of **1.5 m/s**, a **second a hit**,
and each display reached from **half a metre** in front of its wall. The order is only as
good as the guesses; once the room has been timed, those four numbers are the ones to change.

Every phone works the plan out for itself, from the board it has -- the planner is
deterministic, with no clocks, floats or unseeded randomness in it, so the same board gives
the same plan on every phone, and nothing but the board is sent. A burst of taps is planned
once, a quarter of a second after the last.

### How it is found

A full room is 40 bands and up to five players, too many orders to try them all, so the
planner (`InsideOutPlanner`) works in two passes, about a third of a second on a desktop and
0.3 to 0.7 s on the test phone (logged under `InsideOut` as `plan:`, with every colour's
route by display name):

1. **A good plan quickly**: simulated annealing over the order the visits are dealt out in,
   600,000 steps from a fixed seed, each order turned into a plan by giving every visit the
   earliest start its player and its display allow.
2. **Then a search for better**, branch and bound over who goes where next, in time order. A
   branch is dropped when it cannot beat the plan in hand: each display's bands still to go
   take at least their hits, and each player's still to go take at least the shortest walk
   through every display they have left (worked out once for every set of displays, on the
   room's walks). The search stops after 1.5 million steps; it is usually that, not having
   proved the plan best, that ends it.

On the test rooms the plan is within a tenth of a second on average of the best that forty
times as much search finds, and seven tenths at worst. On small rooms the planner is checked
against every order of single hits, and agrees on every one.

## The scan

`InsideOutCamera` (`app`) is a small camera session of its own, open only while the scan is:
1080p, daylight white balance so the light's colour does not shift it, and an exposure it sets
from the bands themselves, so they come out bright but short of clipping.

`RingReader` (`core`) reads a frame. The bands' shape is known exactly -- octagons one band
spacing apart, 42.4 by 28.9 spacings round the outside, measured on thirteen rounds of the
Spot room's photos, the same displays -- so it finds the outermost lit band's four sides, lays
the shape over them, and looks for light where each band should be. When some bands are not
lit it works out which are missing from the spacing. A lone band cannot be placed, and does not
need to be: the order is all the plan uses. `RoomScan` takes a display once five frames in a row
agree.

**The colours are not tuned yet.** Nobody has a photo of this room in play. Each band is given
the nearest of the colours in play by hue; brown is orange under 62% as bright as the display's
brightest band. Every scan keeps its frames and what it measured under `files/insideout/` on the
phone, which is what will settle them.

## How it works

Inside Out is a lobby mode on the Spellinator server (`GameMode.INSIDE_OUT`), so it has
everything in *How it works* in [SPELLINATOR.md](SPELLINATOR.md): seats held across a
dropped link, resumed with a token, the link indicator, the limits and the security. What
it adds:

| Phone sends | Meaning |
| --- | --- |
| `browse {game}` | `game` is `inside_out`: list only Inside Out's lobbies |
| `host {mode: inside_out}` | Open an Inside Out lobby |
| `io_players {seq, players}` | 2 to 5 play. Host only |
| `io_rings {seq, display, rings}` | Display `display` (0-7, clockwise from north) has these five bands, inner first. Anyone |
| `io_colour {seq, colour}` | My colour is this one, or none when null. Each phone its own |
| `reset {seq}` | Wipe every display. Host only |

A display's bands are five characters, inner first: `B`, `O`, `P`, `G` or `N` for blue,
orange, pink, red and brown (`N` for browN, since `B` is blue; red is `G` because it was first
taken for green), and `.` for one not
set -- not yet, or not used this round (`InsideOutBoard` in `Protocol.kt`). `-`, a dark band,
is still read, and planned as `.`, but the app no longer sets one: the room's bands are
never dark. A display is in once any of its bands is set. The server turns a colour not in
play into `.`, and refuses a player's colour not in play. The `state` it sends carries
`ioPlayers` and `ioRings` (eight strings), and each player's `colour`.

- **Whole values, numbered**, like everything else on the server: "display 3 is now
  BBG..", never "set band 2". Two phones changing one display at once: the later to reach
  the server wins, on every phone. A change made with the link down is sent once it is back.
- **No plan message.** Every phone plans for itself, so the server never sees one, and an
  older phone in the lobby still fills in displays.
- **A server from before Inside Out** lists no Inside Out lobbies, and hosting there opens a
  Spellinator lobby; the phone notices, leaves it, and says the server needs updating.

The phone's side is `SpellSession` with `game = Game.INSIDE_OUT`, in its own preferences
(`insideout`) so its seat never takes another room's; the screen is `InsideOutScreen`, and
`InsideOutPlans` turns the lobby's board into the planner's.

## Testing

```bash
./gradlew :core:test --tests "*InsideOut*" --tests "*RingReader*" :spell:test :spell-server:test :app:testDebugUnitTest --tests "*InsideOut*"
```

- `InsideOutPlannerTest` (`core`): the worked example the room was described with (blue opens
  the shared display, the other colour waits on it last), every plan on 150 small rooms against every
  order of single hits, dark bands, the rules kept on full rooms with how long each takes,
  the same plan twice, and the room's walks.
- `RingReaderTest` (`core`): the reader on the Spot room's photos, as they are, recoloured band
  by band, with bands put out, and seen at an angle; and the scan's order.
- `ProtocolTest` (`spell`): the messages and `InsideOutBoard`.
- `InsideOutLobbyTest` (`spell-server`): who may set what, colours out of play, the host's
  wipe.
- `EndToEndTest` (`spell-server`): two phones' real session code against the real server,
  one of them setting a display while its link is down.
- `InsideOutPlansTest` (`app`): the board as the planner takes it.
