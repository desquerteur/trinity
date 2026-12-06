"""Name-training test set: the name spoken alone (enrollment-like takes), the name inside sentences
(positives) and similar-sounding words plus everyday sentences without the name (negatives).
Voices: Windows SAPI Hedda (de) and Zira (en, a different speaker). 16 kHz mono 16-bit WAVs + set.json.
Usage: python make_name_set.py <out_dir> [name]"""
import json, os, subprocess, sys

FFMPEG = os.environ.get("FFMPEG", "ffmpeg")

TAKE_FILTERS = {  # the guided enrollment asks for exactly these
    "normal": "anull", "loud": "volume=8dB,alimiter=limit=0.95", "quiet": "volume=-20dB",
    "high": "asetrate=16000*1.2,aresample=16000,atempo=1/1.2", "low": "asetrate=16000*0.84,aresample=16000,atempo=1/0.84",
    "fast": "atempo=1.3", "slow": "atempo=0.75", "far": "lowpass=f=2800,aecho=0.8:0.7:60|120:0.35|0.2,volume=-12dB",
}
NEGATIVE_WORDS = ["Lena", "Mona", "Luma", "Laura", "Lunge", "Sonne", "Hallo", "neun", "Luft", "Tuner", "Lupe", "Puma"]
SENTENCES_WITH = ["{n}, wie spät ist es", "Hey {n}, mach das Licht aus", "{n} stell einen Timer auf fünf Minuten",
                  "Sag mal {n}, wie wird das Wetter", "Was meinst du, {n}"]
SENTENCES_WITHOUT = ["Wie wird das Wetter morgen in Salzburg", "Stell einen Timer auf zehn Minuten",
                     "Was sind die neuesten Nachrichten", "Mach das Licht im Wohnzimmer aus",
                     "Spiel ein bisschen Musik zum Entspannen", "Lena kommt heute später nach Hause",
                     "Der Mond scheint heute besonders hell", "Kannst du mir die Butter geben",
                     "Morgen fahren wir nach Linz", "Ich habe keine Lust auf Nudeln"]


def tts(voice, text, path, rate=0):
    ps = ("Add-Type -AssemblyName System.Speech;$s=New-Object System.Speech.Synthesis.SpeechSynthesizer;"
          f"$s.SelectVoice('{voice}');$s.Rate={rate};$s.SetOutputToWaveFile('{path}');$s.Speak('{text}');$s.Dispose()")
    subprocess.run(["powershell", "-NoProfile", "-Command", ps], check=True)


def ff(*a):
    subprocess.run([FFMPEG, "-y", "-loglevel", "error", *a], check=True)


def norm(src, dst, flt="anull", lead_ms=500, tail_ms=500):
    ff("-i", src, "-af", f"aresample=16000,{flt},adelay={lead_ms},apad=pad_dur={tail_ms / 1000}", "-ac", "1", "-ar", "16000", "-sample_fmt", "s16", dst)


def main(out, name="Luna"):
    os.makedirs(out, exist_ok=True)
    items = []
    tmp = os.path.join(out, "_t.wav")

    def add(voice, text, kind, flt="anull", rate=0, tag=""):
        f = f"{kind}_{len(items):03d}.wav"
        tts(voice, text, tmp, rate)
        norm(tmp, os.path.join(out, f), flt)
        items.append({"file": f, "kind": kind, "text": text, "voice": voice.split()[1], "variant": tag})

    for voice in ["Microsoft Hedda Desktop", "Microsoft Zira Desktop"]:
        for tag, flt in TAKE_FILTERS.items():
            add(voice, name, "take", flt, tag=tag)
        for rate in (-3, 3):
            add(voice, name, "take", rate=rate, tag=f"rate{rate}")
    hedda = "Microsoft Hedda Desktop"
    for s in SENTENCES_WITH:
        add(hedda, s.format(n=name), "pos", tag="sentence")
        add(hedda, s.format(n=name), "pos", "volume=-14dB,lowpass=f=3200", tag="sentence-far")
    for w in NEGATIVE_WORDS:
        add(hedda, w, "neg", tag="similar")
    for s in SENTENCES_WITHOUT:
        add(hedda, s, "neg", tag="sentence")
    # room noise (calibration) and a long noise-only stretch
    ff("-f", "lavfi", "-i", "anoisesrc=color=pink:amplitude=0.02:sample_rate=16000:duration=10", "-ac", "1", "-ar", "16000", "-sample_fmt", "s16", os.path.join(out, "room.wav"))
    os.remove(tmp)
    json.dump(items, open(os.path.join(out, "set.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print(len(items), "files")


if __name__ == "__main__":
    main(*sys.argv[1:])
