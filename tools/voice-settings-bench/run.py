"""Sends voice-settings sentences to one phone's /api/chat and checks the value on the other phone.

usage: python run.py <send-port> <check-port>   (ports are adb forwards of 47800)
"""
import json
import sys
import time
import urllib.request

SEND, CHECK = int(sys.argv[1]), int(sys.argv[2])


def call(port, path, body=None, timeout=120):
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data=None if body is None else json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json"}, method="GET" if body is None else "POST")
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode())


def system(port):
    return call(port, "/api/state")["system"]


# (sentence, system key to check on the other phone or None, expected value or None)
CASES = [
    ("Sprich etwas langsamer", "speechRate", None),
    ("Mach die Augen rot", "eyeColor", None),
    ("Schalte den Nachtmodus aus", "nightMode", False),
    ("Ruhebildschirm auf Uhr und Datum", "standby", "clock_date"),
    ("Stell die Nachfragezeit auf 10 Sekunden", "followUpSeconds", 10),
    ("Wie ist die Sprechgeschwindigkeit eingestellt?", None, None),
    ("Mach das Mikrofon aus", None, None),
    ("Nein", None, None),
    ("Mach das rückgängig", "followUpSeconds", None),
]

if len(sys.argv) > 3:
    CASES = [(s, None, None) for s in sys.argv[3:]]

before = system(CHECK)
for text, key, want in CASES:
    t0 = time.time()
    r = call(SEND, "/api/chat", {"text": text, "speak": True})
    ms = int((time.time() - t0) * 1000)
    ans = r.get("text") or r.get("answer") or json.dumps(r)[:200]
    line = f"{ms:6d} ms  {text!r} -> {ans!r} [{r.get('source', '')}]"
    if key:
        time.sleep(2.5)
        v = system(CHECK).get(key)
        ok = (v == want) if want is not None else (v != before.get(key))
        line += f"  | other phone {key}={v} {'OK' if ok else 'MISMATCH'}"
    print(line, flush=True)
    time.sleep(6)
