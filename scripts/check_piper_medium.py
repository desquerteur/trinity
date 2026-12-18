"""Offline regression check for the two pinned German medium voice candidates."""
import argparse
import hashlib
import json
from pathlib import Path
import re

CASES = json.loads(Path(__file__).with_name("piper_medium_cases.json").read_text(encoding="utf-8"))
TABLE_HASH = "d9cda511aa50e7bdfb83258ff24c58df701ca1ad339db1e1ab0e614d52e26fec"
MODEL_HASH = {
    "thorsten": "9c2d2af1ce33512f5e5786d160bcd00f5455d23780e9487fee4c8cc883c132b1",
    "kerstin": "0e6d02c0a93823d561824d72e81f25984b9d2d4a7d1d361cdd13fc1bc6fd24ed",
}
CONFIG_HASH = {
    "thorsten": "e5bb7410dcbbcc0be6f4544f6bc66612b315ab5cb3099ec44bb46d860bc7cca9",
    "kerstin": "cf620f4fa16400f7e49d16b08fda3979d50f12d245870c0657e3b2e7ebf05081",
}


def alias(phonemes):
    # Sherpa consumes single code points. Only the pinned tables use these aliases.
    for index, pair in enumerate(("aɪ", "aʊ", "ɔɪ", "eɪ", "oʊ")):
        phonemes = phonemes.replace(pair, chr(0xE000 + index))
    return phonemes


def table_from_config(voice, config):
    raw = config.read_bytes()
    if hashlib.sha256(raw).hexdigest() != CONFIG_HASH[voice]:
        raise ValueError(f"{voice}: expected pinned .onnx.json (check revision and line endings)")
    mapping = json.loads(raw)["phoneme_id_map"]
    return "".join(f"{alias(key)} {value}\n" for key, (value,) in mapping.items()).encode()


def verify(voice, data, log=None):
    if hashlib.sha256(data).hexdigest() != TABLE_HASH:
        raise ValueError("unexpected tokens.txt; check aliases, encoding and line endings")
    tokens = {}
    for line in data.decode("utf-8").split("\n"):
        if line:
            symbol, value = line.rsplit(" ", 1)  # Space itself is token 3.
            tokens[symbol] = int(value)
    for case in CASES:
        if [tokens[p] for p in alias(case["phonemes"])] != case["ids"]:
            raise ValueError(f"vowel mapping differs: {case['text']}")
    print(f"{voice}: {len(CASES)} phoneme fixtures matched the pinned token table")
    if log is None:
        return
    actual = [json.loads(row) for row in re.findall(
        r"token IDs: (\[.*?\])", log.read_text(encoding="utf-8", errors="replace")
    )]
    if len(actual) != len(CASES):
        raise ValueError(f"expected {len(CASES)} native traces, got {len(actual)}")
    for case, native in zip(CASES, actual):
        expected = [1, 0] + [n for token in case["ids"] for n in (token, 0)] + [2]
        if native != expected:
            raise ValueError(f"native IDs differ: {case['text']}")
    print(f"{voice}: {len(actual)} cases, {sum(map(len, actual))} matching native IDs")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("voice", choices=MODEL_HASH)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--config", type=Path, help="upstream .onnx.json; no weights needed")
    source.add_argument("--adapted", type=Path, help="adapted ONNX beside tokens.txt")
    parser.add_argument("--trace", type=Path, help="sherpa debug log for exactly these cases")
    args = parser.parse_args()
    if args.config:
        data = table_from_config(args.voice, args.config)
    else:
        with args.adapted.open("rb") as f:
            if hashlib.file_digest(f, "sha256").hexdigest() != MODEL_HASH[args.voice]:
                parser.error(f"{args.voice}: expected the adapted medium ONNX")
        data = args.adapted.with_name("tokens.txt").read_bytes()
    verify(args.voice, data, args.trace)
