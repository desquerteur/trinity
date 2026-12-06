# Voice response latency

The voice clock starts when the recognized question enters the answer pipeline. It
does **not** include wake-up, the 1.5 s Google STT pause threshold, or transcription.
Use `POST /api/debug/ask` to skip those stages. Poll `GET /api/debug/ask` and wait for
`startedMs` to change so the previous turn's result is not mistaken for this one.

- `firstTextMs`: first non-blank answer delta, before sentence splitting.
- `firstPieceMs`: first speakable piece queued for Piper.
- `firstWordMs` (legacy field name): first successful write of PCM to AudioTrack.
  This is available while speaking and excludes the hardware playback buffer; use
  a recording for a true first audible word measurement. Zero is not observed yet.
- Local llama-server logs report `firstDeltaMs` (from HTTP request), `prefillMs`,
  `freshPromptTokens`, and `cachedPromptTokens`. They appear after inference
  completes. For cluster inference, collect these logs on the **serving** node.

## What moved and why

The pinned llama-server reuses a matching token prefix by default. Putting the
minute in the system prompt prevented reuse of everything after that field. The
clock is now appended to the current user message (explicit date and time
questions still go directly to the clock). Ordinary prompts have a stable
system message and up to three complete exchanges / 1,200 UTF-16 history
characters. Stored and synced history is unchanged. Dropping an old exchange
still changes the history prefix, so a warm slot is not the same as a full
history-cache hit. Model startup/restart, alternating devices, and unrelated
prompts such as learned settings or compute benchmarks can also make it miss.

Windows CPU spot check: Qwen2.5 0.5B Instruct Q4_K_M, llama-server b12977, 4
threads, one 4,096-token slot, streamed 20 generated tokens at temperature 0.
Six German seed exchanges; changed the minute and question each request. Warm
figures are medians of four follow-ups per configuration. These are HTTP
first non-blank delta times, not Android or audio times.

| Scenario | Old prompt | Clock moved only | Clock moved + history budget |
| --- | ---: | ---: | ---: |
| Fixed history, first request | 14.83 s | 14.20 s | 6.81 s |
| Fixed history, warm | 10.53 s | 0.99 s | 0.98 s |
| Sliding history, warm | 7.80 s | — | 1.71 s |

The fixed-history warm requests reused 111 tokens before the change, 656 with
the clock moved, and 392 with the shorter history. With sliding history, the
patch reused only 135–140 tokens, mostly the stable system message.

## Streaming audit and phone gate

- The normal path is FIFO: splitter → sentence/piece channels → one Piper
  generator → one AudioTrack writer. Short or punctuation-free output may be
  held until a split boundary or stream end. Use the delta-to-piece gap to
  distinguish this from model prefill. The MCP tool path is non-streaming.
- Search needs network results before generation. Weather/headlines with
  direct spoken results bypass the LLM; general search streams after lookup
  and sends evidence in the system prompt as before. Do not mix search time
  into the local-model target.
- Wake word/tap remain the barge-in controls; the live-answer `Stopp` model
  stays disabled. Cancellation stops playback and both pipeline jobs. A
  blocked HTTP read can still delay cancellation of server work, and Piper
  native synthesis of an in-flight piece may finish in the background. Cluster
  reroutes clear the splitter, but cannot retract an old piece already queued
  or spoken; exercise forced failover separately if relying on that path.

On the Galaxy A05s, select local Qwen2.5 0.5B Q4_K_M and verify the source
before judging the **<1.5 s** first-word target. Measure warm follow-ups both
within and past the history window, a first question with a cold slot, and a
model cold start separately; record first delta/piece/PCM, cache tokens and
prefill, and capture actual audible onset when checking the threshold. Compare
with the same prompts on v0.3.31 (use v0.3.30 only if that baseline was already recorded). Then repeat using the real microphone to
report the separate voice end-to-end delay; check tap/wake-word interruption
and a search answer for ordering and stale speech. The PC check does not
establish a phone pass.


### Before/after checklist

Run audible tests only during a clear test window. The debug endpoint plays the
answer on the phone and uses its normal conversation history. Use synthetic
questions and a test history, never record household speech for this benchmark.

1. Record the device, APK version, loaded model and inference source, number
   of active workers, voice, voice speed, and system language. Keep them fixed
   across the pair; hold compute to single on the A05s. Wait for the model and
   voice to be ready and bring the phone to roughly the same thermal state.
2. Record a cold slot separately. For warm measurements, use the same seed
   exchanges and at least five repeatable German follow-ups per build. Compare
   medians and ranges rather than selecting the fastest turn. Keep a separate
   row for sliding history and for online search.
3. For the 0.3.31 baseline, correlate the `debug ask` and `first word after`
   log lines from each synthetic turn. The old `/api/debug/ask` number is not
   reset at turn start, so an unchanged number is not evidence of a new
   response. In the new build, use `startedMs` to associate the three offsets
   with the same turn. Pair both builds with audible-onset measurements if
   judging the 1.5 s target; first PCM alone cannot pass that gate.
4. Check a multi-sentence reply and a sourced search question without
   interruption: speech starts before generation ends, and each answered
   phrase plays once, in order. Then interrupt during prefill and again during
   playback: check that no old speech resumes, and that no recognizer opens
   afterward with follow-up off unless the user issues a fresh wake.

### Galaxy A51 spot check, 6 December 2026

Physical A51, local Qwen2.5 1.5B Q4_K_M, single compute, Kerstin voice at 1×,
26.4 °C at each sample. Three exact synthetic debug prompts per version: one
sentence on the benefit of a thermos, one on its disadvantage, and one asking
for an alternative. This bypasses microphone/wake/STT. Memory was enabled and
its stored history was not reset; the new build starts with a fresh server
slot after install. Treat this as a practical spot check, not a controlled
cold-cache comparison and not the A05s 0.5B audible target.

| Turn | 0.3.31 first PCM | 0.3.32 first PCM | 0.3.32 first text | 0.3.32 reused tokens |
| --- | ---: | ---: | ---: | ---: |
| First | 37.20 s | 38.17 s | 33.73 s | 0 |
| Warm follow-up 1 | 29.07 s | 22.68 s | 19.98 s | 139 |
| Warm follow-up 2 | 30.73 s | 21.50 s | 18.95 s | 145 |

Across the two warm follow-ups the median fell from 29.90 s to 22.09 s
(26% less time). The first answer did not improve in this sample. The new
build spent 18.86–19.88 s in prefill on the warm turns, so prompt ingestion
remains the largest delay on this phone. No Trinity crash was observed in
the crash buffer during the three prompts. The acoustic wake test and the
A05s 0.5B benchmark were unavailable here.
