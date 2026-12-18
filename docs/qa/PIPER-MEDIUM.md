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
