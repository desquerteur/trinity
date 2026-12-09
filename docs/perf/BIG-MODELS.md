# Trinity: larger models on 4 GB-class phones

6 December 2026 · Windows CPU measurements, phone triage and next tests. **All new measurements are on lexivers. Neither USB phone nor the Fold4 was used.** The performance target is generated tokens per second, not prompt processing or time to first speech.

## Hardware and method

- **Galaxy A05s SM-A057G:** Snapdragon 680, 4× Cortex-A73-class big cores at up to 2.4 GHz plus 4× A53-class cores; not Helio G85. Samsung's [device specifications](https://www.samsung.com/es/business/smartphones/galaxy-a/galaxy-a05s-black-128gb-sm-a057gzkveub/) list 2.4 and 5 GHz Wi-Fi; Samsung's [business report](https://images.samsung.com/is/content/samsung/assets/global/ir/docs/2023_4Q_Interim_Report.pdf#page=381) identifies SDM680. Brief: ~3.6 GB OS-visible, ~1.5–1.8 GB available for inference.
- **Galaxy A51:** [Exynos 9611](https://www.samsung.com/us/samsungbusiness/pdfs/product-portfolio/2020_Mobile_Connected_Portfolio_Final_4-21-20.pdf), class 4× A73 at 2.3 GHz + 4× A53, ~3.6 GB OS-visible, ~1.3–1.7 GB available. Free RAM must cover KV, working buffers, transcription, TTS, and LMKD pressure. RPC allocations cannot be reclaimed like mapped weights.
- **Galaxy Z Fold4:** [Snapdragon 8+ Gen 1, 12 GB](https://image-us.samsung.com/SamsungUS/samsungbusiness/pdf/spec-sheets/Galaxy-Z-Fold4-Spec-Sheet-US-Cellular.pdf#page=5). Actual available memory, clock and accelerated backend unmeasured; use only after owner approval.
- **lexivers:** Core i7-1185G7, 4 physical cores/8 logical threads, Win x64, CPU Ice Lake backend, Clang 22.1.8; [official Windows CPU x64 ZIP b12977](https://github.com/ggml-org/llama.cpp/releases/download/b12977/llama-b12977-bin-win-cpu-x64.zip), 1.1.1-dev commit 1579b0254; selected by [v1.1.1 nightly pointer](https://github.com/ggml-org/llama.cpp/releases/tag/v1.1.1). llama.cpp MIT. Trinity Android pins 0a069810e605f3d5486bfea489164dba46647614 with a local RPC thread-pool patch, CPU builds armv8-a/armv8.2-a+dotprod/armv8.6-a+i8mm. Four threads match the **count**, not cache, memory bandwidth, ARM ISA, or power limit. Other processes were active on lexivers; one sample reported 100% CPU load and 1198 MHz. Do not rank close races on this PC.
- Bench: CPU-only, normal priority, default warmup, `llama-bench -m MODEL -t 4 -ngl 0 -fa on -b 512 -ub 256 -p 256 -n 64 -r 3 -o json`. Short follow-up uses `-p 128 -n 32 -r 2` and is a separate series. pp and tg are independent synthetic tests. Model file bytes exclude KV, scratch, and optional vision projectors.
- Server: loopback, one slot, context 2048, same CPU/FA/batches as bench, batch threads 4; greedy temperature 0, seed 123, thinking disabled, request `cache_prompt:false`. Phone-match workload is Trinity's exact 40-token mountains-in-Austria request and `-fa auto`, but Android build/CPU/watts differ. For speculative tests, one discarded warmup request then three common prompts, identical 96-token cap. Quality: one greedy pass, cap 64; smoke test, not a German benchmark.
- Raw evidence: `../trinity-bigmodel-bench/results` contains JSON and server logs. `bench.py` / `follow.py` reproduce the workload. `catalog*.csv` hold file sizes, source repo revisions and licences as reported by HF.

> **Trinity integration:** The CLI examples use a lab worker port (50052); the built-in Trinity worker uses port 47810. Do not copy the example endpoint into the app. 0.3.30 remains on single compute until combined startup is reliable; do not enable RPC on an untrusted network.

## What changes on a phone

- Prefer size and German capability together. Q4_K_M is a starting point; IQ4_XS reduces disk size but can be slower on kernels/CPUs with poorer IQ support. Q3_K_M and especially Q2_K are fit probes, not quality upgrades. Trinity's official Qwen2.5 1.5B file is 1.117 GB and 3B file is 2.105 GB, versus the 0.986 GB and 1.930 GB Bartowski comparison files. Never calculate a split from the quant label alone.
- [Online repacking](https://github.com/ggml-org/llama.cpp/pull/10446): download normal Q4_0, not legacy pre-permuted Q4_0_4_4/4_8 variants. Repacked layout and speedup depend on runtime CPU/build. A73-class lacks newer dotprod/i8mm; plain v8 vs v82/v86 is not interchangeable. Inspect repacked buffer logs and peak RSS/PSS; [upstream ARM report](https://github.com/ggml-org/llama.cpp/issues/19578) describes file-backed mmap plus repack-copy pressure. If launch dies, compare `--no-repack`, with the same model and context.
- Sending half the layers to A51 is serial decode across stages, not twice the speed. Fewer hops and fewer remote devices first. RPC makes more memory addressable, not pooled RSS. `-ngl N` is a layer count; `-ngl 99` can move output as well, but embeddings/metadata can remain on the host. Keep `--split-mode layer` (do not use row/tensor across slow Wi-Fi). Verify actual local/remote allocations in logs.
- [Upstream RPC documentation](https://github.com/ggml-org/llama.cpp/blob/master/tools/rpc/README.md) calls the backend proof-of-concept and insecure. Keep RPC on isolated trusted transport only. Optional worker cache speeds repeat startup, not per-token decode, and consumes device storage. [Reported measurements](https://github.com/ggml-org/llama.cpp/issues/22850) show high throughput doesn't prevent per-token slowdown. No controlled 2.4-versus-5 GHz multiplier for these CPUs was found: measure RTT/loss and token timing rather than infer it from advertised Mbps.
- Quantized KV: `-fa on -ctk q8_0 -ctv q8_0`; compare to f16 with FA unchanged. Standard q8_0 stores 34 bytes per 32 values vs 64 for f16: about **47% less KV payload**, not 47% less inference RSS. Example, Qwen2.5 1.5B at 2048 tokens (28 layers, 2 KV heads × 128): ~56 MiB f16 versus ~29.75 MiB q8, before other buffers; 3B (36 layers) ~72 versus ~38.25 MiB. Check phone support for quantized V with FA (Trinity currently only forces FA on non-v8 standalone). First memory lever: context 1024–2048, one slot, batch 128–256, no draft.
- Draft flags supported at both checked revisions: `-md DRAFT.gguf --spec-type draft-simple --spec-draft-n-max 5 --spec-draft-n-min 1 -td 4 -tbd 4 -ngld 0`. The original `--draft-max/min` are removed. A Qwen2.5 0.5B draft adds ~0.49 GB weights and another context. Confirm memory, acceptance, prefill and wall time before enabling on either 3.6 GB or RPC.
## Decision and ranked phone shortlist

**Do not turn two-phone RPC on by default.** Try Qwen3.5 2B locally on the A05s first. Use an A51 worker to fit a 3B model, not to speed up one that already fits. For a Fold4, prefer serving on the Fold4 and proxying whole requests, rather than doing inference partly on the A05s. The table gives test candidates, not verified threshold passes.

| Setup / sustained target | First test (download) | Start with | Decode estimate |
|---|---|---|---|
| A05s only ≥5 | [Qwen3.5 2B Q4_K_M](https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf), 1.281 GB | local profile below | ~5–9 tok/s if resident; fallback official Qwen2.5 1.5B Q4_K_M, ~6–10 estimated |
| A05s only ≥2 | Same **Qwen3.5 2B Q4_K_M**, strongest practical fit tested/triaged; try [Qwen2.5 3B Q2_K](https://huggingface.co/bartowski/Qwen2.5-3B-Instruct-GGUF/resolve/main/Qwen2.5-3B-Instruct-Q2_K.gguf) only as a memory and quality experiment, not as the release model | same local profile, 1024 context initially | ~5–9 tok/s 2B; 3B's speed, fit and Q2 German quality are unverified |
| A05s + A51 ≥5 | [Qwen2.5 0.5B Q4_K_M](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf) is the only known pass split; [Qwen2.5 1.5B Q4_K_M](https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_K_M.gguf) is the borderline size-up | RPC profile, `-ngl 12` for 0.5B / `-ngl 14` for 1.5B | 0.5B **10.6 measured** (19.2 alone); 1.5B ~5.0 central, ~4–6 band |
| A05s + A51 ≥2 | [SmolLM3 3B Q4_K_M](https://huggingface.co/ggml-org/SmolLM3-3B-GGUF/resolve/main/SmolLM3-Q4_K_M.gguf), 1.915 GB, permissive German candidate; use [official Qwen2.5 3B Q4_K_M](https://huggingface.co/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf) as the reproduction control only | RPC profile, `-ngl 18` for either (SmolLM3 has 36 layers) | ~2.4 central, ~1.8–2.9 band; Qwen control **~2.2 measured** but startup sometimes aborted |
| A05s + Fold4 ≥5 (only if approved) | [Qwen3.5 4B Q4_K_M](https://huggingface.co/ggml-org/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_K_M.gguf), 3.032 GB; [Qwen3 4B Q4_K_M](https://huggingface.co/Qwen/Qwen3-4B-GGUF/resolve/main/Qwen3-4B-Q4_K_M.gguf) fallback if hybrid RPC state is unsupported | Fold local, or all layers offloaded `--rpc FOLD:50052 -ngl 99` | planning only: ~4–8 tok/s on Fold host; ~2–7 over RPC; **no verified ≥5 split** |
| A05s + Fold4 ≥2 (only if approved) | [LFM2.5 8B-A1B Q4_K_M](https://huggingface.co/LiquidAI/LFM2.5-8B-A1B-GGUF/resolve/main/LFM2.5-8B-A1B-Q4_K_M.gguf), 5.156 GB, 1.5B active and German; Apache-2.0 dense fallback [Qwen2.5 7B Q4_K_M](https://huggingface.co/bartowski/Qwen2.5-7B-Instruct-GGUF/resolve/main/Qwen2.5-7B-Instruct-Q4_K_M.gguf) | Fold local first, then all layers offloaded `--rpc FOLD:50052 -ngl 99` if hybrid passes; for dense fallback use same | LFM no calibrated number; provisional planning 3–10 tok/s if no faulting, possibly below 2 over RPC. Dense 7B ~2–6 local, ~1.5–5 RPC. |

**Estimators, not confidence intervals.** A05s standalone planning envelope for similar dense quants: `19.2 × 0.4914 / W` tok/s, where W is file GB, then vary roughly ±25% for model and software (and exclude models that cannot fit). It assumes bandwidth-limited decode; large embedding tables, hybrid mixers, mmap paging and ARM kernels can invalidate it. Split first-order dense estimate `10.6 × (0.4914 / W)^1.08` is anchored to the brief's both-phone measurements 10.6 at 0.4914 GB and ~2.2 at 2.1049 GB, assuming those are the exact catalog artifacts. Range uses ±25% engineering sensitivity; it measures no variance or reliability. Different context, layer proportions, quant, or Wi-Fi changes the curve. A 2.497 GB Qwen3 4B Q4_K_M predicts only ~1.8 tok/s split; it is not the 2 tok/s choice. Fold planning bands assume about 1.5–3× the A05s's effective dense bandwidth and RPC retains 55–85% of host performance; neither assumption has a Fold calibration. LFM MoE band is only an order-of-magnitude planning placeholder (active parameters plus hybrid state, no dense WB extrapolation). Test real headroom before download/launch; ≥5 priority is round-trip spoken usefulness, not nominal size.

Example flags, text only (keep Android bind localhost, substitute actual model path; defaults keep KV f16/mmap):

    # Starting profile for a single small phone. Use -c 2048 only after headroom check.
    llama-server -m MODEL.gguf --host 127.0.0.1 -t 4 -tb 4 -c 1024 -b 256 -ub 128 -np 1 -ngl 0 --fit off -fa auto --reasoning off --no-webui --jinja

    # Start worker inside the isolated Trinity transport, not public Wi-Fi.
    ggml-rpc-server -H WORKER_PRIVATE_IP -p 50052 -t 4

    # A05s coordinator, add the row's remote layer count. If necessary compare --no-repack.
    llama-server -m MODEL.gguf --host 127.0.0.1 -t 4 -tb 4 -c 1024 -b 256 -ub 128 -np 1 --rpc WORKER_PRIVATE_IP:50052 -ngl N --split-mode layer --fit off -fa auto --reasoning off --no-webui --jinja

    # Fold local (first run). Use the same coordinator template with -ngl 99 and FOLD for RPC comparison.
    llama-server -m MODEL.gguf --host 127.0.0.1 -t 4 -tb 4 -c 2048 -b 512 -ub 256 -np 1 -ngl 0 --fit off -fa auto --reasoning off --no-webui --jinja

Optional changed settings must be isolated A/B tests: `-fa on -ctk q8_0 -ctv q8_0` for KV, `--no-repack` for startup pressure, `--no-mmproj` if using the server's HF loader. Model sizes and pinned download revisions for the measured artifacts are in the raw catalog CSVs. The mutable direct URLs above are human-friendly pointers; pin resolved revisions and hashes before adding to Trinity.
## Reading the numbers

- **One usable calibration point, not a transfer law:** from the supplied A05s measurement, 19.2 tok/s ÷ 3.91 tok/s (median of 3.91/3.72/9.51, same official 0.5B Q4_K_M, same 40-token server prompt) = **4.9× A05s/PC for that run**. A later repeat gave 2.70 and 6.70 tok/s; the five-run median remains 3.91, and individual ratios span ~2.0–7.1×. Against the 7.34 tok/s synthetic tg64 it is 2.62×, but that mixes workloads. A faster phone here is plausible given shared PC load, not a claim about x86/ARM in general.
- A v0.3.30 web status snapshot reported 5.6 tok/s on A05s and 5.1 tok/s on A51 for the official 1.5B in single mode. Those were last-answer counters without a controlled matching prompt, so they do not supply a second *matched* solo calibration point. The brief's 3B data is a split measurement, not solo, and the Bartowski 3B file is smaller than the official phone artifact. The exact official 1.5B desktop file measured 3.68 and 5.60 tok/s (matched prompt). The comparison 3B file measured 4.12 and 2.47. Neither provides an independent solo transfer factor. I have **not** multiplied every model's PC number by 4.9: uncertainty swamps that extrapolation; use the phone-anchored scenario envelopes in the shortlist.
- **Quant quality:** no tiny quant is reliable enough for executing a timer from free text. Qwen3.5 2B Q4_K_M was fluent for the polite rewrite, but missed seconds and both logic/duration checks and wrote bad Perfekt. Qwen3 4B Q4_K_M got the duration and clean JSON right but still missed the family question and grammar. SmolLM3 gave 450, a valid polite sentence, correct JSON values inside a Markdown code fence, and a grammatical Perfekt sentence; it missed the family question. It is the strongest 3B German trial here, but still needs output validation. Neither tested Granite MoE gave the requested command JSON. Use app-side deterministic duration parsing/validated structured output for side effects, and require a German regression pass before switching Trinity's default. Do not rank lower-bit quants by throughput alone.
- **Draft:** 1.5B fell from 4.73 to 2.00 pooled tok/s (0.42×), with 75/318 draft tokens accepted and ~2× wall time. The 3B draft attempt started but timed out on a request; it cannot establish a speedup. PC load was uncontrolled; this is evidence against enabling these settings by default, not a claim that speculation never works. Verify output and real speed at matched thermal/load conditions.
- **KV:** f16 and q8 depth tests are separate from prompt-free decode. The 0.5B bench found similar decode but lower prefill in its q8 pass; alternating 1.5B short server trials gave 5.45/20.15 f16 vs 3.28/4.89 q8 under variable CPU pressure. Do not convert these into a universal quantized-KV speed multiplier; enable it only for headroom with a measured quality/latency check.
- `default` uses pp256/tg64 ×3; `short` requests had duplicate list flags so b12977 ran **both** pp256 and pp128, and tg64 and tg32 (×2). Values are labelled per token count. `quick` uses only pp64/tg16 ×2. Earlier KV bench used depth 1536 (0.5B) or 1024 (1.5B); `kv-quick` uses depth 512. The 1.5B Q8 long bench exceeded its timeout. Speculation service cap for completed pairs was **48 tokens per request**.

- **Incomplete measurements:** work stopped when the owner reported interference on lexivers. There is no complete controlled pp/tg sweep, 7B draft pair, or LFM2.5/OLMoE synthetic result. The candidate table is file/architecture research where no PC result is listed. No unmeasured threshold is labelled passed. All timings and partial cases already captured are preserved; no benchmarks or transfers are still running.

## Desktop results

GB is decimal. Each cell gives sample means ± sample SD; raw repeats in the JSON files. Missing cells mean not measured, not zero. Short and long series use different token counts; compare within each series.

| Model / file | GB | Series | pp tok/s | tg tok/s |
|---|---:|---|---:|---:|
| granite-3.1-1b-a400m-instruct-Q4_K_M | 0.822 | short | 256: 70.93 ± 28.09; 128: 75.94 ± 3.93 | 64: 15.55 ± 3.62; 32: 16.33 ± 6.68 |
| qwen2.5-0.5b-instruct-q4_k_m | 0.491 | default | 256: 65.40 ± 1.88 | 64: 7.34 ± 1.42 |
| qwen2.5-0.5b-instruct-q4_k_m | 0.491 | kv-f16 | 256: 60.51 ± 3.91 | 64: 9.73 ± 0.38 |
| qwen2.5-0.5b-instruct-q4_k_m | 0.491 | kv-q8 | 256: 24.67 ± 1.30 | 64: 9.67 ± 0.64 |
| qwen2.5-0.5b-instruct-q4_k_m | 0.491 | short | 256: 78.84 ± 3.92; 128: 74.36 ± 0.46 | 64: 10.59 ± 1.99; 32: 10.22 ± 5.49 |
| Qwen2.5-1.5B-I-Q2_K | 0.676 | default | 256: 31.40 ± 3.36 | 64: 6.82 ± 1.12 |
| Qwen2.5-1.5B-I-Q2_K | 0.676 | short | 256: 41.98 ± 8.77; 128: 49.69 ± 2.40 | 64: 8.61 ± 4.14; 32: 18.58 ± 2.45 |
| Qwen2.5-1.5B-I-Q3_K_M | 0.824 | default | 256: 51.89 ± 1.62 | 64: 4.29 ± 1.50 |
| Qwen2.5-1.5B-I-Q4_K_M | 0.986 | kv-f16 | 256: 50.49 ± 34.94; 128: 23.74 ± 9.24 | 64: 3.33 ± 1.24; 32: 4.23 ± 1.50 |

### Server calibration and KV

| Model / profile | Gen tok/s per request | KV allocation from server |
|---|---|---|
| qwen2.5-0.5b-instruct-q4_k_m / kv-f16 | 6.59 | not logged |
| qwen2.5-0.5b-instruct-q4_k_m / kv-q8_0 | 15.20 | not logged |
| qwen2.5-0.5b-instruct-q4_k_m / match-phone | 3.91/3.72/9.51 | — |
| qwen2.5-0.5b-instruct-q4_k_m / recal | 2.70/6.70 | — |
| qwen2.5-1.5b-instruct-q4_k_m / exact-phone | 3.68/5.60 | — |
| Qwen2.5-1.5B-Instruct-Q4_K_M / kv-f16-A | 5.45 | not logged |
| Qwen2.5-1.5B-Instruct-Q4_K_M / kv-f16-B | 20.15 | not logged |
| Qwen2.5-1.5B-Instruct-Q4_K_M / kv-q8_0-A | 3.28 | not logged |
| Qwen2.5-1.5B-Instruct-Q4_K_M / kv-q8_0-B | 4.89 | not logged |
| Qwen2.5-3B-Instruct-Q4_K_M / comparison | 4.12/2.47 | — |

### Speculative decoding

Greedy German bicycle care, German energy saving, and English Austria prompts. Speed is total emitted tokens / total generation time; wall time includes API/prefill. Do not mix with synthetic tg above.

| Target / profile | Decode tok/s by prompt | Pooled decode tok/s | Total wall s | Accepted / drafted |
|---|---|---:|---:|---|
| Qwen2.5-1.5B-Instruct-Q4_K_M / spec-draft | 1.49/1.52/4.88 | 2.00 | 79.18 | 75/318 (24%) |
| Qwen2.5-1.5B-Instruct-Q4_K_M / spec-plain | 2.90/7.03/6.23 | 4.73 | 39.37 | — |
| Qwen2.5-3B-Instruct-Q4_K_M / spec-draft | TimeoutError('timed out') | — | — | — |
| Qwen2.5-3B-Instruct-Q4_K_M / spec-plain | 2.89/0.79/1.65 | 1.40 | 108.46 | — |

### Five German smoke questions

Expected: **450 only**; **0 only** (Anna is the sister); a single polite sentence requesting the file by Friday; exactly JSON with raum=Küche and sekunden=720; one grammatical Perfekt sentence with gestern/ich/einkaufen. Strict format matters for this smoke check; prose answers are still useful for diagnosing whether an error was only formatting. Short extracts below; full outputs and per-request timing are in JSON.

| File | Seconds | Sisters | Polite rewrite | JSON | Perfekt | Pooled gen tok/s |
|---|---|---|---|---|---|---:|
| gemma-3-1b-it-Q4_K_M | 129 | Eine | Sehr geehrte/r [Name], ich wäre Ihnen dankbar, wenn Sie mir die Datei bis Freitag zukommen lassen könnte. Mit … | ```json { "raum": "12", "sekunden": "12" } ``` | Ich habe gestern Abend **einkaufen gegangen**. (Ich bin gestern Abend **einkaufen gegangen**.) | 1.31 |
| granite-3.1-1b-a400m-instruct-Q4_K_M | 7 Minuten und 30 Sekunden sind 45 Minuten. | Ich kann keine Zahlen antworten, da ich nicht in der Lage bin, Informationen zu sammeln oder zu verarbeiten. I… | Ich schicke die Datei bis Freitag. | { "space": "Küche", "time": "zwölf Minuten" } | Ich habe gestern "einkaufen" gemacht. | 3.22 |
| granite-3.1-3b-a800m-instruct-IQ4_XS | 7 Minuten und 30 Sekunden betragen 450 Sekunden. | 1 | Sehr geehrte/r [Name], ich würde mich freuen, wenn du/Sie mir die Datei bis Freitag zur Verfügung stellen könn… | { "room": "Küche", "duration": "12 Minuten" } | Gestern habe ich einkaufen gemacht. | 1.82 |
| Qwen2.5-1.5B-I-IQ4_XS | 420 | 4 | "Bitte schicke mir die Datei bis Freitag." | ```json { "raum": "Küche", "sekunden": 12 } ``` | Ich habe gestern einkaufen gehen müssen. | 4.55 |
| Qwen2.5-1.5B-I-Q2_K | 7 Minuten und 30 Sekunden sind 420 Sekunden. | 0 | Schicke mir die Datei bis Freitag. | ```json { "raum": "Stell in der Küche", "sekunden": "zwölf" } ``` | Ich habe gestern einkaufen. | 14.20 |
| Qwen2.5-1.5B-I-Q3_K_M | 420 Sekunden | 3 | "Bitte schicke mir die Datei bis Freitag, um meine Bitte zu erfüllen." | ```json { "raum": "Küche", "sekunden": 12 } ``` | Ich habe gestern einkaufen. | 6.07 |
| Qwen2.5-1.5B-I-Q4_0 | 430 | Anna hat zwei Schwestern. | "Bitte schicke mir die Datei bis Freitag." | ```json { "raum": "Küche", "sekunden": 60 } ``` | Ich habe gestern einkaufen gehen müssen. | 8.22 |
| Qwen2.5-3B-I-IQ4_XS | 4500 | 1 | Bitte schicke mir die Datei bis Freitag. | {"raum": "Küche", "sekunden": 12 * 60} | Gestern habe ich gestern einkaufen gehen. | 2.80 |
| Qwen3-4B-Q4_K_M | 450 | **1** Anna hat eine Schwester. Jeder Bruder hat **eine Schwester**, und da Anna zwei Brüder hat, bedeutet das,… | Bitte sende mir die Datei bis Freitag. | { "raum": "Küche", "sekunden": 720 } | Gestern sind ich einkaufen gegangen. | 2.80 |
| Qwen3.5-2B-Q4_K_M | 420 | 1 | Bitte senden Sie mir die Datei bis Freitag. | { "raum": "Küche", "sekunden": 120 } | Gestern habe ich einkaufen gehen. | 3.55 |
| SmolLM3-Q4_K_M | 450 | Anna hat 1 Schwester. | Ich bitte dich höflich, die Datei bis Freitag zu senden. | ```json { "raum": "Küche", "sekunden": 720 } ``` | Ich habe gestern einkaufen gehen müssen. | 4.00 |
## Candidate sources and licensing

Model licences follow **upstream weights** and must be checked independently of llama.cpp's MIT; conversion does not relicense a model. Prefer Apache 2.0/MIT for distribution.

| Candidate | Total / active parameters | Useful GGUF sizes (decimal GB) and upstream terms |
|---|---:|---|
| Qwen2.5 0.5B / 1.5B / 3B / 7B Instruct | dense | [0.5B](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF) 0.491; [1.5B](https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct) Apache-2.0, comparison 0.986 Q4_K_M; [3B](https://huggingface.co/Qwen/Qwen2.5-3B-Instruct) Qwen Research licence, 1.930 Q4_K_M; [7B](https://huggingface.co/Qwen/Qwen2.5-7B-Instruct) Apache-2.0, 4.683 Q4_K_M. |
| Qwen3 1.7B / 4B | dense | [1.7B](https://huggingface.co/Qwen/Qwen3-1.7B) Apache-2.0, 1.282 Q4_K_M or 1.176 IQ4_XS; [4B](https://huggingface.co/Qwen/Qwen3-4B-GGUF) Apache-2.0, 2.497 Q4_K_M. Use `--reasoning off` for spoken answers. |
| Qwen3.5 2B / 4B | dense hybrid | [2B](https://huggingface.co/Qwen/Qwen3.5-2B) Apache-2.0, 1.281 Q4_K_M or 1.173 IQ4_XS (Unsloth); [4B](https://huggingface.co/ggml-org/Qwen3.5-4B-GGUF) Apache-2.0, 3.032 Q4_K_M (text weights only). Check hybrid state/RPC functionality. |
| Gemma 3 1B / 4B | dense | [1B](https://huggingface.co/ggml-org/gemma-3-1b-it-GGUF) 0.806 Q4_K_M; [4B](https://huggingface.co/bartowski/google_gemma-3-4b-it-GGUF) 2.490 Q4_K_M or 2.263 IQ4_XS. [Gemma terms](https://gemma.ai/resources/terms/) include prohibited-use and redistribution obligations; not Apache. |
| Gemma 3n E2B / E4B | ~5B / ~8B total, effective 2B / 4B | [Google architecture documentation](https://gemma.ai/models/gemma-3n/): MatFormer/PLE, not MoE. [E2B](https://huggingface.co/bartowski/google_gemma-3n-E2B-it-GGUF) 2.788 Q4_K_M, 1.888 Q2_K; [E4B](https://huggingface.co/bartowski/google_gemma-3n-E4B-it-GGUF) 4.237 Q4_K_M, 2.757 Q2_K. File sizes matter more than effective parameters. Gemma terms apply. |
| Gemma 4 E2B / E4B | effective 2B / 4B | Newer Apache-2.0 alternatives: [E2B](https://huggingface.co/ggml-org/gemma-4-E2B-it-GGUF) 2.841 Q4_0 and [E4B](https://huggingface.co/ggml-org/gemma-4-E4B-it-GGUF) 4.591 Q4_0, not including mmproj/MTP. |
| Llama 3.2 3B / Phi-4-mini | dense 3B / 3.8B | [Llama](https://huggingface.co/meta-llama/Llama-3.2-3B-Instruct) 2.019 Q4_K_M, 1.829 IQ4_XS; German supported; Llama 3.2 community terms. [Phi](https://huggingface.co/microsoft/Phi-4-mini-instruct) 2.492 Q4_K_M, 2.224 IQ4_XS; MIT, German supported. |
| SmolLM3 3B | dense | [German-supported, Apache-2.0](https://huggingface.co/HuggingFaceTB/SmolLM3-3B), [1.915 GB Q4_K_M](https://huggingface.co/ggml-org/SmolLM3-3B-GGUF). Confirm no-think template with patched Android build. |
| Granite 3.1 MoE 1B / 3B | ~1.3B / 0.4B; ~3.3B / 0.8B | Apache-2.0 [1B](https://huggingface.co/ibm-granite/granite-3.1-1b-a400m-instruct) 0.822 Q4_K_M; Apache-2.0 [3B](https://huggingface.co/ibm-granite/granite-3.1-3b-a800m-instruct) 2.017 Q4_K_M / 1.783 IQ4_XS / 1.611 Q3_K_M / 1.241 Q2_K. Active weights reduce compute, not weight residency. |
| Granite 4.0 H Tiny | ~7B / ~1B | [Apache-2.0 hybrid MoE](https://huggingface.co/ibm-granite/granite-4.0-h-tiny), [GGUF](https://huggingface.co/bartowski/ibm-granite_granite-4.0-h-tiny-GGUF) 4.297 Q4_K_M / 3.285 Q3_K_M / 2.585 Q2_K. Only Q2 opens a plausible fit experiment on the two small phones; Mamba state adds constraints. |
| OLMoE 1B-7B Instruct | 6.9B / ~1B | [Apache-2.0, English-first](https://huggingface.co/allenai/OLMoE-1B-7B-0924-Instruct), [GGUF](https://huggingface.co/bartowski/OLMoE-1B-7B-0924-Instruct-GGUF) 4.214 Q4_K_M / 3.344 Q3_K_M / 2.563 Q2_K. German quality risk; split fit marginal except at Q2. |
| LiquidAI LFM2 / LFM2.5 8B-A1B | 8.3B / 1.5B | [LFM2](https://huggingface.co/LiquidAI/LFM2-8B-A1B-GGUF) 5.045 Q4_K_M / 4.734 Q4_0; [LFM2.5](https://huggingface.co/LiquidAI/LFM2.5-8B-A1B) supports German, [GGUF](https://huggingface.co/LiquidAI/LFM2.5-8B-A1B-GGUF) 5.156 Q4_K_M / 4.845 Q4_0. Fold-class only at these quants; [custom LFM1.0 terms](https://huggingface.co/LiquidAI/LFM2.5-8B-A1B/blob/main/LICENSE). [LFM2.5 1.2B Instruct](https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF) is a 0.731 GB Q4_K_M fallback, not MoE. |
| Qwen3 30B-A3B | ~30B / ~3B | [Apache-2.0](https://huggingface.co/Qwen/Qwen3-30B-A3B-GGUF); Q4_K_M 18.557 GB, out even with a Fold4. No smaller original Qwen3 MoE in its published 0.6B–32B dense/30B–235B MoE family; newer Qwen hybrid 2B/4B are dense. |

## Physical validation gates

1. On A05s with normal services running, get 3 cold starts and 3 warmed 40-token and 128-token runs per profile. Record exact GGUF hash/version, FA/repack flags, free RAM, PSS/RSS at load and peak, 1/5/10-minute sustained decode, TTFT and lmkd/temperature. Repeat on A51 alone.
2. Repeat same suite with fixed A51 worker and known per-device budgets, try 40/50/60% remote layers, and compare 2.4 to 5 GHz without changing thermals. Record cold and cached load, allocation failures, and median/worst decode. A 2.2 tok/s run with intermittent startup abort is not a release gate pass.
3. Recapture official 0.5/1.5/3B and evaluate realistic long German prompts and structured commands. Compare Q4_0 online repack on/off and KV f16/Q8 at the same context. Record phone transfer factors per quant/model; do not infer them from PC ISA.
4. Only when approved, run Fold4 locally; then A05s coordinator with Fold4 as the only RPC endpoint (all or nearly all layers), then a third phone only if two devices fail to fit. Select >=5 and >=2 by sustained generation, successful starts and quality, not disk capacity alone.

### A51 model lifecycle check · Trinity 0.3.33

This release changes model startup, not llama.cpp flags. Local Qwen2.5 1.5B Q4_K_M
on the A51, single compute, 27.5 °C at each sample. Three direct llama-server
requests per build through a temporary USB forward: neutral Austria prompt,
40 generated tokens, temperature 0, prompt cache disabled. No STT, TTS, or
conversation state in these throughput runs.

| Build | Decode (tok/s) | Median | Median request wall time |
| --- | --- | ---: | ---: |
| 0.3.32 | 7.47 / 7.04 / 6.88 | 7.04 | 9.05 s |
| 0.3.33 | 6.90 / 6.51 / 6.77 | 6.77 | 9.40 s |

This small sample shows no speed gain; the roughly 4% lower median is not
enough to establish a regression. The 1.5B clears 5 tok/s on this workload.
It is the largest model verified above 5 tok/s on the A51 in this check,
not a measured upper bound for the phone.

A switch from a starting 1.5B to 0.5B rejected the obsolete load and logged
its stop before launching 0.5B; the replacement was ready in 2.09 s from
native launch. A synthetic request queued before 1.5B became ready completed
with one native launch and first PCM at 39.63 s. The selected system model
and single compute were restored. Simulated USB unplug with portable mode
enabled removed coordinator/API roles while retaining local inference on the
fully charged A51; normal charging and roles returned after resetting the
simulation. No matching Trinity crash entry was observed after install.

Raw local results: build/a51-lifecycle-baseline-0.3.32.json,
build/a51-lifecycle-baseline-0.3.33.json, build/model-smoke-0.3.33.json.
The A05s was unavailable; split startup, actual battery operation and the
largest viable model above 2 tok/s remain unverified in this release.

### A51 KV cache spot check · Trinity 0.3.34

Same local Qwen2.5 1.5B Q4_K_M, 4,096 context, four threads, one slot,
Flash Attention on, 388-token cold prompt and 64 generated tokens,
28.2 °C. Only cache types differed. Native process memory from Android
before the first request (PSS, not total system RAM or allocated KV bytes):

| Profile | Native process PSS | Cold prefill | Cold decode | Warm decode median |
| --- | ---: | ---: | ---: | ---: |
| F16 K + V | 1,220.6 MiB | 38.23 s | 6.09 tok/s | 6.06 tok/s (3 runs) |
| Q8_0 K + V | 1,170.9 MiB | 40.44 s | 5.83 tok/s | Not run |

Q8 lowered the measured native process PSS by 49.7 MiB at that point. A live
wake occurred during the Q8 test window, so the script stopped before warm
repeats and the single Q8 speed value is a spot check, not a clean speed
comparison. Native KV allocation messages were not captured; do not infer
exact buffer sizes from PSS. Default was restored and confirmed ready.
No switch was made to the system model or to combined compute.

Raw local results: build/a51-kv-v0.3.34.json. Repeat Q8 and F16 under a quiet
test window before choosing either as a default. The dashboard opt-in only
affects explicit single-phone compute. A05s remains untested.

Next artifact: [Unsloth Qwen3.5-2B Q4_K_M](https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/blob/f6d5376be1edb4d416d56da11e5397a961aca8ae/Qwen3.5-2B-Q4_K_M.gguf),
1,280,835,840 bytes; expected SHA-256
aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223.
The [original weights](https://huggingface.co/Qwen/Qwen3.5-2B/blob/main/LICENSE)
and the conversion repo are Apache-2.0. The local benchmark copy matches
the published SHA-256. The pinned native source supports
the qwen35 architecture. The A51 spot check is below; A05s remains untested.

### A51 1.5B vs 2B spot check · Trinity 0.3.36

Single compute, default KV profile, 4,096 context, four threads, one slot;
battery temperature was 29.3 °C at each sample. Three direct llama-server
requests per model over a temporary USB forward: the same neutral Austria
prompt, 40 generated tokens, temperature 0, seed 123, request prompt caching
disabled. No speech recognition, speech synthesis, or conversation history.

| Model (both Q4_K_M) | Decode (tok/s) | Median decode | Median prefill | Median request wall time | Process PSS after 3 requests |
| --- | --- | ---: | ---: | ---: | ---: |
| Qwen2.5 1.5B Instruct | 7.06 / 6.70 / 6.56 | 6.70 tok/s | 3.57 s | 9.53 s | 1,154.5 MiB |
| Qwen3.5 2B | 4.92 / 4.83 / 4.86 | 4.86 tok/s | 2.40 s | 10.50 s | 1,420.4 MiB |

The 2B became ready 8.95 s after selection. Each response had non-empty
answer text and no separate reasoning output or opening thinking tag. Its
median decode was 27% slower and its post-run PSS was about 266 MiB higher.
The cached-on-disk 2B was loaded once; this is not a repeated startup or
sustained-memory test. The original system model selection was restored;
the phone was again ready with the 1.5B single-phone fallback. No matching
app/native crash entry appeared during the check.

On this A51 spot check, the largest tested model above **5 tok/s** remains
the **1.5B**; the **2B** is the largest verified above **2 tok/s**. Neither
is a device limit. The 2B stays opt-in. Repeat with longer German prompts,
thermal soak and memory-pressure checks before changing defaults. These
are text inference timings, not voice-response latency. A05s and split
compute were not tested.

Raw local results: build/a51-2b-v0.3.36.json.

### A51 + SM-T720 split-inference proof · Trinity 0.3.36

The A51 ran the signed APK's ARM64 v8 llama-server in an isolated
temporary process. The tablet ran the same APK's v8 RPC worker. RPC
used a USB loopback tunnel; no test listener was exposed on the LAN.
This tests the shipped native backend, **not** Trinity pairing,
automatic fallback, or Wi-Fi throughput.

Both modes used the same hash-verified Qwen2.5 0.5B Instruct Q4_K_M
file, 2,048 context, two threads per process, one slot and Flash
Attention off. Three requests per mode, each with a fixed prompt about
Vienna and 40 decoded tokens; temperature 0, seed 123, request prompt
caching off. Timings exclude speech. Peak RSS is for each temporary
process, not total device RAM.

| Mode | Startup | First text, median | Decode (tok/s) | Median decode | Peak RSS (A51 / tablet) |
| --- | ---: | ---: | --- | ---: | ---: |
| A51 alone | 1.85 s | 2.58 s | 12.03 / 11.87 / 11.29 | 11.87 tok/s | 660.2 MiB / — |
| A51 + tablet, 12 layers requested remotely | 12.45 s | 2.70 s | 4.38 / 4.60 / 4.55 | 4.55 tok/s | 522.0 MiB / 283.7 MiB |

All six responses were byte-identical. The split load logged local
CPU-mapped tensor buffers plus **244.33 MiB of model weights** on the
tablet RPC device. The native processes on **both** devices used CPU
time during each individual request (A51: 1,000–1,076 scheduler ticks;
tablet: 863–869). This was a real model split, not request delegation
or mere weight replication. It saved about 138 MiB of A51 process peak
RSS at the cost of roughly 62% lower decode throughput in this setup.

Stopping the tablet worker made the native coordinator fail its next
request and exit. It did not continue transparently on the A51.
Restarting the isolated server without RPC restored a matching answer
at 11.49 tok/s. Trinity's app-managed fallback remains untested on
this pair. Keep combined compute off by default; this test neither
clears a larger model nor establishes a useful network speedup.

No tablet pairing, special permissions, app data changes, or Home
configuration changes. The test processes, files and USB routes were
removed. The tablet's Trinity app was still stopped and Home's A51
still ready in single mode with the original 1.5B fallback.

Raw local results: build/rpc-qa/result.json and build/rpc-qa/recovery.json.

### Android GPU preflight · 6 December 2026

Source audit only, against llama.cpp `0a069810e605f3d5486bfea489164dba46647614`.
No GPU binary was built or run; no device settings were changed. Earlier
A51 driver metadata is not a new hardware probe.

- **Vulkan:** `ggml-vulkan.cpp:6221–6234` checks the **loader** API version,
  requiring 1.2, not the physical-device API at enumeration. The A51's
  previously reported loader 1.3 clears that check, but its physical Mali-G72
  driver reports 1.1.213. The pinned shader generator targets Vulkan 1.2 for
  ordinary shaders and 1.3 for selected cooperative-matrix shaders. Enumeration
  alone would not prove compatibility. Keep the A51 on CPU rather than treating
  a version-check change as a working GPU backend.
- The backend also requires `storageBuffer16BitAccess` and enables
  `VK_KHR_16bit_storage`; those features must be probed separately. With the
  unmodified direct `vkGetPhysicalDeviceFeatures2` calls, local NDK r29 arm64
  loader stubs export that symbol at Android API 28 but not 26/27 (verified with
  `llvm-readelf --dyn-syms`). A separate lab binary therefore needs at least
  API 28 linkage; this does not imply physical Vulkan 1.2 support. Do not raise
  the shipping CPU/app API floor as part of this experiment.
- **OpenCL:** the pinned device filter accepts Adreno/Qualcomm or Intel, not
  Mali, even with Adreno-specialized kernels disabled. It requires OpenCL C
  2.0+ and FP16; C 3.x also needs the checked subgroup extension. A51 OpenCL is
  not a viable stock-backend candidate. A05s remains unverified until its
  actual driver is probed. Shell access would not prove app access to vendor
  OpenCL libraries.

Next isolated experiment, after an eligible phone is reachable and quiet:

1. Record driver/loader and physical API separately, compute queue and required
   features. For stock Vulkan require physical API 1.2+ before a smoke run.
2. Use a fresh lab output directory, exact pinned source, one GPU backend,
   `GGML_RPC=OFF`, static C++ runtime, ARMv8 baseline and existing 16 KiB link
   alignment. Do not run the shipping script's staging step or overwrite APK
   libraries. Vulkan additionally needs matching recent Vulkan-Hpp/headers,
   host shader compiler/C++ compiler and SPIRV-Headers CMake package; NDK's
   bundled Vulkan headers alone are insufficient. Android loader link stubs
   are build inputs, never files to deploy.
3. Keep a separate CPU-only control executable. Run `--list-devices`, then one
   offloaded layer using the exact listed device, a known-fit GGUF, one slot
   and conservative context. Bind only `127.0.0.1:28080`, no RPC. Require health,
   successful text and logs proving GPU allocation/offload before increasing
   layers. Compare the same deterministic requests, memory and temperature.
4. Touch only the lab process/files/ADB forward; do not stop or reconfigure Home.
   `-ngl 0` is not a substitute for a CPU-only fallback executable if GPU backend
   initialization or linking itself fails.

Pinned primary sources: [Vulkan initialization](https://github.com/ggml-org/llama.cpp/blob/0a069810e605f3d5486bfea489164dba46647614/ggml/src/ggml-vulkan/ggml-vulkan.cpp),
[shader targets](https://github.com/ggml-org/llama.cpp/blob/0a069810e605f3d5486bfea489164dba46647614/ggml/src/ggml-vulkan/vulkan-shaders/vulkan-shaders-gen.cpp),
[OpenCL filter](https://github.com/ggml-org/llama.cpp/blob/0a069810e605f3d5486bfea489164dba46647614/ggml/src/ggml-opencl/ggml-opencl.cpp).

### Galaxy S20 FE CPU benchmark · Trinity 0.3.40

9 December 2026, Galaxy S20 FE (SM-G780G), Android 13, SM8250, 5,628 MiB
reported RAM. Signed APK code 49, source `05aa1290`. The shipped v82 CPU
server ran with four threads, 4,096 context, one slot and the default KV
profile. The one-member QA system was muted with follow-up off. No RPC,
GPU offload, ASR or TTS participated in these timings.

The 1.5B and 2B came from Trinity's catalog downloads. The 3B was imported
through Trinity's web API; the local copy matched the SHA-256 of
[ggml-org's pinned Q4_K_M artifact](https://huggingface.co/ggml-org/SmolLM3-3B-GGUF/blob/4965cb60b150737b68a0408c36aeefb65078f894/SmolLM3-Q4_K_M.gguf).
The short control used three USB-loopback requests with the same Austria
prompt as the A51, a 40-token cap, temperature 0, seed 123, and request
prompt caching off. Different models apply different chat templates.

| Model (all Q4_K_M) | Median raw decode | Median prefill | Median wall time | Final text |
| --- | ---: | ---: | ---: | --- |
| Qwen2.5 1.5B Instruct | 24.76 tok/s | 0.46 s | 2.06 s | 3/3 |
| Qwen3.5 2B | 17.14 tok/s | 0.35 s | 2.65 s | 3/3 |
| SmolLM3 3B, default template | 11.18 tok/s | 6.94 s | 10.44 s | 0/3; reasoning only |
| SmolLM3 3B, system `/no_think` | 12.56 tok/s | 2.10 s | 5.23 s | 3/3 |

On-disk models reached ready after 4.97 s from enabling the 1.5B worker,
6.61 s after selecting 2B, and 12.92 s after selecting 3B in the first
series. The 2B returned final text on all three 128-token German
requests at 16.84–17.03 tok/s. SmolLM3's default template returned
only reasoning on all three corresponding 128-token requests. The
[model author's documented system instruction](https://huggingface.co/HuggingFaceTB/SmolLM3-3B)
`/no_think` reduced the rendered short prompt from 257 to 77 tokens.

Both models also worked through Trinity's ordinary silent web-chat route:
the 2B returned the expected answer to a short German question in 3.13 s,
and the 3B returned it in 4.99 s with `/no_think` temporarily added to the
QA system personality. Both replies were reported as local. This is a
routing smoke test, not a quality evaluation.

The 3B is the largest model tested above both 5 and 2 tok/s on this S20
FE **with its non-thinking prompt**. Keep the 2B as the lower-latency
candidate; neither result changes defaults or validates the original
A51/A05s pair. Decode is not first audio or time to answer, and none of
these short requests proves long-session stability.

In a separate warm run, six consecutive 128-token German requests with
`/no_think` returned final text at 10.71–11.94 tok/s (median 11.50)
over 88.4 s of request wall time. Reported available RAM stayed above
1,520 MiB in those samples, and battery temperature went from 35.6 to
37.3 °C. This is a short warm run, not a long thermal soak.

Standalone driver probes on the same handset found an Adreno 650.
Vulkan exposed loader 1.3.0 but physical API 1.1.128, with a compute
queue and `storageBuffer16BitAccess`. That does not clear the
physical-API gate above. The shell's Qualcomm OpenCL library reported
OpenCL C 2.0, FP16 and subgroups, making OpenCL the next S20 FE
candidate for an isolated backend smoke test. These are driver
queries, not GPU inference or proof that an Android app can load the
vendor library.

The original 1.5B selection, personality, memory setting and
compute-off roles were restored. The temporary 3B import and the
probe files were removed. The stock 1.5B/2B downloads remain cached.
Trinity was force-stopped and both USB forwards were removed.
Raw local results: `build/s20fe-0340/llm-bench.json`,
`llm-no-think.json`, `llm-smollm3-warm.json` and the two
`*-capabilities.txt` files in the same directory.

### Galaxy S20 FE OpenCL smoke test · 9 December 2026

Used the same Android 13 S20 FE from an ADB shell, without starting
Trinity. The CPU control was the signed v0.3.40 v82 binary. The lab
OpenCL server was built from a clean archive of upstream llama.cpp
`0a069810e605f3d5486bfea489164dba46647614`, using NDK r29, OpenCL
target 2.0, and no RPC or Vulkan. Its link-only interface was generated
from Khronos OpenCL-Headers `4ea6df132107e3b4b9407f903204b5522fdffcd6`.
The interface was **not** put on the phone: the binary loaded the
handset's actual Qualcomm driver.

Both trials used the same hash-verified Qwen2.5 0.5B Q4_K_M GGUF,
2,048 context, four CPU threads, one slot and Flash Attention off.
Requests were streamed over USB loopback with a fixed Vienna prompt,
40-token cap, temperature 0, seed 123 and prompt caching off. The
first CPU run set produced identical text in all three
requests: 43.18 / 48.42 / 48.58 tok/s, median first text 0.383 s.

With Adreno-specific kernels enabled, the server enumerated the GPU,
but stopped during model loading before it could serve a request.
The handset's OpenCL compiler rejected
`dot_acc_sat_4x8packed_ss_int` (compile error `-11`, line 39).
That error matches the source call in
`gemm_noshuffle_q3_k_q8_1_dp4a.cl`. An independent extension query
found `cl_qcom_dot_product8`, but not `cl_khr_integer_dot_product`.
Detecting a working OpenCL driver was not enough for this optimized
backend to start. That attempt produced no GPU throughput result.

Rebuilding the same lab source with
`GGML_OPENCL_USE_ADRENO_KERNELS=OFF` and
`GGML_OPENCL_USE_ADRENO_BIN_KERNELS=OFF` let the non-specialized
backend start. The log shows **1/25 layers offloaded** (the output
layer; no repeating layer), **137.95 MiB** of OpenCL model
buffers, and **0.58 MiB** of OpenCL compute buffers.

| Mode, same follow-up session | Ready from launch | Median first text | Median decode | Median request wall time |
| --- | ---: | ---: | ---: | ---: |
| Signed CPU control, no offload | 1.36 s | 0.387 s | 42.02 tok/s | 1.30 s |
| Generic OpenCL, output layer only | 13.85 s | 0.436 s | 15.11 tok/s | 3.03 s |

All six responses in the follow-up were byte-identical. The generic
OpenCL path works **in the ADB shell** but this one-layer setup
decoded about 64% slower than the CPU control. Keep the shipped
runtime on CPU. This is not a full-offload benchmark, a test of
OpenCL access in the app sandbox, or a recommendation about GPU
performance on other phones.

Removed both temporary lab runs' files, processes and USB forwards.
No changes to the APK, Android settings, installed Trinity or Home.
Raw local evidence: `build/opencl-s20fe/adreno-run/` and
`build/opencl-s20fe/generic-run/`.
