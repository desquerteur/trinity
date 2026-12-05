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
* Glow: blurred copy at 55 % alpha (blur radius 28 % of the smaller side) + solid core 95 % +
  white highlight oval 22 % in the upper left.
* Motion: spring (damping 0.62, low stiffness) for expressions; blink every 2.2–6.5 s (70 ms close,
  120 ms open, 18 % double blink); gaze drift every 1.4–4.2 s; breathing 3.6 s; thinking = horizontal
  scan 1.4 s. All durations scale with "animation speed".
* Live input: speaking → height +16 % × TTS RMS level; listening → +10 % × mic level.
* States: Sleeping, Idle, Awakening, Listening, Understanding, Thinking, Speaking, Happy, Confused,
  Error, Muted, Disconnected (see `exprFor()` in `ui/Eyes.kt`).

## Typography and layout
* System font; titles 24 sp light; body 16 sp; hints 13 sp dim; status/captions 12–16 sp.
* Settings pages: one column, max width 720 dp, 20 dp padding, sections with 16 dp radius and 16 dp
  padding, 12 dp spacing. Works in portrait and landscape.
* Home: full-screen eyes, system bars hidden, an 8 dp microphone dot bottom centre (cyan listening,
  white recording, grey muted), faint captions above it. Long-press = menu, tap = talk / stop.
* Standby: dimmed eyes (35 %), black, clock (88 sp, drifts a few dp every minute against burn-in),
  clock + date; night mode 22–7 h halves brightness.

## Icon
Adaptive icon: two cyan eye shapes `#5EE7FF` on black.
