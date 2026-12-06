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

## Timer explorations — not approved for production

These are three alternatives for Luna's face and the dashboard card. They are **not** a design
decision; the current app is unchanged. Toggle the fixtures in
[`docs/timer-concepts/index.html`](docs/timer-concepts/index.html). The CSS dimensions in the
preview are illustrative; the Android sizes below are targets for the implementation and phone gate.

### Shared tokens

| Role | Day | Night | Use |
|---|---|---|---|
| Face / dashboard background | `#000000` | `#000000` | Preserve black around the eyes |
| Card surface | `#0B0F12` | `#0B0F12` | Dashboard only; face stays black |
| Border / inactive progress | `#293743` | `#26323B` | Decorative, not required to interpret status |
| Countdown ink | `#E6EEF3` | `#879CA7` | Default status; independent of user eye colour |
| Secondary ink | `#A7BBC8` | `#758B98` | Label, next-up items, overflow count |
| Progress / focus | `#5EE7FF` | `#5F9BA8` | Ring arc, focus outline; retain the numeral |
| Ringing / Stop ink or fill | `#FFC857` | `#B09764` | Always pair amber with text and a Stop control |
| Text on filled Stop | `#000000` | `#000000` | Filled target with border radius 12 dp / px |

Face digits: system sans, medium (500–600), tabular numerals, line height 1.0–1.1; don't
condense or use neon blur on numerals. Size the **main value** for 2–3 m; not every label is a distance
target. Aim for 72–88 sp portrait / 64–80 sp landscape (Orbit 56–72 sp) and roughly 9–12 mm
physical digit height as a first prototype target, **not** a readability claim. Test the actual letter
and number recognition from both distances. Allow `00:09`, `09:59`, `1:00:00` and long hour values
without wrapping; compact long values before clipping or pushing the eyes off screen.
Use 12–14 sp captions with at most one ellipsized visual line, full content in accessibility semantics.
Web: system sans 24 px primary, 16 px labels/body, 13–14 px metadata, tabular numerals.

Face: 16 dp beyond safe insets horizontally, 8–12 dp between groups, 12 dp above Stop/manage
surface; Android action targets at least 48×48 dp (Stop ideally 56 dp high), with 8 dp gap.
Web: 16 px card padding/radius, 8 px gap, 12 px between sections and wrapped rows, controls at least
44 px high; allow focus and zoom. At narrow widths the input and action can stack; never force
horizontal scroll or put Cancel next to the Stop alert action. Use text action labels, no emoji or new
assets, and keep the system eye shapes/glow treatment rather than adding a second blur.

### Layout alternatives

| Concept | Face (portrait → landscape) | Ringing and Stop | Multiple items and dashboard card | Trade-off to validate |
|---|---|---|---|---|
| **Poster** | Oversized headline above centered eyes in both orientations; one-line label/count beneath headline. Base spacing 12 dp. | Headline becomes “Time's up”, “Alarm” or “Reminder”; title below it, wide Stop button under the eyes. | Earliest running countdown plus `+N more`; if no countdown, show next scheduled time as a wall-clock event. Dashboard is a large next-item header and compact table below. | Strongest digit hierarchy; check the header never collides with eyes, especially landscape. |
| **Orbit** | Shrink the eyes slightly and put a 140–168 dp portrait / 112–144 dp landscape countdown dial beneath them, with numerals inside. 3 dp stroke, one clockwise arc for fraction left. | Replace the arc/number with a static amber outline and a short state word; label and Stop below, not inside a small circular target. | Show one leading timer, label and overflow; without a countdown, use a plain next-event time without a progress arc. Dashboard has a compact leading dial and a normal list. | Strong remaining-fraction cue; smallest digits and most vertical pressure. Validate whether it is readable at 3 m. |
| **Split** | Eyes above a two-column ledger in portrait; eyes left / ledger right in landscape (roughly 44/56). Thin divider, 12–16 dp inset. Main value and a visible next-up row. For narrow portrait or large fonts, collapse to one column and `+N more`. | Alert replaces the primary ledger content, with title and Stop; queue remains secondary, never interactive while ringing on the face. | Show one next item explicitly and count the rest. Dashboard separates “Running” from “Scheduled” so countdowns cannot be mistaken for clock times. | Most useful with concurrent items; least room for long labels or a long elapsed hours display. |

### State and motion rules (shared)

* Keep existing wake/stop/notification/voice behaviour and alert eye ownership. A Stop is not a
  Cancel. Stop acts on the current alert, not the queue; the web shows a local ringing banner only
  while its serving phone says it's ringing. A Stop response with `stopped: false` is not success.
  No extra sync, snooze or “stop all” in these concepts.
* Order by due time with stable ID tie-break, prioritize the leading countdown while one is running,
  then show other items as a queue (scheduled events are local time with day/kind). At zero, never
  display a negative timer or invent a ringing state. Only the authoritative ringing event shows
  Stop; leave a short-lived zero or drop the expired row when the source removes it.
* Idle without items remains the original face. Running overlays must not wake standby or override
  the intentional black standby; clock mode retains its clock, reserves distinct timer space or
  falls back to one compact line if short on height. The existing wake policy takes precedence for
  actual alerts. In night mode use the explicit dim palette and keep existing eye dimming; verify
  brightness on the A05s LCD including alerts, not just against the screenshot on a desktop.
* Keep captions, microphone dot and face gestures available outside the alert action. Reserve their
  insets; when voice is active prefer secondary metadata collapse over overlap. During a real
  ring, prioritize the explicit Stop target and ensure its tap doesn't also start listening or
  poke an eye. Include a localized accessibility label and announce transition to ringing once,
  not a live announcement per countdown second. Keep focus when browser countdown text changes.
* No frame-loop countdown or animated arcs; compute from deadline once per visible second and
  update just the relevant texts/dial paint. No list sorting on every tick, timers for hidden
  dashboard tabs, extra blur/shaders, shadows, sound or per-tick haptics. Recompute on return;
  reuse face rendering. For state entry only, at most a single optional 120–160 ms opacity
  transition; no full-screen flash or pulse. Suppress optional motion for reduced motion/night.
  The preview deliberately uses no timer motion so frames are repeatable.

### Local model memory card

Models uses the existing dashboard card, select, muted helper/status text and
Save/Discard row. No new palette, font, image, spacing, animation or CSS.
The status is plain text and shows the active cache, not just the saved selection.
