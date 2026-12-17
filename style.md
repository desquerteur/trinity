# Trinity – style

The face is the product; everything else stays out of the way.

## Colours
| Token | Value | Use |
|---|---|---|
| Background | `#000000` | every screen (OLED black) |
| Accent / default eye colour | `#5EE7FF` (cyan glow) | eyes, buttons, links |
| Eye colour presets | `#5EE7FF`, `#7CFFB2`, `#FFC857`, `#FF7AD9`, `#B69CFF`, `#FFFFFF` | user choice per device |
| Error tint | `#FF5A5A` (eyes) / `#FF6B6B` (text) | Error state |
| Disconnected / muted tint | `#8A9BA8` | eyes dim and grey |
| Surface 1 | `#0B0F12` | cards, menu |
| Surface 2 | `#121820` | device cards |
| Text | `#E6EEF3`, dim `#8A9BA8` | |
| Online dot | `#55E39B` | dashboard |

## Eyes
* Two glowing rounded shapes, no pupils, no lids drawn as lines – inspired by, not copied from, EVE.
* Shapes: soft (h/w 1.28), round (1.0), narrow (0.62). Size: landscape 22 % of width (max 42 % of
  height), portrait 30 % of width (max 20 % of height); gap 0.62× / 0.48× eye width.
* Glow: blurred copy at 55 % alpha (blur radius 28 % of the eye width) + solid core 95 % +
  white highlight oval 22 % in the upper left. The glow is rendered into a small software bitmap
  (long side 288 px) and stretched over the screen, so it costs the same on every phone.
* Lids: lower lid = ellipse cut from below ("smile", up to 70 % of the visible height → an arch
  `^`); upper lid = straight edge cut from above, optionally slanted (stern, sulking, hurt).
* Motion: everything moves through springs (expressions: stiffness 200, damping 0.62; layer
  weights critically damped) or eased timelines, frame by frame – no stepped tweens, no jumps.
  Blink every 2–6 s (65 ms close, 25 ms shut, 110 ms open, eased; 15 % double blink); gaze drift
  every 1.4–4.2 s plus micro saccades every 0.5–2.3 s; breathing 3.6 s (5.2 s asleep);
  thinking = horizontal scan, 2.8 s period. All clocks scale with "animation speed".
* Live input: speaking → height +16 % × TTS RMS level; listening → +10 % × mic level.
* States: Sleeping, Idle, Awakening, Listening, Understanding, Thinking, Speaking, Happy, Confused,
  Error, Muted, Disconnected (see `exprFor()` in `ui/FaceController.kt`). The system state is always
  the base layer; everything below is blended on top and is weakened and cut short while the
  system is listening, understanding, thinking, speaking or in error.

### Voice loudness (while listening)
| Input | Reaction |
|---|---|
| Shouting: mic level ≥ 0.7 (and clearly above the usual speech level) for 150 ms | flinch: shrinks 20 %, eyes squeeze to half, pulls back upwards, worried tilt; recovers softly ~1 s after it gets quieter |
| Whispering: mic level 0.05–0.22 for about half a second | leans in: grows 9 %, moves closer, head tilts 3° |
| Normal | height pulses gently with the level |

### Touch (always on)
Zones: each eye, head (above the eyes), chin (below), left / right cheek, the free rest of the
screen. The eyes follow the finger while it touches the screen.
| Gesture | Reaction |
|---|---|
| Tap on an eye (poke) | reflex blink; that eye slams shut (45 ms), stays shut 0.55 s (double tap: 0.95 s), peeks at 32 %, then opens; the other eye winces; small recoil; haptic tick |
| Slow stroke over the head | happy closed eyes `^ ^`, slow content blinks |
| Slow stroke under the chin | happy squint, wiggles ±4.5° |
| Slow stroke on a cheek | happy squint, leans 3.5° towards the hand |
| Stroke across an eye | that eye squints under the finger |
| Fast rubbing (quick direction changes) | dizzy / giggly: eyes circle in opposite directions and wobble, for about 2 s after letting go |
| Long press on the face | curious: eyes widen 6 %, gaze locks on the finger, head tilts towards it |
| Double tap beside the eyes | startled: wide eyes, small jump, double blink |

### Mood
Calm → happy (petting) / annoyed → sulking (pokes in a row: 2 = irritated, 3 = grumpy,
4–5 = sulking). Annoyed: upper lids come down 30 %, slanted inwards 13–22°. Sulking: heavy flat
lids (44 %), 7 % smaller, dimmer, looks away from the hand and no longer follows the finger.
Happy: light smile, slightly brighter, gentle bob. Moods decay on their own (sulking → calm in
about 25 s); petting calms him within 2–3 s.

## Typography and layout
* System font; titles 24 sp light; body 16 sp; hints 13 sp dim; status/captions 12–16 sp.
* Settings pages: one column, max width 720 dp, 20 dp padding, sections with 16 dp radius and 16 dp
  padding, 12 dp spacing. Works in portrait and landscape.
* Home: full-screen eyes, system bars hidden, an 8 dp microphone dot bottom centre (cyan listening,
  white recording, grey muted), faint captions above it. Tap = talk / stop (a tap on an eye is a
  poke and only stops, never starts listening). Long-press beside the face or at the screen edge =
  menu; on the face a long press is a curious look and the menu opens after 1.6 s of holding.
* Standby: dimmed eyes (35 %), black, clock (88 sp, drifts a few dp every minute against burn-in),
  clock + date; night mode 22–7 h halves brightness.

## Icon
Adaptive icon: two cyan eye shapes `#5EE7FF` on black.

## Timer views

The final design for timers, alarms and reminders on the face, the standby display and the
dashboard card. It is one system: one anatomy, one set of tokens, one set of state rules, drawn in
three arrangements that each have a home. This section is the single source of truth for every
colour, size, font and motion value; `docs/timer-concepts/preview.js` and `preview.css` draw it to
scale, `docs/timer-concepts/compose-proposal.patch` ports it to Compose, and
`node --test docs/timer-concepts/preview.test.cjs` fails when any of the three drifts from the
tables below. Status: designed and checked in the browser preview, implemented in the app
(`app/src/main/java/dev/trinity/ui/TimerBoard.kt`, JVM-tested), not yet gated on a phone or tablet (see the README in `docs/timer-concepts/`).

### Principles

1. **The countdown is for the room, the rest is for the hand.** Only the leading value is sized
   for distance. Caption, label and queue are read from arm's length and never take size from it.
2. **The face stays the face.** A timer borrows space; it never covers the eyes. With nothing
   counting down, the face is untouched apart from one quiet line.
3. **State is never colour alone.** Running, paused and ringing differ in wording, shape and
   layout as well as colour, so they survive colour blindness, dim mode and a glance from far away.
4. **Amber means "act now" and nothing else.** It appears only while something rings, always with
   a Stop control.
5. **Still by default.** Digits change once a second and nothing animates, except the alert.

### Anatomy

Top to bottom, the same parts in every view:

| Part | What it shows | Rules |
|---|---|---|
| Caption | Kind of the leading item: `TIMER`, `ALARM`, `REMINDER`; `‖ PAUSED` when paused | Upper case, tracked, one line |
| Value | Remaining time of the leading countdown, `MM:SS`, from one hour `H:MM:SS` | Tabular digits, one line, fitted to its box, never negative |
| Progress | Share of the time that is left | Bar in Poster and Split, ring in Orbit; drains towards the start |
| Label | Name of the leading item | One line, ellipsized; full text in the accessibility label |
| Queue | Other items: label left, value right | Running first, then paused, then scheduled by time |
| Overflow | `+N more`, or ` · +N` behind the label when no row fits | Counts every item that is not shown |
| Stop | Only while ringing | Filled amber, black text; stops the alert, cancels nothing |

The leading item is the running countdown that ends first. A paused countdown leads only when
nothing else is counting down. Alarms and reminders never take the value position: an alarm for
tomorrow must not occupy the face all day. With only scheduled items the face shows one quiet
line at the top (`Reminder · Tue 19:30 · Put the bins out  +1 more`, label size, `--muted`).

### Colour

Dark only. *Normal* is the default; *Dim* replaces it while night mode is active (22–7 h). The
timer palette does not follow the user's eye colour, so a red or white face cannot change what a
state means.

| Token | Normal | Dim | Use |
|---|---|---|---|
| `--bg` | `#000000` | `#000000` | Face and standby background |
| `--surface` | `#0B0F12` | `#0B0F12` | Dashboard card |
| `--line` | `#293743` | `#26323B` | Progress track, card borders, dividers (decorative) |
| `--ink` | `#E6EEF3` | `#879CA7` | Value, label, running queue values, paused caption |
| `--muted` | `#A7BBC8` | `#758B98` | Caption, queue labels, scheduled and paused values, overflow, quiet line, paused progress |
| `--cyan` | `#5EE7FF` | `#5F9BA8` | Progress of a running countdown, focus outline |
| `--amber` | `#FFC857` | `#B09764` | Ringing: alert text, Stop fill, alert ring, dashboard alert border |
| `--onamber` | `#000000` | `#000000` | Text on the Stop button |
| `--eyes` | `#5EE7FF` | `#5EE7FF` | Preview only: the user's eye colour (default cyan) for the drawn eyes, microphone dot and idle clock |
| `--page` | `#080B0F` | `#080B0F` | Preview only: page behind the frames |

#### Contrast (WCAG 2.2, computed)

Ratios are computed from the hex values with the WCAG relative-luminance formula by
`preview.test.cjs`, which fails if a number here is wrong or below its minimum. Text needs 4.5:1
(AA, 1.4.3), meaningful graphics and control boundaries 3:1 (1.4.11).

| Pair | Normal | Dim | Minimum | Where |
|---|---|---|---|---|
| `--ink` on `--bg` | 17.89 | 7.34 | 4.5 | Value, label, queue values on the face |
| `--ink` on `--surface` | 16.39 | 6.73 | 4.5 | Dashboard text |
| `--muted` on `--bg` | 10.59 | 5.90 | 4.5 | Caption, queue labels, paused value, quiet line |
| `--muted` on `--surface` | 9.70 | 5.41 | 4.5 | Dashboard secondary text, disabled input |
| `--amber` on `--bg` | 13.65 | 7.46 | 4.5 | Alert text; Stop button and alert ring against the face |
| `--amber` on `--surface` | 12.51 | 6.83 | 4.5 | Dashboard alert text, border and Stop button |
| `--onamber` on `--amber` | 13.65 | 7.46 | 4.5 | Stop label |
| `--cyan` on `--bg` | 14.35 | 6.74 | 3 | Progress fill and focus outline on the face |
| `--cyan` on `--surface` | 13.15 | 6.18 | 3 | Progress fill and focus outline on the card |
| `--cyan` on `--line` | 8.33 | 4.21 | 3 | Progress fill against its track |
| `--muted` on `--line` | 6.15 | 3.69 | 3 | Paused progress fill against its track |
| `--line` on `--bg` | 1.72 | 1.60 | – | Track on the face: decorative, the digits carry the time |
| `--line` on `--surface` | 1.58 | 1.47 | – | Track and borders on the card: decorative |

Every text pair also clears AAA (7:1) in Normal. The lowest text ratio anywhere is 5.41
(secondary dashboard text in Dim).

### Type

System sans (Roboto on Android, `system-ui` on the web). Digits are always tabular (`tnum`). The
value is sized in dp and fitted to its box, so it ignores the system font scale: it already
fills the space it has. Everything else follows the font scale up to `fontScaleMax`; beyond
that the layout would lose queue rows faster than the text gains legibility.

| Token | Value | Use |
|---|---|---|
| `--weight-value` | `600` | Value, caption, queue values, buttons on the web |
| `--weight-strong` | `700` | Alert text, Stop label |
| `--weight-label` | `500` | Label |
| `--weight-body` | `400` | Queue labels, scheduled values, standby clock |
| `--track-caption` | `0.12em` | Letter spacing of the caption (upper case) |
| `--line-value` | `1` | Line height of the value and the standby clock |

No letter spacing on digits (the earlier draft tightened them by 4.5 %; at distance that makes
`0`, `8` and the colon run together). No condensed cut, no glow or blur on text.

Sizes and distances per device. A device is a *tablet* when its shorter side is at least 600 dp.

| Token | Phone | Tablet | Use |
|---|---|---|---|
| `inset` | 16 | 32 | Distance from the safe area to any timer element |
| `valueMax` | 144 | 208 | Largest value size; the value shrinks only to fit its box |
| `valueMin` | 72 | 120 | A `MM:SS` value is never smaller than this on the reference frames |
| `alert` | 72 | 112 | Alert words (`Time’s up`, the reminder text) |
| `alertMin` | 32 | 48 | Smallest alert words; below this the text is ellipsized on two lines |
| `caption` | 14 | 20 | Caption |
| `label` | 20 | 28 | Label, quiet line, paused caption |
| `row` | 24 | 36 | Queue row text |
| `rowHeight` | 36 | 52 | Queue row height |
| `meta` | 14 | 20 | Overflow line |
| `button` | 20 | 28 | Stop label |
| `stopHeight` | 64 | 80 | Stop button height |
| `measure` | 320 | 480 | Width of progress bar, queue and Stop in Poster and Orbit |
| `progress` | 6 | 8 | Progress bar height |
| `stroke` | 8 | 12 | Dial ring width |
| `clock` | 56 | 96 | Standby clock while a countdown is shown |

| Metric | Value | Use |
|---|---|---|
| `gap` | 4 | Between caption, value, progress and label |
| `group` | 12 | Before the queue, before Stop inside a board |
| `column` | 12 | Between the face and the board in landscape; between a queue label and its value |
| `reserve` | 32 | Kept free at the bottom edge for the microphone dot |
| `captionReserve` | 96 | Kept free at the bottom while Luna shows a spoken caption; the queue gives way first |
| `lineText` | 1.3 | Line height of caption, label, overflow |
| `lineAlert` | 1.1 | Line height of alert text |
| `clockIdle` | 88 | Standby clock without a countdown (unchanged from the app) |
| `mic` | 8 | Microphone dot (unchanged) |
| `micBottom` | 14 | Microphone dot above the bottom edge (unchanged) |
| `haloOffset` | 4 | Gap between the Stop button and its pulsing outline |
| `haloWidth` | 2 | Width of that outline |
| `digitEm` | 0.58 | Width reserved per digit when fitting the value |
| `colonEm` | 0.27 | Width reserved per colon |
| `letterEm` | 0.56 | Width reserved per letter when fitting alert words |
| `digitHeight` | 0.711 | Digit height as a share of the font size (Roboto cap height) |
| `dpMm` | 0.15875 | Millimetres per dp (1/160 inch), used for the distance table |
| `glow` | 0.22 | Clear margin around the eyes, as a share of the eye width |
| `dialChord` | 0.8 | Share of the dial diameter the value may span |
| `dialValue` | 0.34 | Largest value size as a share of the dial diameter |
| `dialShare` | 0.72 | Largest dial diameter as a share of the board height in portrait |
| `dialLabel` | 0.62 | Largest label width as a share of the dial diameter |
| `ledger` | 1.5 | Split's progress bar, queue and Stop may grow to `measure` × this |
| `alertSplit` | 0.5 | Poster in landscape while ringing: the eyes keep this share of the width, Stop takes the rest |
| `fontScaleMax` | 1.3 | Compose only: text other than the value follows the system font scale up to this factor |
| `driftX` | 12 | Compose only: largest horizontal drift of the board in standby (dp) |
| `driftY` | 9 | Compose only: largest vertical drift of the board in standby (dp) |

Fitting the value: `size = min(valueMax, box width ÷ (0.58 × digits + 0.27 × colons), free height)`,
rounded down. In Orbit the box width is `dialChord` × diameter and the height limit is
`dialValue` × diameter. A value never wraps and is never clipped; `123:14:56` simply gets smaller.

| Token | Value | Use |
|---|---|---|
| `--radius-stop` | `16` | Corner radius of the Stop button (dp), as the settings cards |
| `--pause-bar` | `0.18em` | Pause mark: width of each of its two bars |
| `--pause-width` | `0.5em` | Pause mark: overall width, and its distance to the word |
| `--pause-height` | `0.72em` | Pause mark: height (cap height) |
| `--eye-dim` | `0.5` | Preview only: eyes in Dim (the app halves eye brightness at night) |
| `--eye-glow` | `35%` | Preview only: strength of the drawn eye glow |
| `--clock-idle-alpha` | `0.8` | Idle standby clock: eye colour at this opacity (unchanged) |
| `--clock-idle-dim` | `0.35` | The same at night (unchanged) |
| `--mic-alpha` | `0.6` | Microphone dot opacity (unchanged) |
| `--mic-dim` | `0.45` | Preview only: microphone dot on the black standby |

### The three views

| View | Home | Arrangement | Why there |
|---|---|---|---|
| **Poster** | Portrait, awake or eyes standby | Board above the eyes, centred | The eyes do not move or shrink at all; the free band above them is wide enough for a 144 sp value |
| **Split** | Landscape, awake or eyes standby | Eyes left, board right as a left-aligned ledger | Landscape has no free band above the eyes; side by side keeps the full value size and shows the most queue rows |
| **Orbit** | Clock standby, both orientations | Dial with the value inside, beside or below the clock | The eyes are hidden anyway; the ring reads as "how much is left" from further away than any digit |

Trinity picks the view itself (`autoView`): clock standby → Orbit, otherwise landscape → Split,
portrait → Poster. There is no setting. Ringing always wakes the display (existing behaviour), so
an alert is shown by Poster or Split. Every view is nevertheless defined for both orientations
and all states, so the system has no undefined corner; the preview shows all of them.

The eyes (in clock standby: the clock) keep a share of the safe area, the board takes the rest.
Shares are `left, top, right, bottom` of the safe area. The eyes are laid out inside their share
by the unchanged `FaceLayout` rules and move there on the existing expression spring.

| View | Orientation | Eye frame | Queue rows (max) |
|---|---|---|---|
| Poster | portrait | 0, 0, 1, 1 | 2 |
| Poster | landscape | 0, 0.46, 1, 1 | 0 |
| Split | portrait | 0, 0, 1, 0.46 | 3 |
| Split | landscape | 0, 0, 0.44, 1 | 3 |
| Orbit | portrait | 0, 0, 1, 0.4 | 2 |
| Orbit | landscape | 0, 0, 0.44, 1 | 4 |

* **Poster, portrait:** the board spans from `inset` below the top to the top of the eyes minus
  the `glow` margin. Stop sits centred, `measure` wide, `reserve` + `inset` above the bottom edge.
* **Poster, landscape:** the board is the top 46 %. While ringing the eyes move into the left
  half of the band below it and Stop sits centred in the right half.
* **Split and Orbit:** in portrait the board is everything below the eye frame down to `reserve`;
  in landscape everything right of it, `column` away. Stop is the last element of the board.
* **Orbit:** dial diameter = `min(board width, board height, dialShare × board height in portrait)`.
  Caption, value and label sit inside the ring. In landscape clock standby the queue moves under
  the clock; in landscape awake it collapses into the label (` · +N`).
* Queue rows fill whatever height is left after the value, up to the maximum above. If not every
  item fits, the last line is `+N more`; if no row fits, ` · +N` follows the label.
* Reference frames: phone 411 × 914 dp (Galaxy A51 / A05s), tablet 711 × 1138 dp (Galaxy Tab S5e,
  SM-T720). Checked additionally at 360 × 640 dp. The dashboard form stacks below 235 px.

#### Legibility at distance

Digit height on the reference frames and the visual angle it subtends. 16′ and more reads
comfortably, 10′ is the floor for high-contrast digits; 5′ is the limit of normal acuity. Real
devices differ from nominal dp by up to ±10 %, and none of this replaces the on-device check.

| View | Frame | Value | Digit height | At 3 m | At 5 m |
|---|---|---|---|---|---|
| Poster | phone portrait | 144 sp | 16.3 mm | 18.6′ | 11.2′ |
| Split | phone landscape | 144 sp | 16.3 mm | 18.6′ | 11.2′ |
| Orbit | phone portrait | 114 sp | 12.9 mm | 14.7′ | 8.8′ |
| Orbit | phone landscape | 112 sp | 12.6 mm | 14.5′ | 8.7′ |
| Poster | tablet portrait | 208 sp | 23.5 mm | 26.9′ | 16.1′ |
| Split | tablet landscape | 208 sp | 23.5 mm | 26.9′ | 16.1′ |
| Orbit | tablet portrait | 144 sp | 16.3 mm | 18.6′ | 11.2′ |
| Orbit | tablet landscape | 183 sp | 20.7 mm | 23.7′ | 14.2′ |

The earlier draft aimed for 72–88 sp (9–12 mm). A phone is comfortable across a kitchen (3 m),
the tablet standby display across a living room (5 m) in Poster and Split and to about 4.5 m in
Orbit, where the ring carries the rest.

### States

| State | Caption | Value | Progress | Extra | Motion |
|---|---|---|---|---|---|
| Running | `TIMER`, `--muted` | `--ink` | `--cyan` fill on `--line` | – | None; digits change once a second |
| Paused | `‖ PAUSED` at label size, `--ink` | `--muted`, frozen | `--muted` fill, frozen | Pause mark also before the value in queue rows | None |
| Ringing | Kind, `--muted` | Alert text in `--amber`, `--weight-strong` | Bar hidden; Orbit ring fully `--amber` | Stop button; queue collapses to `+N more` | Fade in once, then the alert outline pulses |
| Scheduled only | – | – | – | One quiet line; face otherwise untouched | None |
| Empty | – | – | – | Original face | None |

* Paused inverts the emphasis: the caption becomes the bright element and the digits go quiet.
  Together with the pause mark that reads without colour and from a distance. Trinity cannot
  pause a timer yet (`TimerItem` has no such field); the state is designed and proposed so the
  feature has a place to land.
* Ringing shows what matters for the kind: a timer says `Time’s up` (label below), an alarm shows
  its time in value size (label below), a reminder shows its own text in alert size on up to two
  lines (time below). At zero a countdown shows `00:00` and waits; only the authoritative ringing
  event from `TimerManager` brings the alert and the Stop button.
* Stop acts on the alert and nothing else. Tapping anywhere else still silences Luna as today; the
  Stop tap must not also start listening or poke an eye.
* Standby: *eyes* and *dimmed eyes* keep the awake view and palette; the value stays at full
  `--ink` because a countdown someone started is what the room is looking for. *Black* shows
  nothing until something rings. *Clock* uses Orbit; the clock gives way to `clock` size and
  `--muted` while a countdown is shown and is the unchanged idle clock otherwise. In standby the
  board drifts once a minute against burn-in, by at most `driftX` / `driftY` (the idle clock
  keeps its own drift).
* Night mode swaps the whole palette to Dim and stops the pulse.
* While Luna shows a spoken caption the board keeps `captionReserve` free at the bottom and gives
  up queue rows first. During an alert the board owns the text, so the spoken caption is hidden.

### Motion

| Token | Value | Use |
|---|---|---|
| `--enter` | `160ms` | Alert board and Stop fade in once when ringing starts |
| `--ease` | `cubic-bezier(0.2, 0, 0, 1)` | Easing of that fade |
| `--pulse` | `1600ms` | Period of the alert outline pulse (ease-in-out, endless while ringing) |
| `--pulse-low` | `0.45` | Lowest opacity of the pulse |

* The alert outline is the 2 dp ring `haloOffset` outside the Stop button in Poster and Split and
  the dial ring in Orbit. Text and the Stop fill never pulse, so contrast holds at every frame.
  0.6 Hz is far below the three-flashes-per-second limit (WCAG 2.3.1).
* The eye frame changes on the expression spring (stiffness 200, damping 0.62); no new curve.
* No countdown animation: the value and the progress fill are recomputed from the deadline once a
  second. No per-frame work, no sorting per tick, no sound or haptics per tick.
* Reduced motion (system setting, animation scale 0) and night mode: no fade, no pulse, the eye
  frame snaps.

### Accessibility

* One merged node per board: "Timer Pasta, 3 minutes 42 seconds left", "Paused", "Timer Pasta is
  done". It is not a live region; the change to ringing is announced once, never per second.
* Stop is a button with a localized label and at least 64 × 200 dp. The dashboard keeps 44 px
  controls and never places Cancel next to Stop.
* Focus is always visible on the web: `--focus` solid `--cyan`, `--focus-offset` away.
* Strings exist in German and English like the rest of the app: `Pausiert` / `Paused`,
  `Zeit ist um` / `Time’s up`, `Stopp` / `Stop`, `+N weitere` / `+N more`.

### Dashboard card

One card for every view; the web dashboard does not know how a phone is held. Ringing banner
with Stop on top, then *Running* (leading countdown in `--web-value`, each with a progress bar)
and *Scheduled*, each row with its own Cancel. Same colours and states as the face.

| Token | Value | Use |
|---|---|---|
| `--hair` | `1px` | Borders and dividers |
| `--focus` | `2px` | Focus outline width |
| `--focus-offset` | `3px` | Focus outline offset |
| `--web-pad` | `16px` | Card padding |
| `--web-gap` | `8px` | Between controls, row padding |
| `--web-tight` | `4px` | Between a label and its field or sub-line |
| `--web-section` | `12px` | Between groups |
| `--web-control` | `44px` | Smallest control height |
| `--web-radius` | `16px` | Card radius |
| `--web-control-radius` | `12px` | Control and banner radius |
| `--web-title` | `17px` | Card title |
| `--web-body` | `16px` | Body text |
| `--web-meta` | `13px` | Secondary text, group headings |
| `--web-value` | `24px` | Leading countdown |
| `--web-bar` | `4px` | Progress bar height |
| `--web-card` | `520px` | Largest card width |
| `--web-stack` | `235px` | Container width below which the form stacks |

Preview page only (not product UI):

| Token | Value | Use |
|---|---|---|
| `--page-width` | `1300px` | Largest page width |
| `--page-gap` | `20px` | Between frames |
| `--page-pad` | `32px` | Page padding |
| `--page-title` | `clamp(32px, 5vw, 56px)` | Page title |
| `--page-h2` | `24px` | View names |
| `--page-eyebrow` | `12px` | Eyebrow lines |
| `--page-track` | `0.16em` | Eyebrow letter spacing |
| `--page-column` | `300px` | Smallest frame column |
| `--frame-radius` | `28px` | Corner radius of a drawn device frame |
| `--frame-zoom` | `0.875px` | Screen pixels per dp of a phone frame at full width |
| `--frame-zoom-tablet` | `0.72px` | The same for a tablet frame |

The preview draws the eyes as plain rounded shapes (46 % radius); the app keeps its own renderer.

### Local model memory card

Models uses the existing dashboard card, select, muted helper/status text and
Save/Discard row. No new palette, font, image, spacing, animation or CSS.
The status is plain text and shows the active cache, not just the saved selection.

## Setup guide

Use the existing scrollable black setup page, native controls and type. The 104 dp eye panel
uses the cyan accent before setup and the system eye colour during practice or replay. Set
captions in white at 16 sp and separate wake examples in cyan at 16 sp. Keep Play/Stop, Skip
and navigation available without sound. Use the existing choice rows for the system recognizer;
keep the audio disclosure visible even if the guide is skipped. Do not speak wake examples.
