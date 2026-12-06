# Trinity timer design handoff — alternatives only

Open [index.html](index.html) directly in a modern browser. This folder is documentation, not
an app asset or an implementation. The fixture controls and web Stop/Cancel are local simulations;
the Set form is intentionally disabled. Nothing is sent to Trinity or stored. The first render of
each URL is deterministic. Reset the fixture after clicking an action. See the [timer section of
style.md](../../style.md#timer-explorations--not-approved-for-production) for tokens, layouts and
interaction constraints.

## Screenshot recipes

Use a normal browser window for comparison. Add `shot=1` to hide the study chrome; select one
concept and one surface for a clean image. Capture the face panel (portrait / landscape) and card
separately. These browser frames illustrate intent; they cannot establish phone readability or
brightness.

| Frame | Query on `index.html` | What to judge |
|---|---|---|
| 01 · Poster | `?concept=poster&state=multi&surface=face&shot=1` | Can you read the headline without finding the label? |
| 02 · Orbit | `?concept=orbit&state=running&surface=face&shot=1` | Does the thin arc help without distracting from the digits? |
| 03 · Split | `?concept=split&state=multi&orientation=landscape&surface=face&shot=1` | Do the eyes and next-up row fit without shrinking the main value? |
| Night timer alert | `?concept=poster&state=ring&display=night&surface=face&shot=1` | Stop is immediately obvious without a bright wash. |
| Reminder alert | `?concept=orbit&state=reminder-ring&display=night&orientation=landscape&surface=face&shot=1` | Short state word, full label when it fits, Stop distinct from the pending queue. |
| Dashboard | `?concept=split&state=ring&surface=web&shot=1` | Stop above Running / Scheduled, Cancel per queued item. |
| Clock + countdown | `?concept=poster&state=clock&display=night&surface=face&shot=1` | Clock stays primary; no visual collision. |
| Overflow | `?concept=split&state=stress&surface=face&shot=1` | Long hours stay on one line; long labels are clipped visually only. |

Try `state=scheduled`, `state=empty`, and `state=black` as supporting states. These are intentionally
quiet with no fabricated progress or Stop action.

## Integrator sign-off on real devices (not run in this study)

1. On the A05s, tape 2 m and 3 m marks. Capture portrait and landscape with a real timer; from each
   mark read the remaining time without walking closer. Repeat in daylight and night mode
   (dim room, record system brightness). Include `00:09`, mixed queues, long hours, long labels,
   scheduled-only and enlarged font scale. In screenshots compare visible numerals, not the
   browser mock sizes. Document anything unreadable before choosing/adapting a concept.
2. While on the clock, dim-eyes, and black standby settings, start a short countdown and wait for an
   actual alarm/reminder. Verify no premature wake; verify alert text, contrast, wake behaviour and
   Stop. Try face Stop, spoken “Stopp”, notification action and dashboard Stop in separate runs.
   The face control must not trigger push-to-talk/poke. Stop the ringing alert while leaving another
   item queued. Cancel one scheduled item and confirm that it doesn't dismiss a different alert.
3. At the dashboard, test 320 px viewport and keyboard focus moving through form, Cancel and Stop.
   If a timer reaches zero between polls, it must not appear as ringing until a ring is reported.
   Ensure local Stop is not shown for a known pending event and a `stopped: false` response is not
   silently displayed as a successful stop. With TalkBack, verify localized labels, one alert
   announcement, and no announcements every second.
4. Compare a 60-second countdown on the A05s against the baseline. Watch for dropped frames while
   Luna listens/speaks; if the timer UI adds work every face frame (or to a hidden web tab), correct
   the update scope before shipping. Resume after backgrounding and confirm correct time. Screenshots
   should include foreground mixed queue, night ringing, web and standby. Record device, build,
   orientation and brightness alongside the captures.

Run preview-only checks via `node --test docs/timer-concepts/preview.test.cjs`. They cover frozen
state rendering and interaction models, not Android, voice, network, alarms, or synchronization.
