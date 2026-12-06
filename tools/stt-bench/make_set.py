"""Builds the Trinity speech-recognition test set: German test phrases spoken by a Windows SAPI voice,
then varied in volume, pitch, speed, noise and distance with ffmpeg. Output: 16 kHz mono 16-bit WAVs
plus set.json (file -> expected text). Usage: python make_set.py <out_dir>"""
import json, os, subprocess, sys

PHRASES = [
    "Wie wird das Wetter morgen in Salzburg",
    "Stell einen Timer auf zehn Minuten",
    "Erinnere mich morgen um acht an den Müll",
    "Was sind die neuesten Nachrichten",
    "Wie spät ist es",
    "Wer ist der Bürgermeister von Salzburg",
    "Mach das Licht im Wohnzimmer aus",
    "Spiel ein bisschen Musik zum Entspannen",
]

# name -> ffmpeg audio filter (applied to the 16 kHz clean voice)
VARIANTS = {
    "clean": "anull",
    "quiet": "volume=-22dB",
    "loud": "volume=8dB,alimiter=limit=0.95",
    "high": "asetrate=16000*1.18,aresample=16000,atempo=1/1.18",
    "low": "asetrate=16000*0.85,aresample=16000,atempo=1/0.85",
    "fast": "atempo=1.35",
    "slow": "atempo=0.75",
    "far": "lowpass=f=2800,aecho=0.8:0.7:60|120:0.35|0.2,volume=-12dB",
}
VARIANTS["whisper"] = "volume=-36dB"
NOISES = {"noise20": 0.06, "noise5": 0.35, "noise0": 0.65}  # clean voice + pink noise, name = approx. SNR in dB

FFMPEG = os.environ.get("FFMPEG", "ffmpeg")


def sapi(text: str, path: str) -> None:
    ps = (
        "Add-Type -AssemblyName System.Speech;"
        "$s=New-Object System.Speech.Synthesis.SpeechSynthesizer;"
        "$s.SelectVoice('Microsoft Hedda Desktop');"
        f"$s.SetOutputToWaveFile('{path}');"
        f"$s.Speak('{text}');$s.Dispose()"
    )
    subprocess.run(["powershell", "-NoProfile", "-Command", ps], check=True)


def ff(args):
    subprocess.run([FFMPEG, "-y", "-loglevel", "error", *args], check=True)


def main(out: str) -> None:
    os.makedirs(out, exist_ok=True)
    items = []
    for i, text in enumerate(PHRASES):
        raw = os.path.join(out, f"_raw{i}.wav")
        sapi(text, raw)
        base = os.path.join(out, f"_base{i}.wav")
        # 0.4 s lead-in silence, 16 kHz mono 16-bit
        ff(["-i", raw, "-af", "adelay=400,aresample=16000", "-ac", "1", "-ar", "16000", "-sample_fmt", "s16", base])
        for v, flt in VARIANTS.items():
            f = f"p{i}_{v}.wav"
            ff(["-i", base, "-af", flt, "-ac", "1", "-ar", "16000", "-sample_fmt", "s16", os.path.join(out, f)])
            items.append({"file": f, "variant": v, "expected": text})
        # pink noise; measured speech RMS ~2900: amplitude 0.06 ~ 20 dB SNR, 0.35 ~ 5 dB, 0.65 ~ 0 dB
        for v, amp in NOISES.items():
            f = f"p{i}_{v}.wav"
            ff(["-i", base, "-f", "lavfi", "-i", f"anoisesrc=color=pink:amplitude={amp}:sample_rate=16000",
                "-filter_complex", "[0][1]amix=inputs=2:duration=first:normalize=0", "-ac", "1", "-ar", "16000",
                "-sample_fmt", "s16", os.path.join(out, f)])
            items.append({"file": f, "variant": v, "expected": text})
        os.remove(raw)
        os.remove(base)
    with open(os.path.join(out, "set.json"), "w", encoding="utf-8") as fh:
        json.dump(items, fh, ensure_ascii=False, indent=1)
    print(f"{len(items)} files in {out}")


if __name__ == "__main__":
    main(sys.argv[1])
