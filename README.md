# Trinity

**One assistant. One personality. All your old phones.**

Trinity turns ordinary Android phones - the ones in your drawer - into one shared, local voice
assistant: an open alternative to Alexa and Google Home. Every phone runs the same app, shows the
same animated eyes and speaks as the same personality with a shared conversation. Wake word, speech
recognition, the language model and the voice all run on the phones themselves.

## Built with the community

Trinity is built **with and for its community**. Bring your ideas, bugs, real-world needs
and contributions to our [existing GitHub issues](https://github.com/desquerteur/trinity/issues)
and [pull requests](https://github.com/desquerteur/trinity/pulls). Your feedback and everyday
use cases help shape what we build next. We review proposals together with the community;
not every suggestion is promised a release. See [CONTRIBUTING.md](CONTRIBUTING.md) to take part.

> Status: **0.1.1 – MVP with in-app updates.** See [What works](#what-works-in-01x) and
> [docs/TESTING.md](docs/TESTING.md) for what is verified on real hardware.

## What works in 0.1.x

* **Local voice pipeline:** microWakeWord (on-device) → end-of-speech detection → whisper.cpp →
  llama.cpp (Qwen2.5 GGUF) streamed sentence by sentence → Piper voice. Follow-up questions without
  a new wake word, barge-in with the wake word, tap-to-talk, German and English.
* **Animated eyes** with 12 states driven by the real pipeline state, the real microphone level and
  the real TTS output level; colours, shapes, brightness, speed, standby (dimmed eyes, black, clock),
  night mode, portrait/landscape/auto. The face is alive: it flinches when shouted at and leans in
  for a whisper, follows your finger, enjoys being stroked, gets dizzy when rubbed, and does not
  like being poked in the eye (keep poking and it sulks).
* **Several phones, one system:** mDNS discovery, pairing by QR code or 6-digit code (also manual IP
  / Tailscale), end-to-end encrypted device links (AES-256-GCM), heartbeats, reconnect, coordinator
  election with terms and split-brain protection, shared settings and shared conversation.
* **Device arbitration:** when several phones hear the wake word, exactly one answers.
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

Not yet: model sharding across phones, the OpenAI-compatible API gateway for other apps, Home
Assistant, long-term memory, a custom "Hey Trinity" wake word. See [ROADMAP](#roadmap).

## Install

1. On each phone open the [latest release](https://github.com/desquerteur/trinity/releases/latest)
   and download `trinity-<version>.apk` (Android 8.0+, 64-bit ARM).
2. Open the file and allow "install unknown apps" for your browser when Android asks.
3. First phone: **Create a new Trinity system** → name, room → personality (name, language, wake word,
   voice) → model → permissions. The models are downloaded once over Wi-Fi
   (≈ 60 MB speech recognition, ≈ 65 MB voice, 0.5-2 GB language model) and checked with SHA-256.
4. More phones: on a phone that is already set up, long-press the screen beside the face (or keep
   holding on the face for about two seconds) → **Add device** and scan the QR code with the new
   phone (*Join an existing system*), or type the 6-digit code.
5. Say the wake word (e.g. "Hey Jarvis") or tap the screen – between or beside the eyes, a tap on
   an eye is a poke – then ask: *"Wie spät ist es?"*

Updating: from 0.1.1 on, Trinity updates itself (Settings → Updates, or the banner on the face). 0.1.0 has
no updater yet – install 0.1.1 over it once by hand; settings and pairing are kept.

Tips: allow Trinity to ignore battery optimisation; keep phones on chargers; on Xiaomi/Huawei/Samsung
also allow autostart / "unrestricted" battery use.

| Phone RAM | Suggested model |
|---|---|
| 2–3 GB | Qwen2.5 0.5B, or "voice satellite only" |
| 4–6 GB | Qwen2.5 1.5B (default) |
| 8 GB+ | Qwen2.5 3B |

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

Audio is analysed on the phone for the wake word and is not stored or sent anywhere before it is
heard; after it, the recording is transcribed on the same phone and discarded. Only text travels
between your paired phones, encrypted. No cloud, no telemetry, no account. The only internet requests besides model downloads are the
update checks against the public GitHub Releases API (no identifiers sent; channel selectable). The model servers listen
on localhost only.

## Roadmap

1. Hardware test on several phones, battery/thermal tuning, compatibility matrix
2. OpenAI-compatible API gateway with per-app API keys, rate limits and usage stats
3. Model sharding (llama.cpp RPC through an authenticated tunnel) and a benchmark-driven deployment planner
4. "Hey Trinity" microWakeWord model; wake-word import
5. Home Assistant (tool calls, per-device permissions, confirmation, state feedback)
6. Long-term memory with search, export and per-user privacy

## Licence

GPL-3.0-or-later (required by the bundled Piper text frontend / espeak-ng). Built on
[llama.cpp](https://github.com/ggml-org/llama.cpp), [whisper.cpp](https://github.com/ggml-org/whisper.cpp),
[DistAI](https://github.com/alex8819/DistAi), [Ava](https://github.com/brownard/Ava),
[microWakeWord](https://github.com/OHF-Voice/micro-wake-word), [Piper](https://github.com/OHF-Voice/piper1-gpl)
voices via [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) - thank you.
