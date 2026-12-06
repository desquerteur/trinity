"""Sends the test set through a phone's real system recognizer (POST /api/debug/stt) and reports the
word accuracy per variant. Usage: python run_bench.py <set_dir> <base_url> [lang] [out.json]"""
import json, os, re, sys, time, urllib.request


def words(s: str):
    s = s.lower().replace("ß", "ss")
    nums = {"10": "zehn", "8": "acht", "acht uhr": "acht"}
    for k, v in nums.items():
        s = re.sub(rf"\b{k}\b", v, s)
    return re.findall(r"[a-zäöü0-9]+", s)


def wer(ref, hyp):
    r, h = words(ref), words(hyp)
    d = [[0] * (len(h) + 1) for _ in range(len(r) + 1)]
    for i in range(len(r) + 1):
        d[i][0] = i
    for j in range(len(h) + 1):
        d[0][j] = j
    for i in range(1, len(r) + 1):
        for j in range(1, len(h) + 1):
            d[i][j] = min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + (r[i - 1] != h[j - 1]))
    return d[len(r)][len(h)] / max(1, len(r))


def main(set_dir, base, lang="de", out=None):
    items = json.load(open(os.path.join(set_dir, "set.json"), encoding="utf-8"))
    only = [v for v in os.environ.get("VARIANTS", "").split(",") if v]  # e.g. VARIANTS=noise5,noise0
    if only:
        items = [it for it in items if it["variant"] in only]
    results = []
    for it in items:
        data = open(os.path.join(set_dir, it["file"]), "rb").read()
        req = urllib.request.Request(f"{base.rstrip('/')}/api/debug/stt?lang={lang}", data=data,
                                     headers={"Content-Type": "application/octet-stream"})
        t0 = time.time()
        try:
            j = json.load(urllib.request.urlopen(req, timeout=90))
        except Exception as e:  # noqa: BLE001
            j = {"text": "", "error": str(e)}
        text = j.get("text", "")
        e = wer(it["expected"], text)
        results.append({**it, "text": text, "wer": e, "ms": j.get("ms"), "error": j.get("error")})
        print(f"{it['file']:16} wer={e:4.2f} {time.time() - t0:5.1f}s  {text!r}" + (f"  ERR {j.get('error')}" if j.get("error") else ""), flush=True)
    by = {}
    for r in results:
        by.setdefault(r["variant"], []).append(r)
    print("\nvariant   word-acc  exact")
    for v, rs in by.items():
        acc = 1 - sum(r["wer"] for r in rs) / len(rs)
        exact = sum(r["wer"] == 0 for r in rs)
        print(f"{v:9} {acc * 100:6.1f} %  {exact}/{len(rs)}")
    tot = 1 - sum(r["wer"] for r in results) / len(results)
    print(f"{'all':9} {tot * 100:6.1f} %  {sum(r['wer'] == 0 for r in results)}/{len(results)}")
    if out:
        json.dump(results, open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main(*sys.argv[1:])
