

## Emulator notes (5 Dec 2026)

- The x86_64 emulator runs the arm64 build through `libndk_translation`. Under that translation, sherpa-onnx/onnxruntime crashes with SIGSEGV (null pointer) while loading a Piper voice. A diagnostic build with native x86_64 libraries (`-PtrinityAbis=arm64-v8a,x86_64`) loads the same voice fine (`voice de_DE-kerstin-low loaded (lang=de, rate=16000)`). So this is an emulator limitation, not a Trinity bug. Since 0.1.2 a guard skips a voice that crashed the engine twice, so there is no crash loop.
- Found and fixed on the emulator: onboarding state was not persisted (0.1.0–0.1.1), see release notes 0.1.2.
- In-app updater: see docs/UPDATES.md › Tested.

