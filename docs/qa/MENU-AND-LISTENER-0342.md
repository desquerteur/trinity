# Home menu and listener recovery — Android 14, 15 December 2026

Post-release checks with the signed arm64 APKs on the Android 14 release-test
AVD (x86_64 with ARM translation). Both runs used isolated read-only boots,
no snapshots and no audio. The AVD had an existing 0.3.0 setup. Each upgrade
kept its app data inside the disposable instance.

## Landscape menu (0.3.41)

At 2400 × 1080 and 420 dpi, a long press opened the Home menu. UI Automator
reported a scrollable panel with vertical bounds 32–1048 px. Close was off
screen initially. After scrolling up, Diagnostics (769–822 px) and Close
(906–959 px) were both fully inside the panel. Tapping Close dismissed the
menu. Reopening, scrolling and tapping Diagnostics opened the technical log.
This checks the fix for the [S20 FE finding](TIMER-0340-DEVICE.md), not a
retest of that handset or a TalkBack test.

## Busy dashboard port (0.3.41 → 0.3.42)

Use a disposable emulator with an existing Home setup. Stop Trinity, hold
device TCP port 47800 with a temporary ADB reverse mapping to an unused host
port, then cold-launch the app. Do not send requests through the placeholder.
Release the mapping after at least two five-second retry intervals. Use a
fresh ADB forward to check the actual listener; remove it after testing.

- **0.3.41 control:** two free-port starts succeeded. With the port held,
  TrinityService crashed on the main thread. The exception chain included
  JobCancellationException and BindException (address already in use).
- **0.3.42, code 51:** startup logged one unavailable-port warning. The same
  process (PID 4259) survived the hold and served requests after release.
  The listener was logged 16.01 s after the initial warning, followed by
  NSD registration 1.09 s later. These intervals include the deliberate
  hold; they are not a measurement of recovery time from port release.
- The info endpoint identified Trinity. The dashboard and state API both
  returned HTTP 200. After a force-stop and normal cold launch with the
  port free, a new process (PID 4452) passed the same checks. Android denied
  optional port 80 in both cases. The crash buffer was empty.
- Removed the temporary mappings and shut down both emulator instances.
  Local evidence is under the ignored build/menu-0341 and build/qa-0342
  directories and build/qa-0342-run.log.

All 149 release JVM tests passed with no skips. No physical device was involved. This test does not establish
peer discovery across a LAN, coordinator failover or two-phone voice behavior.
