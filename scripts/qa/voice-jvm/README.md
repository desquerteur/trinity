# Offline voice recovery fixture

Run `python scripts/qa/voice-jvm/run.py` from the checkout with JDK 17 and
the project’s Kotlin 2.3.10 and coroutines 1.10.2 dependencies already cached
in Gradle. The runner does not download dependencies, invoke Gradle or use
ADB. It compiles the working copies of AndroidStt, PiperTts and PlaybackBuffer
into a temporary directory, not the APK. The doubles here must stay **outside**
the Android source sets.

The synchronous Handler models an adversarial ordering: a recognizer can
deliver an error during cancel, or deliver a final immediately on start.
We keep the old listener after destruction to inject late words and level
updates during another turn. The fake synthesizer supplies sixteen samples.
The output can stop inside a write, hand off to another utterance before
the write returns, or accept only part of a buffer. Timeouts are watchdogs
for non-returning operations, not performance measurements.

## Results on 2026-12-19

The baseline used the unmodified app sources at v0.3.45. The local patch
closes recognition before service cancellation, ignores callbacks after
completion, isolates Stop per playback, lets writer completion end a wait
for more input, and counts only accepted frames. The same eight cases ran
before and after the patch. These are synthetic outcomes, not phone results.

| Scenario | v0.3.45 | Local patch |
| --- | --- | --- |
| pre-cancelled turn never opens the mic | FAIL | PASS |
| cancel wins over a synchronous service error even with partial text | FAIL | PASS |
| late partial and RMS after final cannot overwrite the next wake | FAIL | PASS |
| timeout drops callbacks and a genuine failure still permits fallback | FAIL | PASS |
| Stop during write, then new speech, never revives old PCM | FAIL | PASS |
| Stop unblocks a stream even when the producer stays open | FAIL | PASS |
| announcement retries short writes and drains only accepted frames | FAIL | PASS |
| normal stream reports first PCM once and releases | PASS | PASS |

## What still needs the A51 and A05s

- Confirm the idle Home state, Android recognition first (no Whisper fallback
  counted), silence and noise, wake after cancel, and actual microphone
  reacquisition. Check that the old caption and level do not reappear.
- Check simultaneous wakes produce one answer and a disconnected peer
  recovers. Measure command capture to recognized text separately from
  audible onset. Do not equate the first PCM write with speaker output.
- Tap Stop during synthesis and playback; wake again immediately. Listen for
  replay, tails or missing new speech. Test timer Stop from Home, notification
  and the other phone while a second alert is queued. A stale Stop for A
  must not dismiss B. Inspect each phone’s crash buffer.
- This fixture does not exercise wake-word detection, actual main-loop or
  audio scheduling, native JNI, cluster delivery or the timer manager. It
  does not enable spoken in-answer Stop or change any device settings.
