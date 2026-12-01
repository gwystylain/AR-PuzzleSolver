# The bomb puzzle

A wall of RGB buttons, 7 rows by 64 columns. Press a black (unlit) button to
place a mine; press the green button to detonate every mine at once. Clear all the
white buttons (one hit) and blue buttons (two hits) within a fixed number of mines.

**How it is used.** Pick *Mines* on the landing page, stand at the green button with all
seven rows in view, tap **Scan**, and pan slowly right to the end of the wall. The app
reads the whole wall into a board of its own, plans the fewest mines, and shows the
answer on that board -- every button numbered from the green, each one to mine ringed and
numbered by its detonation. A misread is a tap on the board, not a rescan. Nothing is
drawn on the wall any more; the next section says why, and how the pan becomes a board.

## Scanning the wall in one pan

Until 2026-10-23 Mines ran on the AR pipeline: ARCore fitted the wall, a mosaic
accumulated as the user panned, and the plan was drawn back onto the wall through the
camera. It is replaced by something much smaller, for three reasons:

- **The answer needs the whole wall anyway.** The planner cannot say anything until the
  last button is read (see [What the solver returns](#what-the-solver-returns)), so there
  is no moment where an overlay helps before the scan is over -- and after it, holding
  the phone up to the wall to see which button to press is worse than looking at a board.
- **Colour reads better at Gems' exposure**, and ARCore will not set one
  ([CAMERA_CONTROL.md](CAMERA_CONTROL.md)). Gems moved to its own Camera2 source for that
  reason and now reads its LEDs reliably; Mines follows it.
- **The wall has a landmark.** The green button is always in the first column, third row,
  so a board indexed from it is the same board every round, and "column 23, row 4" is a
  button the user can walk to. The wall's two-column panels, drawn the same way on the
  board, make the count easy.

### Played as a lobby

From 2026-12-01 Mines is a lobby on the Spellinator server (`GameMode.MINES`, browsed as
`mines`), alongside Sequence and Jigsaw. Whoever hosts scans the wall as before; the board
goes to the lobby the moment the scan ends, and every phone in it sees the board and the
plan.

- **Anyone corrects the board.** A tap on a button steps it black, white, blue, red and
  round again (`MinesBoard.next`) -- never magenta, since no mine is on the wall when it is
  scanned -- and the green is never changed. One button a message (`mines_cell`), so two
  players correcting different buttons at once both stand.
- **Anyone sets the round's mines** (`budget`), while the host scans or after. **Nothing is
  planned without one.** The host's New round clears the board and the budget together.
- **The host's phone plans**, for everyone (`MinesLobbyPlanner`): one phone, because the
  search is random and on several threads, and two phones could find two different plans of
  one size. Every correction and budget change is a new revision of the lobby (`minesRev`);
  a plan names the revision it answers, the server keeps only the plan for the board as it
  stands, and a new revision stops the host's search for the old one.
- **The plan is the fewest detonations the budget can be spent in** (`BudgetPlanner`), not
  the fewest mines: a detonation is the whole team pressing buttons and then green, and the
  room counts mines, not detonations. The host's phone has 15 s. First the model's passes,
  for at most a tenth of that (1.5 s): a plan to start from. If that is over the budget, the
  real-detonation search for fewer until it fits; then one detonation fewer at a time with
  the whole budget to spend -- spare mines make a plan easy to find -- and every mine that
  does nothing pruned. Held to a budget the search **never gives up early**: looking for
  the fewest mines, a thread gives a size twelve failed restarts and moves on, but here
  the size that is hard is the one that matters, so it restarts until the time is up (see
  [below](#planning-to-a-budget)). **Only the final plan is sent**: the team starts
  pressing as soon as a plan is on screen, so one that could be replaced seconds later is
  worse than none (the user, 2026-12-01). Until it comes, every phone says the plan is
  being worked out. A revision is planned once, and the server keeps the first plan sent
  for it: on the phone, a second search of the same revision once replaced a six-mine plan
  with a worse one 35 s after the first had arrived. On the 2026-11-30 wall that needed
  nine mines on the model, six mines are planned in two detonations, and twelve in one
  (eight of them used).
- **Over budget** is said plainly, with the cheapest plan found shown for what it is.

The lobby keeps the board, budget and plan in memory, like every other lobby; the server
does no planning. Corrections, the budget and the host's board and plan are kept on the
phone and sent again until the server has them, as Jigsaw's regions are.

### Held sideways

From 2026-11-24 the screen is held in landscape while Mines is up, either way round and
whatever the rotation lock says; every other mode goes back to the manifest's choice. The
wall is 7 buttons by 64, and every room visit until then was scanned upright, with the
buttons about 62 px apart in a 540x960 frame:

| | upright | sideways, same distance |
|---|---|---|
| Columns in view | about 9 | about 15 |
| Time a column stays in view at 3.5 columns a second | 2.5 s | 4.4 s |
| Height the seven rows take | 40% | 70% |

So the count gets nearly twice the looks at every button and twice the lit buttons to
find its place again by -- on the second scan of 2026-11-14 one or none were in view in
42% of the lattice frames. The price is room above and below: if 70% is too tight to
hold steady, standing a sixth further back still shows 18 columns at 60%. The frame is
the same 518,400 pixels either way, so a frame costs what it did. Nothing in the
scanner cared which way up it was -- its rendered pans were always wide frames -- and
the camera follows the display, a half turn between the two landscapes included.

While aiming and scanning, everything on the camera sits in a rail down the right-hand
side, about a quarter of the screen's width, leaving the preview its full height for the
seven rows. Strips across the top and bottom were tried first and took two fifths of the
height -- and the preview, filling a screen wider than the camera's 16:9, already loses
a tenth of the frame top and bottom -- so the top and bottom rows would have sat under
them.

The answer is the wall's shape too: the whole-wall map sits beside the title, and the
board's buttons are sized so all seven rows fit the screen's height, between 26 and
40dp each.

Seen on the phone at a desk on 2026-11-24: picking Mines turns the screen sideways and
Back turns it upright again; the rail fits with the phone's own text size; and the first
scan of 2026-11-14, shown as the answer, has all seven rows on screen with 26 columns at
once where upright showed about nine. A board can be put on the answer screen without a
wall, for exactly that: `adb shell am broadcast -a com.puzzlesolver.app.DEBUG -p
com.puzzlesolver.app --es minesboard "<row 1>/<row 2>/.../<row 7>"`, in `board.txt`'s
letters. It is planned as a scan would be, and filed with no scan.

### Two exposures, alternating

Gems' exposure (1/250 s at floor ISO, white balance locked) keeps an LED's face in
colour, and leaves every **unlit** button black. Measured on a Gems frame at that
exposure, an unlit button sits at a luma of about 8 against a panel of 2. But unlit
buttons are most of what there is to count columns by: on the reference pan, stretches
of ten columns and more have nothing lit at all.

So the camera alternates, frame by frame, as one repeating burst
(`Camera2FrameSource.writeAlternating`):

| frame | exposure | goes to | used for |
| --- | --- | --- | --- |
| lattice | 1/250 s at ISO 3200 (two stops under the phone's own choice for the reference pan) | preview and scanner | every button's position; lit or not |
| colour | the LED-wall preset, as Gems | scanner only | the colour of each lit button |

The preview shows only the lattice frames, because a preview strobing between the two
is unwatchable. Each frame is tagged with its request and read back by sensor timestamp;
the two kinds get a ready slot each in the hand-off, because one slot refilled at the
preview's rate would only ever hold one kind. The lattice frames start at 1/60 s and
ISO 6400, the brightest they may go, because the room has needed that every time. While
aiming they steer a stop at a time (up to five darker, and back) to keep the unlit buttons
between 45 and 205; during a scan they are left alone, because a retune stops the camera for
a moment and the count cannot afford a gap. A lattice frame still too dim is lifted by
the scanner before the buttons are looked for in it (`WallScanner.liftDim`), and the
steer logs when it wants more light than it may take. A camera without manual control sends one exposure, every
frame is a lattice frame, and colour falls back to the glow (below).

### Counting the columns

`WallScanner`, in `core`, testable at a desk:

1. **Find the buttons** in each lattice frame (`GemBlobDetector`, as Gems), take the
   camera's roll off, group the discs into columns -- dropping any disc a third of a pitch
   off its column's line -- and find the rows across the whole frame: each disc linked to
   the one level with it a column or two back, the chains joined up across glare, and the
   seven adjacent, evenly spaced chains that run through the most columns taken as the
   rows. All seven rows have to be in view. Every cell's position comes from where its
   column's line crosses its row's, so a lit button too bloomed to be found as a disc is
   still where it should be. (Rows used to be taken off any one column of exactly seven
   discs; see [In the room, 2026-11-07](#in-the-room-2026-11-07) for why not.)
2. **Place the frame on the wall.** Every button of the last placed frame is moved on
   by the pan's velocity and each disc in this one votes for the column offset that puts
   it next to one. A slow pan moves a fraction of a column between frames, so the vote is
   lopsided. When the lit buttons contradict the winning offset -- the vote can only be
   wrong by a whole column, and a whole column moves every lit button off the ones
   already recorded -- the neighbouring offset that agrees with them wins.
3. **Find the place again** after losing it. Past 0.6 s untracked the velocity says
   nothing useful, and only the lit buttons can place a frame: it is matched against the
   board read so far, and accepted only if exactly one offset puts two or more lit
   buttons on lit buttons and none on dark ones.
4. **Anchor on the green.** Columns are counted from wherever the scan starts until a
   cell reads green; that cell is column 1, row 3, and everything is renumbered from it.
5. **Find the end.** The wall just stops. A frame whose last column is whole and has a
   pitch and a half of clear panel after it, inside the frame, three frames running, is
   the end. The count is then checked against the 64 the wall has, and the board says so
   if it differs.

Every look at a cell is a vote -- lit or not, and if lit, which colour -- and the board is
the vote. A face reading counts for 1, a glow reading for 0.35, and a cell's colour is
the face's verdict whenever there is one. A split vote is *unknown*.

**Measured on `testVideos/Mines/mines1.mp4`**, a single-exposure pan of the whole wall
on the phone's own camera app, at 10 frames a second and 270x480 (the fixture
`core/src/test/resources/mines/pan`): it counts exactly 64 columns from the green to the
end, and reads every one of the 21 lit buttons the right colour on every look, against a
board read by eye off full-resolution crops of each. At 7.5 frames a second it still
counts 64; at 5, the first step of that pan is more than a column and position alone
cannot tell which. The phone reads both kinds of frame each time the preview advances,
which should keep it well above 10.

**Measured on a rendered pan** (`WallScanPanTest`), alternating as the app does, with
the lattice frames' blooms all plain white so every colour on the board has to have come
from the colour frames: the whole wall reads exactly, an armed mine included. Black out
a second of it mid-pan and the count is lost, then found again by the lit buttons.

### Reading colour

**At the colour exposure, off the face** (`ButtonFace`). Gems' vote with the rings taken
out: every texel bright enough to be LED votes, white if barely saturated, otherwise for
the nearest hue -- red 352, green 146, blue 198, measured on the gem wall on this camera
at this preset, and an armed mine (red *and* blue) at 275 between them.

**White against blue is then settled across the whole wall**, not button by button. The
face vote calls a texel white below a fixed saturation, which holds only while the camera
renders a white LED white -- and white balance is locked at whatever the camera began
with. In the room the faces measured:

| | white | blue | red | green |
|---|---|---|---|---|
| 2026-11-07 | (125, 113, 157), sat 0.27 | (46, 110, 203), sat 0.77 | (175, 24, 39) | (16, 147, 16) |
| 2026-11-12 | (60, 106, 194), sat 0.70 | (27, 111, 224), sat 0.88 | (150, 14, 15) | (14, 181, 124) |

On 2026-11-12 every white crossed the line and read blue; on 2026-11-07 the whites were
three hundredths inside it. But in each scan the two kinds stand far apart from each other,
red over blue 0.27-0.34 against 0.12-0.14 and 0.79-0.82 against 0.22-0.25, because a tint
moves them both. So every cell read white or blue (or split between the two) carries the
median red over blue of its face looks, and the scan is divided where those ratios best
fall into two groups on a log scale -- if the groups' middles are at least 1.8 times
apart, there is a clear gap where they meet, and the bluer group has red under half its
blue. A wall of only whites, or only blues, keeps the face vote; if its buttons all sit
between the two (red over blue 0.26-0.6) the board says to check them. When the split
changes anything the board says so too.

**At the lattice exposure, off the glow.** The fallback, and what the reference pan can
test. The face of a lit button is clipped there, so the colour is read off the light it
throws on the panel, the way the original classifier was -- but against the **panel's own
colour, taken from between the unlit buttons in the same frame**, not against the panel
right round the button. That change is the difference between working and not. A green
or blue LED lights its whole neighbourhood, so the panel next to it is already its
colour: the green's surround measured (23, 134, 40) against a panel of about
(45, 43, 78), and subtracting it subtracted the answer -- the green came back unnamed and
the blues flickered between blue and unknown. Measured against the frame's panel and
named by hue, on the reference pan: whites at saturation 0.09-0.22, every colour above
0.66; blue at 207-211 degrees, red at 344-349, green at 117.

### What is planned

The board goes to the same planner as before, with the same budget. A cell nobody could
read is planned as a **red hazard**: it might be anything, red is the one thing a ray
must never land on, and so it is the only assumption that cannot lose the room. The board
shows it as a "?" for the user to look at and tap. On the reference wall the plan is five
mines in two detonations, found in about a third of a second, and checked by detonating
it against the board read by eye.

A button read **magenta** is reported unknown too. Magenta is an armed mine, and the wall
is scanned before any mine goes down, so whatever reads that colour in a scan is not one --
and read as armed, it is a cell the planner fires straight through.

### Keeping the evidence

Every scan writes itself to the phone under `files/mines/<date-time>/`: the frames it read,
at the size it read them and JPEG quality 95 (around 100 KB each, so a scan is tens of
megabytes), `frames.txt` saying when each was taken and which kind it was, `scan.txt`
with the scanner's reading of every frame and every lit cell, and `board.txt` with the
board, each correction made by hand, and each plan. `tools/collect-session.sh` brings them
off, and `MinesReplay` runs one back through the scanner at a desk:

```bash
./gradlew :core:test --tests '*MinesReplay*' -Dmines.frames=/path/to/mines/20261023-190000
```

### Verified on the phone, at a desk

Run on the CPH2655 on 2026-10-23, pointed at a desk and a monitor rather than the wall:

- **The burst is honoured.** Colour frames asked 1/250 s at ISO 100 and got it; lattice
  frames asked their own exposure and got that, read back separately. Half the frames
  read were lattice frames, and the saved ones average a brightness of 50 against the
  colour frames' 5. Frames come out upright.
- **Every frame is read.** 27 to 30 frames a second during a scan -- 14 or so lattice
  frames, against the 7.5 the count needs -- at about 7 ms a frame to turn upright and
  7 ms to scan an empty view. Two things had to change to get there, both found by this
  run. Taking two frames a dispatch managed only 7.5 lattice frames a second; taking all
  that are waiting fixed it. And the camera thread was at 70% of a core converting every
  frame a byte at a time; reading the chroma a row at a time took it to 17%.
- **The aiming steer** pushed the lattice two stops brighter with the phone face down on
  the desk -- a black frame, read as a room too dark. It now only brightens a black frame
  when the colour frames show lit buttons, which a phone pointed at the floor never has.
- Some seconds after a scan ends, the phone's own clocks drop and both costs roughly
  triple; the rate stays above 20 frames a second.

### In the room, 2026-10-27

The first scan of the wall itself found nothing. The colour frames were right -- the
LED-wall preset, only the lit buttons showing -- but the room was far darker than the
reference video the lattice default was set from. The steer took both of its stops in
five seconds (1/250 s at ISO 3200 to 1/125 s at ISO 6400) and stopped at its limit, with
the unlit buttons at 15-30 on a panel of 5. The button finder keeps a pixel only if it
clears its local background by a fixed twelve levels, and half the buttons sat under that
line: not one lattice frame in 147 found a column of seven, and the green was never seen.

Replaying that pan at a desk (`MinesReplay`) with the lattice frames scaled up settles
what it needed: at 1.5 times the light the wall was found in 78 frames of 147, at twice
the light in 145. So the steer may now take a third stop -- 1/62 s at ISO 6400, as long
as a lattice frame may run before a pan smears it, and that doubling exactly -- and the
scanner lifts a dim lattice frame toward a 99th percentile of 95, at most threefold,
before looking for buttons in it. Lifted, the pan as shot finds the wall in 146 frames of
147 and the green on the first. Scaling only stretches what the sensor recorded, so this
works because the fixed line and not the noise was in the way; the camera is still steered
toward real light, measured on the frame as it arrived. `WallScannerTest` holds the pan's
first 40 frames (`mines/dim-room`) to finding the wall in 18 of their 20 lattice frames.

Two smaller things came out of it. The steer's step count was never reset, so a second
visit to Mines in one session would have started at the default already counted three
stops up, unable to brighten; it is now counted from wherever the lattice frames last
started. And the steer logged under a tag the phone's log capture did not record, so the
run left no trace of it; that tag is captured now.

### In the room, 2026-11-07

The first whole scan of the wall: green to end, all 64 columns, a plan of five mines in one
detonation. The user then set one cell by hand and called the scan close but a few
buttons out. Its frames and log are in `testVideos/phone-backup/2026-11-07/`.

- **The middle of the wall has a sparse row of buttons above the seven** -- every other
  column, half a column across, a little under a pitch up. Rows were taken off any single
  column of exactly seven discs, and that rule failed there: an extra disc made its column
  eight and useless, or, where a neighbour's glare had swallowed the bottom disc, made it
  seven again with every row one too low. Tracking weakened from 7 s and was lost three
  times, each time found again on only two or three lit buttons. Rows are now found across
  the whole frame (above), and `WallScanPanTest` renders that wall -- extra row, bottom
  discs lost in glare -- and reads it exactly, where the old rule lost the count for good.
- **Glare.** The room was so dark that the lattice steer had gone to its limit, 1/62 s at
  ISO 6400, and every lit button bloomed over its neighbours: discs hidden, and stray lit
  readings in the cell beside a real one, outvoted but there.
- **One button read pink-magenta**, hue 322 against the reds' 354. The board called it an
  armed mine and the plan fired diagonally through it. The user believes it was a two-hit
  mine. Whatever it is, magenta in a scan is now unknown, and planned around.
- **The positions held up.** Every lit button was logged in one cell frame after frame,
  and the count ended on 64. Replayed with the new row finder, the frames as saved -- half
  size, which loses the faint discs, so the old finder lost the count at 7 s -- track to
  column 64 and give the phone's board cell for cell. Which buttons the user saw out of
  place is not yet known.
- **The saved frames could not be replayed faithfully** at half size. They are now saved
  at full size, so the next scan replays as it ran.

### In the room, 2026-11-12

Three scans, frames and log in `testVideos/phone-backup/2026-11-12/`. The user reported
that the app placed more mines than the room allowed, and that they had tapped the camera
buttons because the green was not being found.

- **The green was not found because the lattice frames were three stops too dark.** The
  steer started from the old default, 1/250 s at ISO 3200, took one stop up, then a single
  frame reading the buttons at 239 with the frame itself at 15 -- lit LEDs standing in for
  the unlit buttons in the median -- took it straight back down. The scan ran with the unlit
  buttons at 7-15; no lattice frame in 180 found the wall well enough to see the green.
  Every visit to the room has now needed 1/60 s at ISO 6400 (unlit buttons at 40-80), so
  that is the default, the brightest a lattice frame may go. The steer only darkens from
  there (five stops, to two under the old default) and brightens back. It takes a change
  only after six lattice frames in a row ask for it, and it reads the buttons' lower
  quartile, not their median.
- **The second scan is not evidence of anything.** Colour + had been tapped four times
  (1/250 s to 1/15 s) and every blue LED clipped and read white. The Colour buttons are
  gone from the Mines screen; only the lattice exposure can be stepped by hand.
- **The third read seventeen blues; fourteen were whites** tinted by the locked white
  balance (the table above). Blue takes two hits, so the planner was asked for 34 hits
  where there were 20 and gave 11 mines. Replayed (the frames are full size, and the
  replay gives the phone's board cell for cell), the split reads 14 white and 3 blue. The
  plan is 5 mines over two detonations. `WallScanPanTest` renders a wall in that scan's
  colours: every white reads blue by the face vote alone, and the split reads the wall
  exactly.
- **The exact search gave up on that board** at its node budget and handed over greedy's
  11. Its bound assumed a mine could land 8 hits, and no cell there reached more than 4,
  so it cut nothing. It now sums the best per-cell gains. The board as read plans at 10,
  the proven minimum for one detonation.

### In the room, 2026-11-14

Two scans, the first on the build with the white/blue split and the bright lattice
default; frames and log in `testVideos/phone-backup/2026-11-14/`. The user called the first
perfect, and said the second lost track and struggled to solve.

- **The first** found the green at once, tracked every lattice frame of 217 to the end,
  and read 14 white, 3 blue and 3 red -- the split turning all 14 whites back from blue,
  as on 2026-11-12. Its plan was 5 mines in 3 detonations.
- **The second lost the count for fourteen seconds**, a third of the way along. Its
  lattice frames were dimmer, and as the pan reached a stretch with six lit buttons in
  view their glare took over the 99th percentile the dim-frame lift was set by. The lift
  fell from about two to barely one, the dim bottom row dropped under the finder's line,
  and frame after frame found only six rows. The user panned back and forth until it was
  found again. The lift is now set off the 95th percentile, which the unlit buttons hold
  (see `WallScanner.liftDim`); replayed, the same pan tracks 295 lattice frames of 300
  where it tracked 170, and the 2026-11-07 pan 211 of 248 where it tracked 142.
- **Its board was right regardless.** Checked by eye against the frames across the
  stretch it lost, and read the same with the tracking fixed: 10 white, 1 blue, 3 red.
  Its plan was 3 mines in 2 detonations, found in 20 ms, and it clears that board under
  the practice game's rules. Its second round puts a mine on (20, 6), the white button the
  first round destroys; the user confirmed the room allows that, as the practice game does.
- **Distance was not the difference.** Both scans were held alike: buttons 61-63 px
  apart in the 540-wide frame, eight columns in view, the seven rows filling about 40% of
  its height -- as on 2026-11-12 and 2026-11-07. The second simply had fewer lit buttons
  (no more than one in view in 42% of its lattice frames, against 23%). Frame to frame the
  count follows every button, lit or not; lit ones matter only for finding the place again
  once it is lost.
- The steer logged "wants brighter but is at its limit" on every frame rather than once:
  it took the lattice exposure as unsteered until its first change, and at the brightest
  default there never is one.

### In the room, 2026-11-19

One scan, on the build with the 95th-percentile lift; frames and log in
`testVideos/phone-backup/2026-11-19/`. The user reported it lost track part way, on the
unlit part of the wall.

- **The wall was mostly dark**: three lit buttons in the first sixteen columns, then
  nothing for a long stretch. The scan tracked to column 23 in five seconds, and then
  refused nearly every lattice frame for a minute -- "lit buttons disagree with the
  count" -- until it was finished by hand at 31 columns. The 64-second scan also reached
  the 1,200 saved frames the app keeps, so its last four seconds are not on the phone.
- **Nothing there was lit.** The lattice frames, at 1/60 s and ISO 6400, had the unlit
  buttons at about 20, and the room's purple light caught on the ones passing one part
  of the screen: 60 to 120 on the brightest channel, never clipped. A lattice frame
  called a button lit at 60 and two and a half times its typical button, so those glints
  were lit -- 629 of them in the replay -- and each sat on a button the count had just
  recorded dark. Two such in a frame, against no real lit button to agree with, and the
  frame was refused.
- A real lit button at the lattice exposure clips. Across the room's pans of 2026-11-07,
  -12, -14 and -19, the unclipped faces read lit at 150 or more were the faces of lit
  LEDs, the glints 119 or less, so an unclipped face now needs 150. A few saturated
  blues at 133-138 on 2026-11-14 -- a blue LED's spill, or the dim edge of one -- now fall
  short of it, and no board changes for it. Replayed, the scan
  of 2026-11-19 places 513 lattice frames of 601 where it placed 262, tracking through
  the dark stretch to column 30 before the frames turn to the user panning back and forth
  after the loss; the second scan of 2026-11-14 tracks all 300; every other board reads
  as before. `WallScanPanTest` renders a dark wall with forty unlit columns and glints on
  its buttons: the old bar loses the count there, the new one reads it exactly.

### In the room, 2026-11-24

The first visit held sideways: five scans, frames and log in
`testVideos/phone-backup/2026-11-24/`. The user called one good and said the rest lost
track however carefully the camera was held. Every scan stood about as far back --
buttons 47-52 px apart, 16-17 columns in view -- and panned at 100-250 px/s.

- **Lit LEDs read dark.** The room was brighter than on 2026-11-19 (unlit buttons at 50,
  not 20), and the LEDs' faces in the lattice frames came up at 100-150 with a fifth to
  two fifths of them clipped: short of the half clipped that made a face lit outright, and
  of the 150 bar added for the glints of 2026-11-19. Read dark where the count had them
  lit, two at once refused the frame ("lit buttons disagree with the count") and the scan
  was lost within seconds. Joined to the boards, every lit LED clips at least partly and
  nothing else does, so lit is now a tenth of the face clipped; the 2026-11-19 glints,
  never clipped, stay unlit. A frame bright enough for its unlit buttons to sit near
  clipping still takes half a face -- the reference footage, where they sat at 190 and a
  lit LED's glare partly clips its neighbours -- and the room's frames, at 20 to 90, are
  nowhere near. A lit face's colour now comes off its glow, never the face
  itself, which at this exposure is washed toward white.
- **The rows bow.** Sixteen columns of a curved wall, seen at an angle, put more than a
  pitch of sag in the bottom row across a frame, and straight rows put the buttons near
  the frame's edges beside their discs. That refused frames too -- and it lost lit
  buttons from the boards of the scans that did reach the end: (35, 7) on the good one,
  (22, 7) and (40, 6) on the other, each plain in frames where it sat mid-screen. Rows
  are now fitted as curves wherever six or more discs span six pitches (see
  `WallScanner.fitRow`), with up to two pitches of bend.
- **Replayed**, the five scans place 435 of 435, 295 of 303, 600 of 600, 332 of 336 and
  427 of 427 lattice frames, where they placed 395, 171, 320, 330 and 176; all three that
  were panned to the end reach it, and the other two follow the pan as far as the user
  went. Every earlier room scan reads its board as before. `WallScanPanTest` has a pan of
  a brighter wall with half-clipped LEDs and one of rows bowing 1.1 pitches; the old
  scanner fails both.

### In the room, 2026-11-30

Four scans, frames and log in `testVideos/phone-backup/2026-11-30/`. The user reported
scanning better, but many whites missed, and plans that needed more mines than the
room gave.

- **The whites read purple.** The locked white balance put them at (90, 85, 138):
  saturation 0.38, hue 250, nearer an armed mine's magenta than the blues. Half their
  looks voted magenta, and a split vote is unknown: 13 across the three scans that
  reached the end, every one tapped back to white by hand. The wall shows only white,
  blue, red and the green (the user, 2026-12-01), so a magenta reading now joins the
  white/blue split, settled by red over blue -- whites 0.63-0.79 that day, blues
  0.19-0.28 -- or is red if it is as red as a red. Replayed, every one of the 13 reads
  white, and the three boards match the user's corrections cell for cell (the first
  replay finds one column more at the end than the phone did, a replay quirk).
- **The plans were the model's minimum, and the model was the limit.** See pass 4
  above: 9 mines became 6, and 7 became 6.

### Not yet verified

- **The Mines lobby on the NAS, and with two real phones.** Tested end to end on the desk
  with two client sessions and a local server, and on 2026-12-01 with the phone against a
  local server and a second player run from the PC: hosting, the scan as the board, a
  budget and a correction from the other player, the plan arriving once and staying, the
  host passing on, and the phone as a player with no New round. The NAS server needs the
  new image before a lobby can be hosted there.
- **The budget search in the room, since it stopped giving up early.** On the 2026-11-30
  wall at six mines the phone found a plan within budget in two searches of three; the
  third came back seven mines, over, and that was the search deciding after a dozen
  failures a thread that six could not be done, with half its time left. Fixed
  ([below](#planning-to-a-budget)), and seen once on the phone since, against a local
  server: six of six in two detonations, in 10.5 s. One run; the search is random. With
  one white added the phone found none in two, and that one is right: forty seconds on
  fifteen threads finds no six-mine plan in two, three or four detonations.

- **The white/blue split in the room** beyond the first scan of 2026-11-14.
- **The lit and curved-row changes of 2026-11-25 on the phone.** Measured on the replayed
  scans.
- **Plans that depend on a ray carrying on through a fallen button, in the room.** The
  practice game does it (`WebGameCrossCheckTest`); pass 4 relies on it.
- **White balance itself** is still whatever the camera began with. A fixed preset for the
  colour frames would take the tint away at the source; it changes every colour the face
  vote sees, so it wants a visit to the room.

## The rules, as the practice game plays them

The team trains on a practice version of the game,
[activate.ryflix.ca/mines.html](https://activate.ryflix.ca/mines.html): a 59x7 grid of
mines (our whites), armored mines (blues) and kill squares (reds), a bomb budget, and a
Detonate button. On 2026-10-28 its source was read and its own detonation was driven
from the browser, board by board. It overturned two rules this app had recorded as
settled, and the planner was planning against both:

| Rule | The practice game | What this app had assumed |
| --- | --- | --- |
| Opposing rays | Pass straight through each other. A bomb leaves the board the moment it fires, so rays pass its cell too. **Two mines on the same side of a blue both reach it and clear it in one wave**, which is how the team describes the room. | Meet head-on and vaporise. The planner refused to stack two mines on one side of a blue, and a test pinned that refusal. |
| A button going down mid-detonation | Stops blocking at once. A ray reaching it a step later carries on to whatever is behind it: another mine, or a **kill square**. | Kept blocking until the detonation ended. So two mines before a white with a red behind it read as safe, and lose. |
| Two rays reaching one button on the same step | Taken in the order the bombs were **clicked**: the first destroys it, the other carries on. | Both landed. |

Everything else agreed: eight directions, a ray stops at the first live button, a kill
square loses the game, a blue takes two hits and stays damaged between detonations, and
the budget is the total across detonations. The defaults in `BombRules` are now the
practice game's; the old set is still there as `BombRules.ROOM_AS_FIRST_ASSUMED`, with
its tests, because the room itself has not been watched for these exact cases.

**Ties are refused rather than gambled on.** Same board, same two bombs: click one first
and a ray carries on into a kill square; click the other first and it carries on
harmlessly. A plan handed to someone pressing buttons in the dark cannot depend on
that, so `Detonation.settled` runs every round with each same-step tie broken both ways
and only passes it if neither loses and both deal the same damage.

**How the planner copes.** The search still runs on `RoundModel`'s fast closed form,
which under these rules credits every ray to the first button in its path. That is a
guaranteed *under*-count -- a ray let through a fallen button can only add damage -- so
what it calls cleared is cleared. What it calls safe is not, because the ray let
through can reach a kill square it never sees; so every round the planner accepts,
greedy, exact or beam, goes through `Detonation.settled` first.

### How it was checked

- **`WebGameRulesTest`**: each rule above as a board the game itself played, with what
  it did -- stacked mines clearing a blue, a ray carrying on to a second white, the same
  ray carrying on into a kill square, and the click-order tie in both orders.
- **`WebGameCrossCheckTest`**: a thousand random boards (dense mines, kill squares on
  half, one or two detonations of one to four bombs) built from the same integer RNG in
  the browser and in the test. The game's real `detonate` against our simulator,
  compared by hash: **an exact match on all thousand**, including 285 rays whose fate
  turned on a tie and 1,588 hits that only landed through a fallen mine. Under the old
  rules none of the twenty blocks of fifty match, and the old model loses 321 boards
  where the game loses 331 -- the ten it calls safe are exactly the dangerous ones.
  `tools/mines/web-game-crosscheck.js` re-runs the game's half.
- **`WebGameLevelsTest`**: nine real levels the game generated, three each of levels 5,
  6 and 8, with their budgets and hidden solutions.
  - *The game's own hidden solutions fail in the game.* Its level generator checks a
    solution bomb by bomb, every ray stopping at the first mine; its detonation lets
    rays on through fallen mines. Played in the game, four of the nine lost and one left
    a mine standing. The simulator reproduces all nine outcomes.
  - *Every plan our planner made was played in the game, bomb by bomb, and won* -- nine
    out of nine, and nine out of nine again with each detonation's clicks reversed.
  - Where the game's own solution works, ours meets its budget exactly (3, 3, 5 and 5
    bombs). On two levels ours beats a budget whose own solution loses (5 against 6).
    On three it takes one bomb more (7/6, 4/3, 6/5), and those are levels whose own
    solution fails. The smallest was settled by brute force: every arrangement of three
    bombs, in one detonation or spread over two or three, 29 million of them, judged by
    the simulator with ties both ways -- none wins. Four is the fewest that does, and
    four is what the planner found. The other two are too big to enumerate.

## How it used to work: the AR overlay

Everything from here down describes the AR pipeline's Mines -- `BombAdapter`, the mosaic
and the overlay -- which the scan above replaced. It is kept because the rules, the
planner and the solver are shared, and the colour findings are what the glow reading
grew from.

## Rules as first assumed

Superseded by [the practice game's rules](#the-rules-as-the-practice-game-plays-them):
cancellation and spent buttons blocking are now off by default, and this and the next
two sections describe the model behind `BombRules.ROOM_AS_FIRST_ASSUMED`.

Recorded at the time as confirmed by watching the room:

| Rule | Detail |
| --- | --- |
| Placement | A mine goes on a black button. The button turns **magenta** (red *and* blue) while armed. |
| Firing | Green fires **every** armed mine on the board, not only the ones just placed. |
| Rays | Eight directions, stopping at the first coloured button that is not green. |
| Hazards | A plain **red** button is a hazard. A ray landing on one **loses the game**. It blocks rays like any other lit button, which is exactly what makes it dangerous. |
| Green | Transparent. Rays pass straight through it. |
| Damage | White clears in one hit, blue in two. |
| Cancellation | Two mines on a common line fire at each other; the rays **meet and vaporise**. Neither reaches the far side. |
| Rounds | Place, detonate, place again. The budget is the **total** across all rounds. |

Red hazards are a constraint, not a cost. The planner will not trade a hazard hit for
any amount of progress: greedy placements that light one are rejected outright, and a
plan is only a solution if every button is down *and* nothing fired on a hazard.
`RoundModel` tracks hazard hits as a running count rather than a flag, because a mine
that lights a hazard can sometimes be rescued -- a second mine further along the same
line cancels the offending ray, and the pair is legal together even though the first
was not.

Not yet checked, and modelled the conservative way. Each is a flag on `BombRules` with
the reasoning written at the field, so changing one is a line and a test re-run:

- `crossingRaysAnnihilate` — whether rays that cross at an angle, rather than head-on,
  also destroy each other. Assumed **no**: "advance towards each other" describes
  head-on motion, and assuming extra cancellation would make the solver reject plans
  that work.
- `destroyedButtonsBlockUntilRoundEnd` — whether a button destroyed partway through a
  detonation still blocks rays arriving later in it. Assumed **yes**, so a plan is
  never credited with damage it might not deal.
- `damagePersistsBetweenRounds` — whether a blue hit once stays damaged. Assumed
  **yes**; if it were not, blue could only ever be cleared by two hits in one round.

## Cancellation is the whole difficulty (old rules)

Without it this is a covering problem: precompute which buttons each cell can reach,
then pick a cheap set of cells. Cancellation breaks that, because whether a mine hits
anything depends on where the *other* mines are.

Worse, it depends on **when** rays arrive rather than on what is standing in the way,
so no static line-of-sight table captures it. `Detonation` therefore advances rays a
cell per tick. Two orderings inside the tick are load-bearing and both are covered by
tests that fail loudly if flipped:

1. **Damage resolves before cancellation.** Two mines either side of a blue both land
   on it — they never get the chance to meet. Reverse this and a flanked blue becomes
   unclearable in one round, which is wrong.
2. **Traded cells resolve before shared cells.** Two rays swapping places crossed at
   `t - ½`; two rays entering one cell arrive at `t`. Half a tick earlier wins. This
   only bites when three mines sit adjacent on a line: rays from the outer two enter
   the middle cell together and look like a head-on pair, but each already met a ray
   from the middle mine. Pair the outer two and the middle mine appears to fire freely
   in both directions, and the plan comes out a mine cheaper than the room allows.

## The closed form, and why the search can trust it (old rules)

Running the tick loop inside a search would be far too slow, so `RoundModel` uses a
closed form instead:

> A mine's ray along direction `d` is lost **exactly when** another mine stands along
> `d` with no button blocking the way between them — and then that neighbour loses its
> ray back along `-d` too.

The argument: only opposing rays cancel; opposing rays travel one line; so the partner
is always collinear. Along a line, mines pair off with their *nearest* neighbour, which
is why three in a row leave the middle one with nothing. A button standing between two
mines absorbs both rays before they meet, which is the "no blocker in between" clause.

That is an argument rather than an observation, so `RoundModelAgreementTest` fires
4000 random boards through both the tick simulation and the closed form and demands
identical damage, cell for cell. It is the test that found the ordering bug above.

## Planning

`BombPlanner` runs three passes, in order of what each can promise, and the app a
fourth after them.

1. **Greedy, always.** Take the placement that removes the most hit points, repeat,
   detonate when nothing more helps. Its job is to guarantee there is an answer at all,
   and to hand the later passes an upper bound. A 7×100 board takes a few milliseconds.
2. **One detonation, exhaustive over what it can see.** Iterative deepening with a
   hitting-set branch and bound over `RoundModel`. Under the old rules that model is
   exact, so the first plan found at size *k* really works and no plan of size *k−1*
   exists. Under the practice game's it under-counts -- it cannot see a ray carrying on
   through a fallen button -- so a plan that only works *because* of that is outside
   what this pass enumerates, and a refutation is no longer a proof. Every plan it does
   find is checked by `Detonation.settled` before it counts. Only attempted while *k* is
   small — exhaustive search at thirty mines does not finish, and pretending otherwise
   wastes the budget that pass 1 already spent well.
3. **Several detonations, bounded.** A cleared button turns black and stops blocking,
   so two small rounds can beat one large one. Beam search; not a proof.
4. **On the real detonation** (`SimulatorSearch`). Passes 2 and 3 never plan a ray on
   through a button that fell earlier in the same detonation, and that is where the
   room's boards had mines to spare. This pass anneals over plans of one, two or three
   detonations fired through `Detonation` itself, starting from the best plan so far
   and trying one mine fewer at a time: a move puts a mine somewhere in sight of a
   button, or a cell or two along, which is how a later ray's timing is tuned. The
   restarts are independent, so they run on all but one of the phone's cores at once (six
   at most), each with its own simulator. Every plan it returns is checked by
   `Detonation.settled`, round by round. Since the lobby, the app plans only to a budget
   (below), and sends nothing until the search is done.

On the room's boards of 2026-11-30, as the user corrected them, passes 1-3 found 5, 9
and 7 mines -- each the proven minimum of their model, an integer program agreed -- and
the room ran out. Pass 4 finds 5, 6 and 6, in about two seconds on a desktop. On the
practice game's nine levels it finds nothing below what passes 1-3 already reach.

### Planning to a budget

Since the lobby (2026-12-01) the room's mines for the round are set on the phone, and
`BudgetPlanner` answers a different question: the fewest *detonations* those mines can
clear the wall in. The passes above still run, but only for 1.5 s, as a plan to start from.
On the 2026-11-30 wall they took the third of the time they were first given -- five
seconds of fifteen -- every time, proving their model could do no better than nine,
before the search found six in under a second.

Then the search, held to the budget, restarts until the time is up rather than giving up
on a size after a dozen failures a thread. That limit is right when looking for the
fewest mines -- a size that keeps failing likely has no plan, and the time is better
spent stopping -- but held to a budget, the size that is hard is the only one that
matters, and the answer is final once sent. Measured on the 2026-11-30 wall at six mines,
two threads standing in for the phone's six slower ones, ten different random searches:
before, nine found six and one gave up at 7.4 s of 15 and said seven, over; after, all ten
found six in two detonations, in about nine seconds. On one thread, six of six. With one
more white on the wall, where no six-mine plan turns up in forty seconds on fifteen
threads, it says so after the full fifteen -- and the cheapest it shows is now seven mines
in one detonation rather than seven in three. `BudgetPlannerTest` holds the seed that gave
up.

**Without a budget**, as the planner was first used, the room always admits a solution and
the only useful answer is the cheapest one, so the planner is asked for a minimum. It
still needs *a* ceiling to bound its search, and the board supplies one: total remaining
hit points. That cannot exclude a
real solution, because the greedy pass only ever buys a placement that removes at least
one hit point, so it terminates having spent at most that many mines, and every later
pass is bounded below whatever greedy found.

That also sharpens what a refusal means. Since a real board is always solvable, a plan
that comes back impossible is evidence of a **misread**, not of a hard puzzle -- which is
why `BombSolver` turns it into a `Contradiction` naming suspect cells for re-reading
rather than into a shrug.

`provenMinimal` is set only when the mine count reaches a bound nothing can beat:
a button with two hit points needs two placements (a mine fires one ray per line, so it
can never hit the same button twice), and a mine lands at most eight hits. Both count
placements, so both survive re-mining a cell in a later round.

**Impossibility has to be earned.** Greedy getting stuck and a beam coming back empty
prove nothing, so neither reports `Impossible`. Only four things do: an unreachable
button, no unlit button free, a budget below the bound above, or -- under the old rules
only -- the exact pass refuting every single-round arrangement when that is the only kind
allowed. Everything else is `Unfinished`, which says we stopped looking rather than that
there is nothing to find.

One subtlety in the reachability test: "no mine can reach this button *now*" is the
wrong question, because a button in the way is itself clearable and clearing it opens
the line. `.WWW` has two whites nothing can currently see and is solvable in three
rounds.

## What the solver returns

`BombSolver` is `REQUIRES_FULL_SCAN`, and not as a hedge. A white button at the far end
of the wall changes what is worth mining at this end, because a mine that reaches it
from here is a mine not spent elsewhere. No partial reading pins the answer down.

Planning runs on its own thread. The pipeline's ~12 ms step budget assumes a solver
whose search suspends and resumes, which branch and bound over mine placements does
not — there is no meaningful state to hand back partway. So `observe` returns `Pending`
until the worker has an answer, and new observations supersede a running plan rather
than merging into it.

The solution encodes, per cell, a **bitmask of which detonations to press it in** —
bit *n* meaning round *n+1*. A mask rather than a round number because a button really
can be pressed twice: a mine is spent by its detonation and the button goes dark again,
so re-mining it later is legal, and on a board where only one cell is unlit it is the
only way through. Decode with `BombSolver.minesForRound`.

## Reading colour off the wall

Measured off `testVideos/mines1.mp4` -- fifteen seconds of slow pan, 1080x1920 at
60 fps -- rather than guessed. Two findings shaped the design, and both would have
been got wrong by reasoning from first principles.

### The button itself carries no colour

Every lit button clips the sensor to pure white across its face and some way past it.
Core and inner halo both measure (255, 255, 255) at zero saturation, for red, white and
blue alike. This is not a fluke of one exposure: the room is dark and the LEDs are
bright, so any exposure that renders the unlit buttons at all will blow out the lit
ones, and the app does not control the camera.

The colour survives only in the glow thrown onto the panel *around* the button. So the
classifier samples an annulus, at 0.24 to 0.38 of the cell pitch — outside the clipped
region, comfortably inside the cell, since neighbouring buttons start at 0.5.

This rules out `CellReader.samplePatch`, which reads the middle of a cell because that
is where a glyph is. Pointed at this wall it would report every button as identical
white.

### Absolute colour is meaningless; excess over local ambient is not

The room washes the wall in shifting purple. One white button measured rgb(87, 73, 111)
in one frame and rgb(145, 114, 156) in another — over 1.5x in brightness and a visible
change in tint. Any fixed threshold on raw colour fails.

Subtracting local ambient and normalising to a chromaticity summing to one collapses
the classes tightly:

| class | r : g : b | samples |
| --- | --- | --- |
| red hazard | 0.62–0.68 : 0.08–0.13 : 0.24–0.26 | 5 |
| white | 0.33–0.36 : 0.28–0.31 : 0.35–0.38 | 20 |
| blue | 0.13–0.17 : 0.30–0.33 : 0.53–0.55 | 3 |

`ButtonPalette` classifies by nearest centroid in that space and reports a margin;
readings that fall between classes come back as `OPAQUE`, which makes the solver refuse
rather than guess. `ButtonPaletteTest` runs all 28 measured buttons through it and
requires each to win by a margin, not merely to land on the right side of a boundary.

Note that white does **not** sit at the neutral third — it measures slightly magenta,
partly the LED and partly imperfect ambient subtraction. Using a theoretical
(0.33, 0.33, 0.33) would push every white sample toward its neighbours.

### Still unmeasured

No green detonator and no armed mine appeared in the footage, so both centroids are
provisional and flagged as such in the source. The mine is the one to watch: an armed
mine lights red *and* blue, and white already leans magenta, so red-versus-blue balance
will not separate them. **The green fraction does** — about 0.29 for white against
roughly 0.10 for magenta. Worth confirming against footage with a mine placed before
trusting it.

### Carrying colour through the capture path

`CanvasAccumulator` stored `vec4(luma, confidence, 0, 1)` in an RGBA8 target and handed
every adapter a single-channel `GrayImage`. Two channels were spare and luma was already
in `.r`, so **Cb went in `.b` and Cr in `.a`**, which reconstructs colour exactly:

- the coverage downsample still reads `.g` — untouched;
- the existing tile readback still blits `.r` into its R8 staging target — untouched, so
  the grayscale adapters of the time (sudoku and nonogram, since removed) could not
  regress;
- a second tile path blits `.b`/`.a` into an RG8 target with its own
  `AsyncReadback(GL_RG, 2)`, streamed only while a colour-hungry adapter is active.

Additive rather than a rewrite of a path that already worked. Above it, `PuzzleAdapter`
gained default-implemented overloads taking a `CanvasView` of luma plus optional chroma,
so the existing two adapters needed no edit at all.

**Colour is off until something asks for it**, because it costs a 32 MB mirror and
triples tile bandwidth. That creates a circle: the bomb adapter cannot be identified
without colour, and colour does not stream until it is identified. The way out is that
its *grid* detector runs on luma alone — a lattice of buttons is recognisable before any
colour arrives. So a colour-requiring adapter whose lattice detector fires sets
`State.colourRequested` and the capture layer turns chroma on; the identification is
settled a frame or two later. The grid is deliberately **not** adopted at that point:
adopting an unconfirmable grid would let a lattice detector misfiring on some other
puzzle lock the engine onto something it could never verify.

One consequence of the halo finding worth noting for the accumulator: the useful signal
is *between* the buttons, which is exactly where a grid detector tuned for ruled lines
expects to find nothing. `GridDetector` will need checking against this wall — the
lattice here is the buttons themselves, not drawn lines.

## Verified on device

Built and installed on a CPH2655 running Android 16 with ARCore. The parts that only a
real GPU can settle came back clean: the chroma fragment shader compiles, the RG8
framebuffer reports complete, and the render loop holds 1.4 to 3.7 ms a frame with the
extra readback wired in. No GL errors, no crash.

What a bench test cannot cover is aiming the camera at the actual wall, so the end of
the chain is verified against a rendered one instead. `BombEndToEndTest` draws a board
with lit buttons clipped to pure white and everything under a purple ambient wash --
both measured off the reference footage -- then runs the real path over it: lattice
detection, identification, colour reading, planning, and finally detonating the plan
against the board that was drawn. All 84 cells read back the colour they were drawn
with, and the plan clears the board without firing on the hazard.

Picking *Mines* on the landing page now starts the one-pan scan above rather than this
path.

One thing the device caught that no bench test would have. Run over the whole 4096-square
canvas, the lattice search cost about **1.5 seconds** a pass, showing up as a 1528 ms
solver step. Blob detection scales with area, and almost all of that area is a cleared
buffer nobody has looked at. It now searches only the region the coverage map reports as
observed, shrunk so its longest side stays under 768 texels, taking the same pass to
**21 ms**. There is a test pinning that, deliberately loose -- it guards against losing
the bound, not against a few milliseconds of drift.
