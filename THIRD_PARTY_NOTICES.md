# Third-party notices

Trinity is licensed under the GNU General Public License v3.0 or later (see `LICENSE`).
It contains or links the following third-party components. Full licence texts are in
`third_party_licenses/`.

| Component | Where in Trinity | Licence | Copyright |
|---|---|---|---|
| llama.cpp / ggml (`llama-server`, `ggml-rpc-server`) | `app/src/main/jniLibs/arm64-v8a/libllamaserver_*.so`, `librpcserver_*.so` (built from source, see `native/`) | MIT | The ggml authors |
| whisper.cpp / ggml (`whisper-server`) | `libwhisperserver_*.so` | MIT | The ggml authors |
| DistAI | build approach and adapted code in `native/build-android.sh`, `native/unbuffer.c`, `native/patches/llama.cpp/rpc-threadpool.patch`, `core/DeviceProbe.kt`, `core/NativeProcess.kt` | MIT | DistAI contributors |
| Ava | `microfeatures/` (vendored module), `voice/wakeword/MicroWakeWord.kt` (adapted), `assets/wakewords/*` | Apache-2.0 | The Ava authors |
| TensorFlow Lite Micro audio frontend, KISS FFT | `microfeatures/src/main/cpp/` (via Ava) | Apache-2.0 / BSD-3-Clause | The TensorFlow Authors; Mark Borgerding |
| microWakeWord models (alexa, hey_jarvis, hey_mycroft, okay_nabu, hey_luna, okay_computer, stop) | `app/src/main/assets/wakewords/` (via Ava; authors in each `.json`) | Apache-2.0 | Kevin Ahrendt and the listed model authors |
| openWakeWord feature models (`melspectrogram.tflite`, `embedding_model.tflite` from release v0.5.1; the embedding model is Google's `speech_embedding` from TF Hub) | `app/src/main/assets/name/` (name training) | Apache-2.0 | David Scripka; Google LLC |
| LiteRT (TensorFlow Lite) | Maven `com.google.ai.edge.litert:litert` | Apache-2.0 | Google LLC |
| sherpa-onnx (with onnxruntime) | `app/libs/sherpa-onnx-2.0.3.aar` | Apache-2.0 (onnxruntime: MIT) | Xiaomi Corporation and contributors; Microsoft |
| piper-phonemize (with espeak-ng) | Maven/JitPack `com.github.csukuangfj.piper-phonemize` | GPL-3.0 | Michael Hansen, Fangjun Kuang; espeak-ng authors |
| Ktor | Maven `io.ktor` | Apache-2.0 | JetBrains s.r.o. |
| ZXing, zxing-android-embedded | Maven | Apache-2.0 | ZXing authors, JourneyApps |
| Apache Commons Compress | Maven | Apache-2.0 | The Apache Software Foundation |
| AndroidX, Jetpack Compose, Kotlin, kotlinx | Maven | Apache-2.0 | Google LLC, JetBrains s.r.o. |

## Models downloaded at runtime (not part of the APK)

| Model | Licence |
|---|---|
| Qwen2.5 0.5B / 1.5B Instruct GGUF | Apache-2.0 |
| Qwen2.5 3B Instruct GGUF | Qwen Research License |
| [Qwen3.5 2B](https://huggingface.co/Qwen/Qwen3.5-2B) / [Unsloth Q4_K_M conversion](https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/tree/f6d5376be1edb4d416d56da11e5397a961aca8ae) | Apache-2.0 |
| Whisper base / small (ggml) | MIT (OpenAI) |
| Piper voices kerstin, ramona, thorsten, amy, lessac, ryan | see `MODEL_CARD` in each voice archive (rhasspy/piper-voices) |

Every download is verified against a pinned SHA-256 before use.
