# Puzzle Solver AR

An Android AR app that pans a camera across a large 2D puzzle painted on a **curved
wall**, builds a flat rectified image of it as you scan, and overlays the solution —
the instant the solution becomes determined, which for some puzzle types is well
before you have finished scanning.

Native Kotlin + ARCore. Every solver is fully local: no network calls, no cloud anchors,
no model downloads. The four online modes, Spellinator, Jumble, Sequence and Jigsaw, talk only to a lobby server you run
yourself. Optimised for throughput; power consumption is deliberately not a
consideration.

## Install

**[Download the latest build][rolling]** and open it on the device. It is rebuilt
automatically on every push to `main`, so that link always has the newest code.

[![Build](https://github.com/gwystylain/AR-PuzzleSolver/actions/workflows/release.yml/badge.svg?branch=main)][actions]
[![Latest release](https://img.shields.io/github/v/release/gwystylain/AR-PuzzleSolver?label=latest%20release&sort=semver)][latest]

Versioned releases, when there are any, are on the [releases page][latest].

[rolling]: https://github.com/gwystylain/AR-PuzzleSolver/releases/download/latest/PuzzleSolver-latest.apk
[actions]: https://github.com/gwystylain/AR-PuzzleSolver/actions/workflows/release.yml
[latest]: https://github.com/gwystylain/AR-PuzzleSolver/releases/latest

It needs an arm64 or armv7 Android 8.0+ phone with [Google Play Services for
AR][arcore] installed — an x86 emulator will not run it, since ARCore ships arm
ABIs only. Because the APK does not come from the Play Store, Android will ask
you to allow installing unknown apps for whichever app opened the file.

Nothing leaves the device except in Spellinator, Jumble, Sequence and Jigsaw, which connect to your own lobby server
and nothing else (see [docs/SPELLINATOR.md](docs/SPELLINATOR.md)). The camera permission is
the only one that prompts; network access, for those four, is granted at install.

Building it yourself, or cutting a new release, is covered in
[docs/RELEASING.md](docs/RELEASING.md).

[arcore]: https://play.google.com/store/apps/details?id=com.google.ar.core

## The core idea

A wall that curves horizontally is a **developable surface** — a vertical extrusion
of a horizontal profile curve, with zero Gaussian curvature. Such a surface flattens
onto a plane with *no distortion at all*. So the app:

1. Fits a vertical cylinder (or plane) to the wall from ARCore depth points.
2. Unwraps it to a flat metric canvas, where `u` is arc length along the wall and
   `v` is height. Distances on the canvas equal distances on the wall.
3. Projects every camera frame onto that canvas, keeping the best look at each texel.
4. Detects the puzzle grid on the canvas — where lines are straight and cell pitch is
   constant, because the canvas is metrically correct.
5. Reads cells and feeds them to an incremental solver as they become readable.

Because step 5 is incremental, a constraint puzzle can be answered from a partial
scan. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for why that is sound and not
a guess.

## Partial versus full scan

The distinction you asked for is explicit in the type system, as
`SolutionPolicy`:

| Policy | Meaning | Used by |
| --- | --- | --- |
| `UNIQUE_COMPLETION_SUFFICES` | Once the clues seen so far admit exactly one completion, unseen clues cannot change it. Answer immediately. | Nothing at present — a sudoku would be |
| `REQUIRES_FULL_SCAN` | Every clue is load-bearing; an unseen one can still flip the answer. Wait. | Mines |

A puzzle like sudoku could be answered the moment its read clues become uniquely
completable — typically long before the whole wall has been panned. The engine still
supports that, though no puzzle in the app uses it since the sudoku and nonogram modes
were removed. Mines waits for the whole wall: it is scanned in one pan, from the green
button to the end, and only then planned.

## The lit walls

Four of the puzzle types are not printed puzzles at all but walls of lit panels in a
darkened room, and each needed its own detection path because none of them has a line
drawn anywhere on it.

- **Mines** — a wall of single-colour RGB buttons; place mines, detonate, clear the
  board. Tap Scan at the green button and pan the wall; the app reads it into a board of
  its own and shows which buttons to mine, in which detonation. See
  [docs/BOMB_PUZZLE.md](docs/BOMB_PUZZLE.md).
- **Gems** — a wall of buttons carrying three concentric rings of colour. Four target
  gems are shown above the wall; you tap them into the HUD and the app rings every gem
  that matches as you pan. See [docs/GEM_PUZZLE.md](docs/GEM_PUZZLE.md).
- **Terminal** — a wall of split-flap displays each showing a three-digit number. A ball
  takes the lowest number showing and that display clears, over and over until the wall
  is empty. The app outlines the lowest number in green and the second lowest in yellow.
  See [docs/TERMINAL_PUZZLE.md](docs/TERMINAL_PUZZLE.md).
- **Link** — the Gems and Mines buttons lit in 3x3 panels, two bands of them, every
  pattern twice; press a panel and then its twin, and the whole wall goes dark at the first
  press. Played as a lobby: the host taps Scan at one end and pans to the other, the app
  pairs every panel, and every phone in the lobby gets its own panels to press -- alone the
  shortest walk; two players split every pair; three or more, the host walks one panel of
  each pair from an end while the rest take the twins in turn, each warned when it is not
  their turn and shown their next panel. The host steps through one pair at a time. Any
  number of pairs -- the practice game has 14 or 16, the room's easier levels 8 or 12. See
  [docs/LINK_PUZZLE.md](docs/LINK_PUZZLE.md).
- **Undercover** — the same wall as six boards of random colours with one small shape by
  itself in the middle, and that shape hidden in one of the six. Played as a lobby: the host
  scans as in Link, and every phone shows the wall with the hidden shape picked out. Not yet
  tried on the real game. See [docs/UNDERCOVER.md](docs/UNDERCOVER.md).

**Spot** is a fourth camera room, and not a wall at all: a screen shows one picture after
another, each with one thing changed. You take seven photos, one per picture, and the app
gives all seven back straightened with the difference in each boxed. It never needs the
original picture: each pixel of it is in six photos out of seven, so the per-pixel median
of the photos is the original, and what a photo has that the median does not is its
difference. Most of the work is lining the photos up on the picture itself, trusting the
screen's outline only roughly, because on the phone it can come back round the neon.
A Reset button is always one tap away. It is played as a lobby on the Spellinator server:
the host takes the photos, and the answer goes to every phone in the lobby, the boxes at
once and the pictures after them; a phone can also play it alone when there is no server.
See [docs/SPOT_PUZZLE.md](docs/SPOT_PUZZLE.md).

Two more rooms, **Strategy** and **Gridlock**, are in the app without any camera at all.
Their stages are fixed, so the app carries a transcription of every level, works out the
pressing order for each stage, and splits it between the players so that independent
parts are pressed at the same time. See [docs/STRATEGY_PUZZLE.md](docs/STRATEGY_PUZZLE.md).

**Spellinator** has no camera either, and is online. Each player types
the letters they can see on their own phone, the phones meet in a lobby on a server run in
Docker on the NAS, and every phone shows a word of the chosen length, from the Collins
word list, that the team's letters spell together, each letter in the colour of the player
who has it. The first word found is held until a player clears their letters. A host can
also open a variant lobby for one level of the room: **One and Done 2.0** (level 4), three
words over three waves with no letter used twice, the suggestions spending the rarest letters
first; **Tic-Tac-Toe** (level 2), where every word has an O or an X; or **Levels 6+**,
where no word uses a letter twice. Lobbies need no
accounts: host, and the others tap to join. The design is built around phones on cellular
dropping their connection, and around latency: a keypress reaches the other phones in one
round trip. See [docs/SPELLINATOR.md](docs/SPELLINATOR.md).

**Jumble** is the same word list played alone. One player types the jumbled letters, every
one of them, and the phone shows each word that uses all of them exactly once -- no length
to pick, since the word is as long as the letters, and repeats count. It asks Spellinator's
server, since that is where the word list lives, and needs no lobby. See
[docs/SPELLINATOR.md](docs/SPELLINATOR.md#jumble).

**Sequence** is a board of numbers on Spellinator's server, with its lobbies listed apart:
a row of seven slots for each wall -- north (the door), east, south, west. Anyone taps a slot
and types the one- or two-digit number they can see on a phone keypad, and the host taps
**Count** to light the numbers one at a time, lowest first, shading each one passed, on
every phone at once. See [docs/SEQUENCE.md](docs/SEQUENCE.md).

**Jigsaw** is the floor room, on the same server with its lobbies listed apart: a green box
on the floor holds coloured shapes, and pieces in the same colours lie at both ends of the
room. Three photos -- the box and each end, taken by anyone with the phone's own camera app
-- are each read on the phone that took them into a grid of lit cells, checked and touched
up over the photo, and shared; every phone then shows which pieces make each shape,
numbered on the box and on the ends alike. Pieces turn but never mirror, and green is only
ever the box. The photo stays on the phone; only the grid is sent. See
[docs/JIGSAW.md](docs/JIGSAW.md).

**Inside Out** is a room of eight displays, each framed by five bands of light in the
players' colours, where only the outermost band still lit can be cleared, by its own colour.
On the same server, with its lobbies listed apart, the host says how many play (two to five:
blue, orange, pink, red, brown) and scans the displays one after another with the camera,
which fills them in on every phone's map; each player taps their colour, and anyone can
correct a display by tapping it. Once every display is in, every phone works
out the quickest way to clear the room, and each player steps through their own route with
Next and Back: on the map a light runs round the bands to hit, and one pulsing arrow comes
in from the display before. See [docs/INSIDE_OUT.md](docs/INSIDE_OUT.md).

Gems, Terminal and Spot do **not** use the AR pipeline. All three own the camera directly
and read each frame in image space with no pose, wall fit or canvas. Gems does because
ARCore will not let it set an exposure the gem rings are visible at. Terminal does because
the wall changes while you are reading it, and a mosaic of a wall taken at different
moments would answer with a number that is no longer on it. Spot does because it compares
photos of a flat screen, which line up on the screen itself.

Gems is the one mode where the app answers a question the *user* asked rather than one
the wall poses, so it has no "solved" moment — the answer is a live count of matches
that narrows as you enter more of a target. Terminal has no solved moment either, for a
different reason: the answer is where to look next, and it changes every few seconds.

Mines and Gems needed something the rest of the app never did: **control of the
camera**. A dark room full of bright LEDs is exactly the scene auto-exposure gets wrong,
and at the exposure the camera picks for itself half of every gem carries no colour at
all. (Terminal went the same way for a different reason: the phone's metering over-exposes
its panels until the digits bloom, so its reader meters the displays itself and sets the
exposure from that. See [docs/TERMINAL_PUZZLE.md](docs/TERMINAL_PUZZLE.md#metering-the-wall).) The app
takes the camera over through ARCore's shared-camera mode, exposes the dials in the HUD,
and closes a loop from the solver's own measurement of how much colour survived back to
the shutter.

**ARCore discards that request** — on the current 1.54 release as well as 1.48, while the
same request through plain Camera2 is honoured exactly, so it is ARCore rather than the
phone and it is not a bug waiting to be fixed. Gems therefore runs on its own Camera2
source with no ARCore at all, where a manual 1/250 s at ISO 100 is honoured to the
microsecond. Mines has since moved to the same source, alternating that exposure with a
brighter one so it can count the unlit buttons as it pans.
The app detects it, says so, and stands the loop down rather than throwing scans away for
nothing. Gems therefore cannot yet work in that room through ARCore. The measurements,
the probe that isolates it, and what would have to change are in
[docs/CAMERA_CONTROL.md](docs/CAMERA_CONTROL.md).

## Status

**Builds clean, all unit tests pass.** The capture path, the HUD, the Gems controls and
the exposure plumbing have all been exercised on a CPH2655, and **Terminal has been run
there end to end** — 32 displays found, the two lowest numbers outlined on the right
panels, the ranking steady on every heartbeat — against the reference clip played back on
a monitor. Link was scanned in the room on 2026-11-30 and read and paired the wall well;
its team plans have not been played there yet.

- `./gradlew :core:test` — 310 tests, 310 passing, including a whole terminal wall read
  off a real frame and nine rounds of Spot
- `./gradlew :app:testDebugUnitTest` — 66 tests, 66 passing (camera tuning, the
  auto-exposure loop and the preview geometry, all pure state machines and maths)
- `./gradlew :spell:test :spell-client:test :spell-server:test` — 178 tests, 178 passing
  (one more skips unless pointed at a deployed server), including the phone's connection
  code against the real lobby server through a proxy that drops and stalls connections
- `./gradlew :app:assembleDebug` — succeeds, zero compiler warnings, ~10 MB debug APK

Verified against JDK 17.0.20 (Temurin), Gradle 8.13, AGP 8.9.1, compileSdk 35 on
Windows 11. See [docs/SETUP.md](docs/SETUP.md).

What that does and does not tell you: the geometry, solvers, grid detection and the
whole capture pipeline compile, and the logic that can be tested off-device is tested.
The AR half has still never met a real wall — the mosaic has never accumulated one, and
no glyph has been classified off a canvas. Detection and glyph reading are further along:
Gems and Terminal are both tested against real frames off the real walls, Terminal's test
reads all 96 digits of a 32-display wall out of one camera frame, and Terminal has now
done the same thing live on the phone.

The two things that will need real-world tuning rather than debugging:

- **Glyph classification.** The template matcher in `TemplateGlyphClassifier` is only as
  good as its templates. Terminal ships templates built from the wall's own digits,
  which took it from 46 misread digits in 1860 to 2 — see
  [docs/TERMINAL_PUZZLE.md](docs/TERMINAL_PUZZLE.md). A new digit puzzle would want the
  same, or a small TFLite model behind the one-method `GlyphClassifier` interface.
- **Another puzzle type.** A new wall plugs in as a `PuzzleAdapter` without touching
  capture, geometry or rendering — see [docs/PUZZLE_PLUGINS.md](docs/PUZZLE_PLUGINS.md).

## Testing against recordings

Recording and replay is built in via ARCore's Recording & Playback API, not a
homegrown video-plus-pose sidecar. During playback ARCore re-runs its real tracking
over the recorded camera and IMU streams, so poses, feature points and depth behave
exactly as they did live. A recording is a faithful regression test of the whole
stack.

- **Record** — the Record button writes an MP4 dataset to
  `/sdcard/Android/data/com.puzzlesolver.app/files/sessions/`.
- **Replay last** — re-runs the most recent recording through the identical pipeline.

Replay runs as fast as processing allows rather than in real time, so a 40-second
capture does not take 40 seconds to re-test.

**Open video** takes any MP4, but be aware of the limit: a plain MP4 carries no camera
pose, and the whole pipeline projects frames onto a world-anchored wall. With no pose
there is nothing to project onto, so that path currently previews frames and leaves
accumulation, detection and solving idle — and the HUD says so rather than pretending.
Making arbitrary footage useful means adding vision-only tracking (frame-to-frame
motion from feature correspondences, chained into a relative trajectory). Deliberately
not faked, because a wrong pose silently produces a smeared canvas and wrong answers.
Decoding, intrinsics and the GL path are all wired; supply a non-null pose in
`FrameData` and the rest engages unchanged. See `VideoFrameSource`.

**Record your own scans and replay those** — that path is complete and faithful.

For the parts that do not need a device at all, `:core` is a pure-JVM module with no
Android dependencies:

```bash
./gradlew :core:test
```

## Layout

```
core/                      pure JVM, no Android -- unit-testable in milliseconds
  math/                    vectors, poses, pinhole intrinsics
  surface/                 WallSurface (plane + cylinder), WallFitter (RANSAC)
  canvas/                  canvas spec, coverage map
  image/                   GrayImage and the image ops detection needs
  grid/                    GridModel, GridDetector
  solve/                   IncrementalSolver, SolveOutcome, SolutionPolicy
  puzzle/                  PuzzleAdapter, cell reading, glyph classification
    bombs/                 the mines wall -- see docs/BOMB_PUZZLE.md
    gems/                  the gem wall, read per frame with no pose at all
                           -- see docs/GEM_PUZZLE.md
    terminal/              the number wall, also read per frame with no pose
                           -- see docs/TERMINAL_PUZZLE.md
    link/                  the panel wall: read in one pan, paired, and the shortest
                           walk through the pairs, alone or split between a team
                           -- see docs/LINK_PUZZLE.md
    undercover/            the same wall as boards and one small shape: read in one pan,
                           and the shape found in the boards -- see docs/UNDERCOVER.md
    strategy/              the orange-tile rooms, Strategy and Gridlock: bundled stages,
                           the pressing-order search and the split between players, no
                           camera -- see docs/STRATEGY_PUZZLE.md
  PuzzleEngine.kt          detect -> read -> solve, platform-free
spell/                     Spellinator's protocol, limits and word finder, shared by both
                           ends, and Sequence's board -- see docs/SPELLINATOR.md and
                           docs/SEQUENCE.md
spell-client/              the phone's connection to the lobby server: reconnects, resumes;
                           and Jumble's, which asks it for anagrams
spell-server/              the lobby server (Ktor), its Dockerfile and TrueNAS app YAML
app/
  frame/                   FrameSource: live ARCore, AR dataset replay, plain video,
                           and a pose-free Camera2 source with a real exposure dial
                           -- see docs/CAMERA_CONTROL.md
  surface/                 WallTracker -- pools points across frames, refits
  render/                  canvas accumulator, camera background, AR overlay, glyph atlas
  pipeline/                ScanPipeline -- GL thread and solver thread, wired together
                           AutoExposure -- solver-driven exposure search
  ui/                      Compose: the landing page the rooms are picked from, the
                           scanning HUD with the Gems target controls, the
                           Strategy guide screen, the Spellinator lobby and Jumble
  record/                  where recordings live
  spell/                   Spellinator's and Jumble's network callback, and the saved seat
tools/
  strategy/                the room transcriptions and the script that turns them into
                           core's bundled stage file
```

## Performance shape

Roughly, per frame at 60 fps:

- Camera image stays on the GPU as an external texture; it is never copied to the CPU.
- One draw of a 129² surface mesh warps the frame onto the canvas. Per-texel
  best-sample selection is done by the depth unit (`gl_FragDepth = 1 - confidence`),
  so there is no read-modify-write and no second pass.
- Readbacks are asynchronous through PBOs with fences. A synchronous `glReadPixels`
  would stall 10–20 ms on a mobile tiler and eat the frame.
- The canvas is mirrored to the CPU a few 256² tiles per frame, only where coverage
  changed — about 512 KB/frame, refreshing the whole canvas roughly twice a second.
- Solving runs on its own thread at ~4 Hz against a frozen copy of the canvas, with a
  12 ms budget per step and `Pending` returned rather than overrunning it.

Details and the reasoning behind each choice are in
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).
