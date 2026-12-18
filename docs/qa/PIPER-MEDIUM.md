# German Piper medium voices: offline token check

These are candidate voices, not a change to the catalog. No model, audio,
or third-party voice configuration is shipped with this check.

## Reproduce with just the configuration files

Use Python 3.11+ (standard library). Save the exact bytes of
[Thorsten](https://huggingface.co/rhasspy/piper-voices/resolve/890beba2eedb4aa016bdea94cd4f8b0b47dfd359/de/de_DE/thorsten/medium/de_DE-thorsten-medium.onnx.json)
and [Kerstin](https://huggingface.co/rhasspy/piper-voices/resolve/890beba2eedb4aa016bdea94cd4f8b0b47dfd359/de/de_DE/kerstin/medium/de_DE-kerstin-medium.onnx.json)
under their original filenames. From the repository root:

    python scripts/check_piper_medium.py thorsten --config de_DE-thorsten-medium.onnx.json
    python scripts/check_piper_medium.py kerstin --config de_DE-kerstin-medium.onnx.json

The checker validates the configuration digest, produces the expected
166-entry UTF-8 token table in memory and checks its digest. It compares
the mapped inputs with five independent Piper 1.9.2 reference sequences in
[scripts/piper_medium_cases.json](../../scripts/piper_medium_cases.json).
The configuration-only check does not read or authenticate any model weights.

## Reference and native trace

The fixtures use eSpeak with German for the first four sentences and en-us
for the last one. The last is a synthetic coverage case for all five pairs,
not a switch to an English voice. For each sentence, use EspeakPhonemizer
with the configuration's vowel_clusters, then phonemes_to_ids with its
phoneme_id_map. Store the concatenated phoneme string without Unicode
normalization and the IDs without start, interleaved padding or end tokens.
Keep the combining cedilla and the space token. The German sequence ɔø
in "heute" must not be collapsed to ɔɪ.

For these tables only, map aɪ, aʊ, ɔɪ, eɪ and oʊ to U+E000 through U+E004
respectively (IDs 161–165). Feed one mapped phoneme sequence at a time
to sherpa-onnx 2.0.3 via phoneme_codepoints with debug enabled. Capture
only this run's stderr. To check a locally adapted model, put its tokens.txt
beside it and run, substituting the voice and file paths:

    python scripts/check_piper_medium.py thorsten --adapted candidate.onnx --trace thorsten.log

This checks the adapted ONNX digest and actual table. With --trace it also
checks all five native ID sequences including start, padding and end.
The log must come from the same model run; identical token sequences
alone cannot identify a voice. Do not commit logs or voice artifacts.

## Evidence, 18 December 2026

On desktop both configurations and both adapted models passed. Captured
sherpa traces matched 405/405 IDs per voice. All ten synthesized outputs
were non-silent at 22,050 Hz. This tests the mapping from supplied phonemes,
not the Android phonemizer, audible pronunciation or offline restart.
Keep existing voice IDs and cached files intact. Android validation and
attribution are required before changing new-system defaults.

## Follow-up: isolated Android check, 18 December 2026

**Passed on Android 14 x86_64 with host audio disabled.** A separate
test app used the same piper-phonemize 1.6.1 and sherpa-onnx 2.0.3 libraries
and an exact copy of the [0.3.45 buffer helper](../../app/src/main/java/dev/trinity/voice/PlaybackBuffer.kt).
The APK had no Internet permission. This was not a test of the full
Trinity APK, physical speakers, or ARM performance.

1. Stage the two pinned ONNX files, check the raw model and configuration
   hashes and create separate local models with metadata and token tables.
   Verify the adapted model and table hashes before loading.
2. Run the five fixture texts for each voice through the Android phonemizer.
   Capture the generated WAV files and native token traces. Play the first
   sentence for each voice on a mono float AudioTrack and wait for its
   playback head to reach the number of frames written.
3. Force-stop the test app, remove both raw input files and start a new
   process. Reuse only the locally prepared voices and repeat step 2.

All 20 phoneme strings and native ID sequences matched the reference
(405 IDs per voice per process). All 20 WAVs were non-silent mono PCM16
at 22,050 Hz. All four AudioTrack runs completed and the final run's Android
crash buffer was empty. These measurements do not establish audible quality.

### What failed before the fix

- The first diagnostic used a lambda. The native callback requires a concrete
  class implementing the typed invoke(FloatArray) method. The shipped
  Collector and AudioSink already do this.
- After correcting the test callback, synthesis succeeded but AudioTrack
  rejected the old buffer size. The reported minimum was 8,048 bytes.
  A quarter second at 22,050 Hz is 22,050 bytes of mono float audio,
  not divisible by the four-byte frame size. The 0.3.45 helper rounds
  this to 22,052 bytes. Both short and streamed playback use this helper.

No replacement model is bundled or activated by 0.3.45. Before changing
defaults, verify native ARM playback, listening quality, attribution,
existing selections and reuse of legacy downloads on upgrade.

### Release JVM results (0.3.45, 18 December 2026)

The post-publication run of `:app:testReleaseUnitTest` passed all 157 tests
across 28 fresh XML reports, with no failures, errors or skips. The three
[PlaybackBufferTest](../../app/src/test/java/dev/trinity/voice/PlaybackBufferTest.kt)
cases cover 22,050 Hz rounding, platform minimums and already aligned sizes,
and rejection of an unsupported output format. These tests cover buffer
calculation, not playback. The [release checklist](../BUILD.md#4-publishing-a-release)
requires both the suite and relevant Android checks immediately after publication.
