

## Emulator notes (5 Dec 2026)

- The x86_64 emulator runs the arm64 build through `libndk_translation`. Under that translation, sherpa-onnx/onnxruntime crashes with SIGSEGV (null pointer) while loading a Piper voice. A diagnostic build with native x86_64 libraries (`-PtrinityAbis=arm64-v8a,x86_64`) loads the same voice fine (`voice de_DE-kerstin-low loaded (lang=de, rate=16000)`). So this is an emulator limitation, not a Trinity bug. Since 0.1.2 a guard skips a voice that crashed the engine twice, so there is no crash loop.
- Found and fixed on the emulator: onboarding state was not persisted (0.1.0–0.1.1), see release notes 0.1.2.
- In-app updater: see docs/UPDATES.md › Tested.


## Interrupted local-model streams (6 Dec 2026)

`ChatClient` requires a positive SSE completion marker (`[DONE]` or a non-null,
non-empty `finish_reason`) for its own llama-server (`localLlama = true`). Empty
or partial EOF, malformed local data, and explicit error objects/events fail
instead of returning a successful `ChatResult`. It keeps reading after a finish
reason so trailing usage/timings are retained. External endpoints retain legacy
EOF/malformed-data tolerance, but explicit stream errors fail there too. No
inference mode, shared-compute setting, routing policy, or retry default changes.
This reader does not retry or replay text that was already emitted.

`ChatStreamTest` uses synthetic in-memory SSE fixtures: empty/partial EOF,
completion markers, trailing timings, malformed data, error events/objects,
external compatibility, and callback cancellation. These are unit regression
fixtures, not hardware evidence of shared-compute failover, socket interruption,
or cancellation of a blocked HTTP read. Run when the shared build slot is free:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests dev.trinity.intelligence.ChatStreamTest
```

On 6 Dec, all 131 release JVM tests passed (including 17 stream, seven recovery and nine memory-estimate regression cases). An independent source review found no blocking issue. A real multi-phone worker disconnect remains a separate
end-to-end check; do not infer it passed from these fixtures.


## Shared-model recovery policy (6 Dec 2026)

A previously accepted RPC process exiting under an unchanged launch plan now triggers a fitting installed local model before another RPC attempt. Same-plan split retries have a 30-second cooldown and do not replace a live fallback during an active request. Fake-clock/process tests cover process death, retry timing, missing fitting models, changed/stale policies and cleanup ordering. Custom-model admission tests cover installed-size estimates, unknown sizes and overflow. These simulations do not prove actual peer disconnect recovery, Wi-Fi behavior or seamless continuation of partial speech. This release does not enable combined compute or change existing compute settings.
