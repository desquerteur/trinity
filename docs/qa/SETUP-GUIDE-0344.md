# Welcome guide and speech recognition — 18 December 2026

**Target:** signed Trinity 0.3.44 (53), APK SHA-256
`a0dc8a6b2c5239a91c8d2a6352e04ec59d3d9c9a1dcee79cfdca13d395d3bae8`.
Android 14, single read-only x86_64 emulator with ARM translation, two
virtual cores, 2560 MiB RAM. Host audio disabled. This is not a two-phone
test or an assessment of speaker quality.

## Upgrade without clearing app data

Install signed 0.3.43 (52) over the already configured test device. Set
recognition to Whisper, not the Android default, and language to German.
Read back the values, force-stop the app and install 0.3.44 with
`adb install --no-streaming -r`. After launch, the dashboard returned the
same device ID, language, assistant name and Whisper choice. Both
“Hey Luna, Hilfe” and “Help!” returned a nonempty answer from the help
handler with no external sources.

## Fresh setup

Only on the disposable emulator, clear Trinity between cases. Select the
language, create a system, use the online network step, disable local LLM
compute and continue without microphone or notification permission.
Check help, confirm there are no timers, force-stop, relaunch and compare
the system settings. In all four cases the selected language and recognizer
persisted, the assistant was Luna and the wake model was `hey_luna`.

- With no TTS service, both languages showed a localized text fallback.
  Skip the guide in English. In German, restart the guide and follow the
  captions through the first question, example and help. Both kept
  Android speech recognition.
- For narrated cases, select Whisper on the permissions page and follow
  the three practice pages. Check Android TTS events and the change between
  the play and stop controls. These indicate engine activity, not audible
  output. The setup narrator uses Android TTS, not the Piper answer voice.

## Whisper download

The model was absent before setup. During German setup with Whisper selected,
the partial download reached 59,707,625 bytes. The final file on Android
matched the catalog SHA-256
`422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898`.
The bundled server reported ready again after restart.

## Transcription and timing limit

Send a 16 kHz, mono, PCM16 WAV (56,938 frames) through an ADB forward to
the app-started Whisper server on device loopback port 18081. POST to
`/inference` with multipart fields `response_format=json`, `temperature=0.0`,
`language=de` and the WAV as `file`. Expected and observed:

> Wie wird das Wetter morgen in Salzburg?

This was a **server-level transcription**, not a microphone turn. One
request was interrupted by a planned app restart. A separate foreground
request timed out at the test client's 90-second limit. With the app in
the background and a longer client timeout, the response took about
70 seconds (17:11:46–17:12:56). This exceeds the 60-second read timeout
in WhisperStt. Do not infer in-app success or phone latency from this
result. Repeat on native ARM hardware before drawing conclusions about
performance. No timeout or recognizer default was changed.

## Test environment notes

- The emulator stayed online despite the initial test proxy. Use Next
  when the server is reachable. The offline network branch was not tested.
- Wait for progress updates to settle before dumping the accessibility
  tree. A missing tree during German downloads was resolved by retrying
  on the same screen, without resetting the app.
- Installing the eSpeak 1.52.0 APK alone was not sufficient. Its separate
  setup activity crashed before the upgrade test, and the engine had no
  voice data. Start its exported DownloadVoiceData activity and wait for
  installation to finish. Rerun the English case. Android then recorded
  successful speech events for both English and German; Trinity showed
  the stop control and returned to the play control in each language.
- A second concurrent UI dump failed because UiAutomationService was
  already registered. Use a single UI driver. The crash buffer contained
  that failure and the external eSpeak setup exception, not a Trinity crash.
- After the final English run, the dashboard root and `/api/state` each
  returned HTTP 200. The emulator and its temporary ADB forwards were removed.

## Release JVM suite

On 18 December 2026, `:app:testReleaseUnitTest` ran against the unchanged
0.3.44 app and Gradle sources. All 154 tests passed, including the five
SetupGuideTest cases. The 27 XML reports were newer than the run start;
their totals matched the individual test cases, with no failures, errors
or skips. These tests do not exercise a live Android microphone.
