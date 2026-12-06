"""Prototype of Trinity's name spotter (same maths as dev.trinity.voice.name.NameSpotter), run on the PC
with the ONNX versions of openWakeWord's melspectrogram + Google speech_embedding models.
Enrolls with the 'take' files of one voice, then streams every file and reports hits / false triggers.
Usage: python proto.py <set_dir> <models_dir> [enroll_voice=Hedda]"""
import json, os, sys, wave
import numpy as np
import onnxruntime as ort

SEQ = int(os.environ.get("SEQ", "3"))  # embeddings per template (3 x 80 ms hop; each window spans 775 ms)


class Features:
    def __init__(self, mdir):
        self.mel = ort.InferenceSession(os.path.join(mdir, "melspectrogram.onnx"))
        self.emb = ort.InferenceSession(os.path.join(mdir, "embedding_model.onnx"))

    def stream(self, pcm):
        """Embeddings every 80 ms exactly like the phone: melspec of the last 1760 samples per 1280-sample chunk."""
        mel_buf = np.ones((76, 32), np.float32)
        out, rms = [], []
        for i in range(1280, len(pcm) + 1, 1280):
            seg = pcm[max(0, i - 1760):i].astype(np.float32)[None]
            if seg.shape[1] < 1760:
                seg = np.pad(seg, ((0, 0), (1760 - seg.shape[1], 0)))
            m = self.mel.run(None, {"input": seg})[0].squeeze() / 10 + 2
            mel_buf = np.vstack([mel_buf, m])[-76:]
            e = self.emb.run(None, {"input_1": mel_buf[None, :, :, None]})[0].reshape(96)
            out.append(e)
            rms.append(float(np.sqrt(np.mean(pcm[max(0, i - 1280):i].astype(np.float32) ** 2))))
        return np.array(out), np.array(rms)


def unit(x):
    return x / (np.linalg.norm(x, axis=-1, keepdims=True) + 1e-9)


def template_from_take(feat, pcm):
    """The SEQ embeddings whose windows end shortly after the loudest part of the take."""
    e, rms = feat.stream(pcm)
    # window i covers audio up to chunk i; speech end = last chunk above 25 % of the peak level
    loud = np.where(rms > 0.25 * rms.max())[0]
    end = min(len(e) - 1, loud[-1] + 2)
    return unit(e[end - SEQ + 1:end + 1])


def score_seq(window, templates):
    """window: SEQ x 96 (unit). Best mean cosine against all templates."""
    return max(float(np.mean(np.sum(window * t, axis=1))) for t in templates)


def scan(feat, pcm, templates):
    e, rms = feat.stream(pcm)
    e = unit(e)
    best = 0.0
    for i in range(SEQ - 1, len(e)):
        best = max(best, score_seq(e[i - SEQ + 1:i + 1], templates))
    return best


def read(path):
    w = wave.open(path)
    return np.frombuffer(w.readframes(w.getnframes()), np.int16)


def main(set_dir, mdir, voice="Hedda"):
    feat = Features(mdir)
    items = json.load(open(os.path.join(set_dir, "set.json"), encoding="utf-8"))
    takes = [it for it in items if it["kind"] == "take" and it["voice"] == voice]
    templates = [template_from_take(feat, read(os.path.join(set_dir, t["file"]))) for t in takes]
    for f in [x for x in os.environ.get("PREPEND", "").split(",") if x]:
        pre = read(os.path.join(set_dir, f))
        pre = pre[:len(pre) - 6000]  # drop its trailing silence
        templates += [template_from_take(feat, np.concatenate([pre, read(os.path.join(set_dir, t["file"]))[4000:]])) for t in takes]
    # leave-one-out positives for calibration
    n = len(takes)
    loo = [scan(feat, read(os.path.join(set_dir, t["file"])), [tp for j, tp in enumerate(templates) if j % n != i]) for i, t in enumerate(takes)]
    room = scan(feat, read(os.path.join(set_dir, "room.wav")), templates)
    thr = max(room + 0.1, min(loo) - 0.05)
    print(f"enrolled {len(templates)} takes ({voice}); LOO min {min(loo):.3f} mean {np.mean(loo):.3f}; room {room:.3f}; threshold {thr:.3f}")
    rows = []
    for it in items:
        if it["kind"] == "take" and it["voice"] == voice:
            continue
        s = scan(feat, read(os.path.join(set_dir, it["file"])), templates)
        rows.append((it, s))
        print(f"{it['kind']:4} {it['voice']:5} {it['variant']:13} {s:.3f} {'HIT' if s >= thr else '   '} {it['text']}")
    for kind in ("take", "pos", "neg"):
        r = [s for it, s in rows if it["kind"] == kind]
        if r:
            print(f"{kind}: {sum(s >= thr for s in r)}/{len(r)} above threshold (min {min(r):.3f} max {max(r):.3f})")


if __name__ == "__main__":
    main(*sys.argv[1:])
