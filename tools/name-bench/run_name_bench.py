"""Trains a phone's name model with the 'take' WAVs of one voice + room noise through the web API, then
scores every other file. Usage: python run_name_bench.py <set_dir> <base_url> [voice=Hedda]"""
import json, os, sys, urllib.request


def post(base, path, data=None, js=None):
    body = data if data is not None else json.dumps(js or {}).encode()
    ct = "application/octet-stream" if data is not None else "application/json"
    req = urllib.request.Request(base.rstrip("/") + path, data=body, headers={"Content-Type": ct})
    return json.load(urllib.request.urlopen(req, timeout=180))


def main(set_dir, base, voice="Hedda"):
    items = json.load(open(os.path.join(set_dir, "set.json"), encoding="utf-8"))
    rd = lambda f: open(os.path.join(set_dir, f), "rb").read()
    post(base, "/api/name", js={"clearTakes": True})
    takes = [it for it in items if it["kind"] == "take" and it["voice"] == voice]
    for t in takes:
        post(base, "/api/name/take", data=rd(t["file"]))
    post(base, "/api/name/room", data=rd("room.wav"))
    r = post(base, "/api/name/train", js={"word": "Luna"})
    print(f"trained on phone: {r.get('templates')} templates, threshold {r.get('threshold'):.3f}, LOO min {r.get('looMin'):.3f}, room {r.get('room'):.3f}")
    stats = {}
    for it in items:
        if it["kind"] == "take" and it["voice"] == voice:
            continue
        j = post(base, "/api/name/test" + ("?live=1" if os.environ.get("LIVE") else ""), data=rd(it["file"]))
        key = f"{it['kind']}-{it['voice']}"
        stats.setdefault(key, []).append(j["hit"])
        print(f"{it['kind']:4} {it['voice']:5} {it['variant']:13} {j['score']:.3f} {'HIT' if j['hit'] else '   '} {it['text']}")
    for k, v in stats.items():
        print(f"{k}: {sum(v)}/{len(v)} hits")


if __name__ == "__main__":
    main(*sys.argv[1:])
