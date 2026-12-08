# Trinity timer views — final design

One timer design system for the face, the standby display and the dashboard card. The three
earlier concepts are now three views of one system, each with a home:

| View | Used for | In short |
|---|---|---|
| Poster | Portrait face | Countdown above the eyes; the eyes do not move |
| Split | Landscape face | Eyes left, a ledger with the countdown and the queue right |
| Orbit | Clock standby (phone and tablet) | A remaining-time dial beside the clock |

Trinity picks the view itself; there is no setting. The rules, every colour, size, font and motion
value, the contrast table and the legibility table are in the
[Timer views section of style.md](../../style.md#timer-views). That section is the single source
of truth.

| File | What it is |
|---|---|
| `index.html`, `preview.css`, `preview.js` | Offline preview. Every frame is drawn to scale in dp from the same arithmetic the app would use |
| `preview.test.cjs` | 18 Node tests: fixtures, layout, states, and that style.md, the preview and the patch agree |
| `compose-proposal.patch` | The matching Compose change for `app/`. A proposal: **not applied, not compiled** |

Nothing here is an app asset. The preview never connects to Trinity; Stop and Cancel are local
simulations and the Set form is disabled.

## Preview

Open `index.html` in a current Chromium or Firefox (it needs CSS container queries). Controls map
to URL parameters, so every frame has a stable address:

| Parameter | Values |
|---|---|
| `concept` | `all`, `auto` (what Trinity would pick), `poster`, `orbit`, `split` |
| `state` | `multi`, `running`, `paused`, `busy`, `ring`, `reminder-ring`, `alarm-ring`, `scheduled`, `clock`, `black`, `stress`, `empty` |
| `display` | `day` (normal), `night` (dim palette) |
| `orientation` | `portrait`, `landscape` |
| `device` | `phone` (411 × 914 dp), `tablet` (711 × 1138 dp) |
| `surface` | `both`, `face`, `web` |
| `shot` | `1` hides the page chrome and stops the alert pulse for repeatable screenshots |

| Frame | Query | What to judge |
|---|---|---|
| Portrait face | `?concept=auto&state=multi&surface=face&shot=1` | Is the countdown the first thing you read, with the eyes untouched? |
| Landscape face | `?concept=auto&state=busy&orientation=landscape&surface=face&shot=1` | Three timers, one paused: is it clear which is which? |
| Tablet standby | `?concept=auto&state=clock&device=tablet&orientation=landscape&surface=face&shot=1` | Dial, clock and queue from across the room |
| Paused | `?concept=all&state=paused&surface=face&shot=1` | Readable as paused without colour |
| Timer rings | `?concept=auto&state=ring&surface=face&shot=1` | Stop is obvious; nothing else competes |
| Reminder rings at night | `?concept=auto&state=reminder-ring&display=night&orientation=landscape&surface=face&shot=1` | The reminder text is the headline; no bright wash |
| Alarm rings | `?concept=auto&state=alarm-ring&surface=face&shot=1` | The time is the headline |
| Scheduled only | `?concept=auto&state=scheduled&surface=face&shot=1` | The face stays the face; one quiet line |
| Long values | `?concept=all&state=stress&surface=face&shot=1` | `123:14:56` on one line, labels ellipsized |
| Dashboard | `?concept=auto&state=ring&surface=web&shot=1` | Stop above Running / Scheduled, Cancel per item |

Under each frame the page prints what the tokens come to there, for example
`Value 144 sp · digits 16.3 mm · 18.6′ at 3 m`.

## Checks

`node --test docs/timer-concepts/preview.test.cjs` (no dependencies). Besides the fixture and
interaction tests it verifies that

* every token in `preview.css` and `preview.js` is listed in style.md with the same value, and the
  stylesheet has no literal colour, length or duration outside its token blocks;
* the contrast table in style.md equals the computed WCAG ratios and every pair meets its minimum;
* in every view, device, orientation and state nothing overlaps the eyes, leaves the screen or
  outgrows its box, and `MM:SS` never falls below its minimum size (also at 360 × 640 dp);
* the legibility table in style.md equals the computed digit heights and visual angles;
* `compose-proposal.patch` only touches `app/src`, uses only style.md colours and carries the same
  scale and metric numbers.

The preview was additionally rendered in Chromium for all 144 view × device × orientation × state
combinations with an overflow and overlap probe on the real DOM: no findings.

## Compose proposal

`git apply docs/timer-concepts/compose-proposal.patch` from the repository root (it applies
cleanly to `main` at `dd4558d`). It

* adds `ui/TimerBoard.kt`: tokens, the layout arithmetic (`timerPlan`, a port of `plan()` in
  `preview.js`) and the composables;
* changes `ui/Home.kt`: replaces the emoji countdown chips with the timer board, lets a view move
  the eyes into a part of the screen (drawing and touch use the same frame), hides the spoken
  caption while something rings, and shows one quiet line when only alarms or reminders are set;
* adds `TimerPlanTest`, which pins the layout to the numbers of the preview.

It has not been compiled or run: Gradle builds were out of scope for the design pass. Expect to
fix small compile issues before the first build.

## Open before it ships

1. **Build and unit tests.** Apply the patch, build, run `TimerPlanTest`.
2. **Pause does not exist yet.** `TimerItem` has no paused state and the parser has no "pause" /
   "resume". The paused look is designed and the code accepts a `pausedLeft` map, but nothing
   fills it. Until then the paused state cannot appear.
3. **Black standby now shows no countdown** (before: dim chips). This is deliberate, see style.md.
4. **On-device gate** (A05s or A51, and the SM-T720 tablet), not done in this pass:
   * tape marks at 2 m, 3 m and 5 m; read a real countdown in each view, by day and in night mode;
     include `00:09`, a value over an hour, a long label and font scale 1.3;
   * start a countdown in clock, dimmed-eyes and black standby and let it ring: no early wake,
     correct alert, Stop by button, by voice ("Stopp"), by notification and from the dashboard;
   * the Stop button must not start listening or poke an eye; pokes and strokes must still land
     on the eyes when Split or Orbit has moved them;
   * watch a 60 s countdown while Luna listens and speaks: no dropped frames;
   * TalkBack: one announcement when ringing starts, none per second.
5. **Dashboard.** The card in `app/src/main/assets/web/index.html` is unchanged; the preview shows
   the target.
