# Undercover

The Gems, Mines and Link wall again, lit in random colours: three large boards, then one
small shape by itself, then three more boards. The shape, colours and all, is hidden
somewhere in one of the six. The app reads the wall in one pan, finds it, and shows every
phone in the lobby where it is.

**Not yet tried on the real game.** The layout here is as described by a player, and the
reader has been checked on scans of Link, which is the same wall through the same lens. Every
scan saves itself, so the first visit settles whatever is left; see [Replaying](#replaying).

## Playing

1. Everyone opens **Undercover** on the landing page. One player hosts and the others tap the
   lobby, as in [Link](LINK_PUZZLE.md).
2. The host holds the phone sideways, taps **Scan** at one end of the wall and pans to the
   other. The rail counts the boards and lights **Shape** and **Found** as each is seen. A
   sweep back over a stretch that was missed is fine.
3. The scan ends by itself once it has seen both ends, three boards on each side of the shape,
   and an exact match. **Done** ends it sooner, with whatever has been read.
4. Every phone shows the whole wall with its boards numbered from the left, everything but the
   answer dimmed, the shape outlined in white and its twin in pulsing green, with a close-up
   of that board underneath and "Board 4" across the top.
5. The host taps **Rescan** for the next round, which clears every phone.

The other phones have nothing to do but look: the host's phone works out the answer.

## What the answer can say

| Shown | Meaning |
| --- | --- |
| `Board 4` | Every button of the shape is there, the same way up, in one place |
| `turned` | It is only there with the shape rotated. Looked for only when it is not there upright; never mirrored |
| `Fits 3 places` | More than one place matches exactly. The first four are outlined |
| `Not exact. Nearest: ...` | No place matches. The nearest is outlined in amber, with at most a quarter of its buttons different (one, for a small shape). Something was probably misread: rescan. When more than two places are equally near it says `Not exact. 4 close fits` and outlines two |

## How it works

Camera set-up is Link's exactly: 1/250 s, the sensor's lowest ISO, white balance locked. The
code is in `core/.../puzzle/undercover/`.

- `UndercoverFrameReader` finds the lit buttons in a frame and walks from each to its
  neighbours one button apart, which gives it groups on a grid. Groups with dark columns
  between them are joined by the wall's own spacing.
- `UndercoverScanner` places each frame's groups on one map of the wall, by how the picture
  has moved since the last frame, checked by whether the colours agree with what is already
  there; failing that, by searching the map for the colours. Each button's colour is settled
  over every frame that saw it, and named as one of Link's five.
- `UndercoverWall` splits the map wherever a whole column is dark. The shape is the small
  section, 2 to 12 buttons and at most 7 wide, with boards on both sides. How big the boards
  are, how many there are and how wide the gaps are is not assumed.
- `UndercoverSolver` slides the shape over every board: upright, then turned, then nearly.

## The lobby

It is a board on [Spellinator's server](SPELLINATOR.md), its lobbies listed apart under
`undercover`. The host sends one message, `undercover {seq, result}`: the wall, the shape,
the places found and how well they fit, all in one, or null for a new round. The server
refuses it from anyone but the host.

A server from before this mode does not know the game, so **the server has to be updated
first**; until then the phone says so when someone hosts.

## Replaying

Every scan is kept on the host's phone under `files/undercover/<date-time>/`: the frames,
`frames.txt`, `scan.txt` with the reading of each frame, and `board.txt` with the wall and the
answer. `tools/collect-session.sh` pulls them. To run one, or a folder of them, back through:

```bash
./gradlew :core:test --tests '*UndercoverReplay*' -Dundercover.frames=/path/to/undercover
```

It reads Link's scans too, and holds those against Link's own `board.txt`.

To see the answer screen without a wall, open Undercover, host a lobby and
send it a wall, rows split by `/`, a letter a button and `.` for dark:

```bash
adb shell am broadcast -a com.puzzlesolver.app.DEBUG -p com.puzzlesolver.app --es undercoverboard "RYGBP..RY..GRYBP/PGBYR..G...YGPRB/GBRPY......BPGYR"
```
