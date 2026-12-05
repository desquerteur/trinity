# Upstream analysis and versions

Read on 5 December 2026. Every upstream project was cloned and its code read before deciding what
to reuse. Pinned versions are what Trinity 0.1.0 is built from.

| Project | Licence | Commit / version used | What Trinity takes |
|---|---|---|---|
| [llama.cpp](https://github.com/ggml-org/llama.cpp) | MIT | `0a069810e605f3d5486bfea489164dba46647614` (5 Dec 2026) | `llama-server` (local inference, OpenAI-compatible, streaming) and `ggml-rpc-server` (model sharding worker), built for arm64 in three CPU variants |
| [whisper.cpp](https://github.com/ggml-org/whisper.cpp) | MIT | `197887742188b0ca0368e350b6815e57a80e1375` (1 Dec 2026) | `whisper-server` (speech-to-text with the model kept loaded) |
| [DistAI](https://github.com/alex8819/DistAi) | MIT | `b1c17109498e87b3db99f8f23648d84483b68bb9` | Architecture of the inference/cluster engine: llama.cpp servers as bundled executables in `nativeLibraryDir`, CPU variant selection (v8 / v8.2 dotprod+fp16 / v8.6 i8mm), big-core detection, build script, unbuffered stdout, RPC thread-pool patch (`native/patches/llama.cpp/rpc-threadpool.patch`) |
| [Ava](https://github.com/brownard/Ava) | Apache-2.0 | `2c76f5106597b309ab97d4d586c24c5d872c85ae` | microWakeWord detector (Kotlin + LiteRT), the native TFLite micro-frontend module (`microfeatures/`), wake-word models and manifests, microphone handling pattern |
| [microWakeWord](https://github.com/OHF-Voice/micro-wake-word) | Apache-2.0 | `4665173cd35f1cff9a61e06fc427f124766c488e` | Model format; training pipeline for the planned "Hey Trinity" model |
| [PhoneBorg](https://github.com/dzaczek/phoneborg) | Apache-2.0 | `743ed86023eccb6f7fb789edb9d6310469618db4` | Ideas only (no code): picker/router scoring, failover, prewarm, access tokens for the API gateway. Its controller is a Go server that drives phones over adb from a PC, which the spec rules out as a requirement. |
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) | Apache-2.0 | release `v2.0.3` AAR (`app/libs/sherpa-onnx-2.0.3.aar`, SHA-256 `4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50`) | onnxruntime-based runner for Piper VITS voice models |
| [piper-phonemize](https://github.com/csukuangfj/piper-phonemize) (Android build) | GPL-3.0 | `v1.6.1` (JitPack) | Piper's text frontend (espeak-ng) |
| Piper voices ([rhasspy/piper-voices](https://huggingface.co/rhasspy/piper-voices), repackaged by sherpa-onnx `tts-models`) | per voice, see MODEL_CARD | see `ModelCatalog.kt` (SHA-256 pinned) | kerstin, ramona, thorsten (de), amy, lessac, ryan (en) |
| [piper1-gpl](https://github.com/OHF-Voice/piper1-gpl) | GPL-3.0 | – | Reference for the Piper pipeline (phonemize with espeak-ng → VITS). Its C++ runtime is not built separately because sherpa-onnx already runs the same models on Android. |
| [Home Assistant core / android](https://github.com/home-assistant) | Apache-2.0 | – | Planned (phase 6): conversation/intent API via the HA REST/WebSocket API with long-lived tokens |

## Why this base

* **DistAI as the core of the cluster engine.** It is the only project that already runs llama.cpp on
  phones as a cluster without a PC (mDNS discovery, split planner, coordinator, OpenAI API). Its key
  trick - ship `llama-server`/`ggml-rpc-server` as `lib*.so` executables - avoids JNI symbol clashes
  between llama.cpp and whisper.cpp (both embed ggml) and keeps every runtime in its own process,
  so a crash in inference never takes down the voice pipeline. Trinity reuses the approach and the
  build script, not the app (its UI and Italian-language code are not a fit).
* **Ava for the wake word.** Ava has a clean, small, tested microWakeWord implementation on LiteRT
  plus the native micro-frontend. Its ESPHome/Home Assistant satellite protocol is not used:
  Trinity's pipeline runs locally instead of streaming audio to Home Assistant.
* **PhoneBorg as a reference only.** Good routing and failover ideas, but its architecture depends on
  a host controller with adb, which must not be a requirement here.
* **Modular merge, not a fork.** Trinity is a new app that vendors the specific parts above with
  their notices, so each upstream can be updated independently (native commits are pinned in
  `native/UPSTREAM.lock`).

## Licence consequence

piper-phonemize links espeak-ng (GPL-3.0). Distributing it inside the APK makes the app as a whole
GPL-3.0; all other components (MIT, Apache-2.0) are compatible with that. Trinity is therefore
licensed **GPL-3.0-or-later**. Notices for every component: `THIRD_PARTY_NOTICES.md` and
`third_party_licenses/`.
