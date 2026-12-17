# Delayed Stop during a timer handover — 17 December 2026

**Passed on signed 0.3.43 (code 52), Android 14 emulator.** A second client
stopped alert A while a browser request for A was in flight. Alert B kept
ringing even though both timers had the same label. The browser then stopped
B separately.

Use a disposable, single-member setup with no timers pending. This run used
a read-only release-test AVD with audio disabled, the published arm64 build,
an ADB forward to port 47800, and Chromium in a fresh Playwright context.
Both clients talked to the same Trinity process.

## Reproduce the browser race

1. Open the dashboard and create two timers with the same label, five and
   eight seconds long. Record their distinct IDs from POST `/api/timers`.
2. Wait until both deadlines have passed and A is still ringing. Intercept
   just the next browser POST to `/api/timers/stop` with Playwright page routing.
   Click Stop and hold that request. Its JSON body must name A by ID.
3. From a separate HTTP client, POST the same body to the same endpoint.
   Wait for B's ID in both GET `/api/timers` and the dashboard Stop button's
   `data-id`. The visible label is deliberately unchanged.
4. Let the original browser request through. The dashboard reported
   “That alert already ended”. B stayed active. Clicking its Stop button
   then cleared the alert.

## API and Android checks

- In a separate pair (six and nine seconds), replaying A's Stop returned
  `stopped: false` and B's `ringingId`. Blank, null and numeric IDs and malformed
  JSON returned HTTP 400 without stopping B. B's own ID worked.
- For two more alerts, legacy clients sent `{}` and an empty body respectively.
  Both stopped the current alert.
- Android listed separate `trinity-stop:<id>` pending intents for A and B.
  Notification 9 was present for B and gone after cleanup. The process
  stayed alive, and the crash buffer was empty.
- All 149 release JVM tests passed with no skips.

This extends the [queue test](MENU-AND-LISTENER-0342.md). It does not test
physical taps on Home or the notification, audible playback, TalkBack or
propagation between two phones. Local evidence: `build/qa-timer-0343.log`
and `build/qa-timer-0343/` (ignored).
