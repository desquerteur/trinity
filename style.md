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
