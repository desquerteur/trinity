# Trinity 0.3.40: Galaxy S20 FE device checks

Date: 2026-12-09. Device: Samsung Galaxy S20 FE (SM-G780G), Android 13,
ARM64, 1080 x 2400 pixels, density 480. Public signed release, code 49,
source commit `05aa1290d5cef7b974de2ac79b861113239f324d`.

## Setup and safety

- Fresh install: no pre-existing Trinity package or app state was present.
- Used a separate, one-member QA system, not the existing Home system. Compute
  was disabled. The network-first screen detected Wi-Fi and internet before downloads.
- Whisper base q5_1 and Kerstin Piper downloaded and reached ready. The setup
  displayed the local dashboard URL and QR code; its HTTP API worked.
- Granted ordinary microphone and notification permissions. Muted the microphone
  before completing setup, and explicitly set and verified follow-up listening to zero.
- No device owner, admin, overlay, kiosk, boot launch, accessibility, battery
  exemption or network setting was enabled. No personal data was inspected or cleared.

## Observed results

| Check | Result |
| --- | --- |
| Two timers, A at 12 s and B at 14 s | A remained displayed after both expired. B did not replace A while queued. |
| Press A's on-screen Stop | B became current and retained its own visible Stop button. B later timed out normally; a manual Stop on B was not exercised in this pair. |
| Portrait running layout | Countdown and second timer row fitted the screen in captured screenshots. |
| Landscape running and alert layouts | Countdown/label and alert/Stop fitted. Pressing the landscape Stop cleared the alert. |
| Black standby | Running countdown was hidden; an expired timer appeared with a Stop button. Pressing Stop cleared both the alert and its alarm notification. |
| Open menu when timer expires | Menu disappeared and the timer's Stop button appeared. Pressing Stop cleared the alert. |
| Clock standby | Clock plus the Orbit countdown fitted the landscape screen. |
| Accessibility semantics | UI hierarchy exposed the timer announcement and Stop control. Actual TalkBack interaction was not tested. |
| Crash check | No AndroidRuntime crash entries for the running app process during this test. |

## Limits and follow-up

- These are actual single-device UI/lifecycle checks, not proof of audible onset,
  voice-recognition quality, room-distance legibility, tablet layout, simultaneous
  wake arbitration or cross-phone Stop. A second eligible phone was not available.
- Cancellation before audio activation and queued remote tombstones remain covered
  by the 11 deterministic JVM lifecycle tests, not by a two-phone device test here.
- The pre-existing landscape menu clips its lower Diagnostics/Close rows on this
  phone. Settings remains reachable, tapping outside closes the menu, and ringing
  successfully replaces it. Record this as a separate menu usability follow-up.
- One hierarchy capture during an animated alert failed to reach idle. A screenshot
  and API state confirmed the queued timer handover; no device/ADB restart was used.
- Local screenshots and sampled timer states are under ignored `build/s20fe-0340/`.
  They are not published as repository assets.

## Handover

Removed the synthetic timers and verified no active alert. Restored automatic app
rotation and normal dimmed-eyes standby (90 s, night mode off). Kept microphone
muted and follow-up zero. Force-stopped Trinity, removed its temporary ADB forward,
and handed the phone to Filament-Monitor. The installed app and its QA setup remain
for later tests. The A51 and its pending temporary-file cleanup were not touched.
