# Trinity

**One assistant. One personality. All your old phones.**

Trinity turns Android phones into one shared voice assistant. Each phone shows the same
animated eyes and can speak with the same personality. **Wake detection runs on the phone.
Speech recognition defaults to Android’s speech service, often Google, which may send
command audio to its servers.** Choose Whisper for on-device transcription. See [Privacy](#privacy).

## Built with the community

Trinity is built **with and for its community**. Bring your ideas, bugs, real-world needs
and contributions to our [existing GitHub issues](https://github.com/desquerteur/trinity/issues)
and [pull requests](https://github.com/desquerteur/trinity/pulls). Your feedback and everyday
use cases help shape what we build next. We review proposals together with the community;
not every suggestion is promised a release. See [CONTRIBUTING.md](CONTRIBUTING.md) to take part.

> **0.3.x prerelease.** See [GitHub Releases](https://github.com/desquerteur/trinity/releases)
> for signed APKs, versions and checksums. For test scope see [device checks](docs/qa/),
> [benchmarks](docs/perf/BIG-MODELS.md) and [earlier testing](docs/TESTING.md).
> Full two-phone acceptance of the current build is still pending.

## What you can do

* **Guided setup:** follow the animated face, captions and optional offline Android narration
  in German or English. Try the time or ask for help without a language model. Replay from
  Settings. See the [setup guide](docs/SETUP-GUIDE.md).
* **Voice:** microWakeWord, Android recognition or whisper.cpp, streamed llama.cpp answers
  and Piper speech. Use the wake phrase or tap to talk. The follow-up window is adjustable.
* **Shared timers, alarms and reminders:** use the app, voice or the local web dashboard.
  The dashboard also offers model selection, custom model import, chat and MCP configuration.

* **Animated eyes** with 12 states driven by the real pipeline state, the real microphone level and
  the real TTS output level; colours, shapes, brightness, speed, standby (dimmed eyes, black, clock),
  night mode, portrait/landscape/auto. The face is alive: it flinches when shouted at and leans in
  for a whisper, follows your finger, enjoys being stroked, gets dizzy when rubbed, and does not
  like being poked in the eye (keep poking and it sulks).
* **Several phones, one system:** mDNS discovery, pairing by QR code or 6-digit code (also manual IP
  / Tailscale), end-to-end encrypted device links (AES-256-GCM), heartbeats, reconnect, coordinator
  election with terms and split-brain protection, shared settings and shared conversation.
* **Device arbitration:** phones that hear the same wake phrase coordinate to choose one responder.
* **Load-balanced inference:** phones without a model (or on battery) get answers from the others;
  requests are moved if a node leaves.
* **Portable mode:** take a phone off the charger - it keeps running as Trinity on battery, becomes a
  voice satellite, hands its coordinator role and running requests to docked phones, and takes its
  roles back when docked again. Alone (e.g. outside the house) it answers with its own model.
* **In-app updates** (0.1.1+): Trinity checks GitHub Releases every 6 h (or on demand), and phones of
  one system tell each other about newer builds, so only one phone downloads it from the internet and the
  others take it over Wi-Fi. Each APK is checked (size, SHA-256, same signing key) and installed
  with one tap in Android's installer. See [docs/UPDATES.md](docs/UPDATES.md).
* Optional OpenAI-compatible endpoint (Ollama, LM Studio, llama.cpp server, cloud - only if you
  configure it).

Combined model inference is experimental. Do not assume it beats running a model on one
phone. See the [performance notes](docs/perf/BIG-MODELS.md) before enabling it.

## Install

1. Download the signed APK from [Releases](https://github.com/desquerteur/trinity/releases)
   on each Android 8.0+ phone with 64-bit ARM. Open it and allow installation from that
   source if Android asks.
2. On the first phone, select a language and **Create a new Trinity system**. Check Wi-Fi
   and internet access, then choose the device name, room, personality and compute role.
3. Before granting microphone access, choose Android recognition or Whisper. Start Trinity
   and check model downloads and the local web address. Wait for the models you need.
4. To add a phone, long-press beside the eyes on an existing member, choose **Add device**,
   then **Join an existing system** on the new phone. Use the QR code or six-digit code.
   Joining keeps the existing system’s settings.
5. On a new system, try **Hey Luna**, wait for the cue and ask *What time is it?* or
   *Wie spät ist es?* Use your configured wake phrase if different. For help, ask *Help*
   or *Hilfe*. Tap beside the eyes to speak without the wake phrase.

Use **Settings → Updates** for subsequent builds. Keep the prerelease channel selected
for 0.3.x patches. Updates do not require a fresh setup.

## Build

See [docs/BUILD.md](docs/BUILD.md). Short version:

```bash
bash native/build-android.sh       # llama.cpp + whisper.cpp for arm64 (pinned commits)
./gradlew :app:testDebugUnitTest :app:assembleRelease
```

## Documentation

* [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) – engines, roles, portable mode, cluster protocol, security
* [docs/UPSTREAM.md](docs/UPSTREAM.md) – analysis of Ava, DistAI, PhoneBorg, llama.cpp, whisper.cpp, Piper, microWakeWord; versions; why this base
* [docs/UPDATES.md](docs/UPDATES.md) – in-app updater, cluster update propagation, release flow
* [docs/TESTING.md](docs/TESTING.md) – test report and hardware status
* [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) – licences
* [style.md](style.md) – visual design

## Privacy

* **Wake vs. transcription:** microWakeWord checks the wake phrase on the phone. For
  commands after activation, tap-to-talk or enabled follow-ups, Trinity defaults to the
  [Android speech service](https://developer.android.com/reference/android/speech/SpeechRecognizer).
  Its provider depends on the device. It may process audio remotely. If unavailable or
  if recognition fails, Trinity can fall back to Whisper and may need you to speak again.
* **Local transcription:** select **Whisper** during setup or in **Settings → Models →
  Speech recognition engine**. This applies across the system. Each phone needs the
  Whisper model. This changes transcription, not how answers are researched or shared.
  Setup narration uses an installed offline Android voice when available; normal local
  speech output uses Piper.
* **Paired phones:** recent conversation memory is shared by default. Change it in
  **Settings → Memory**. Devices also exchange system settings and timers. Optional
  name training shares voice templates. The dashboard uses HTTP on the local network;
  use a trusted network, set a web PIN and do not expose it to the public internet.
* **Other network use:** model downloads, connectivity checks and update checks use the
  internet. Web research can send search terms to search providers and fetch pages.
  Configured external inference services and MCP tools can receive prompts or tool inputs.
  Choosing Whisper does not turn these features off.

## Roadmap

1. Hardware test on several phones, battery/thermal tuning, compatibility matrix
2. OpenAI-compatible API gateway with per-app API keys, rate limits and usage stats
3. Validate combined inference and disconnected fallback across real phones
4. "Hey Trinity" microWakeWord model; wake-word import
5. Home Assistant (tool calls, per-device permissions, confirmation, state feedback)
6. Long-term memory with search, export and per-user privacy

## Licence

GPL-3.0-or-later (required by the bundled Piper text frontend / espeak-ng). Built on
[llama.cpp](https://github.com/ggml-org/llama.cpp), [whisper.cpp](https://github.com/ggml-org/whisper.cpp),
[DistAI](https://github.com/alex8819/DistAi), [Ava](https://github.com/brownard/Ava),
[microWakeWord](https://github.com/OHF-Voice/micro-wake-word), [Piper](https://github.com/OHF-Voice/piper1-gpl)
voices via [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) - thank you.
