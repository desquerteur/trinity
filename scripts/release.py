#!/usr/bin/env python3
"""Publish a signed Trinity APK as a GitHub release, including the in-app updater manifest.

usage: GH_TOKEN=... python scripts/release.py <apk> <versionName> <versionCode> <notes.md> [--stable]

Uploads three assets:
  trinity-<versionName>.apk         the signed APK
  trinity-<versionName>.apk.sha256  checksum (sha256sum format)
  update.json                       read by the in-app updater (versionCode, sha256, size, apk name)

GitHub Actions are blocked on desquerteur (billing), so releases are made from lexivers.
"""
import hashlib
import json
import os
import sys
import urllib.request

REPO = os.environ.get("TRINITY_REPO", "desquerteur/trinity")


def api(method, url, token, data=None, ctype="application/json"):
    req = urllib.request.Request(url, data=data, method=method, headers={
        "Authorization": f"Bearer {token}",
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "Content-Type": ctype,
    })
    with urllib.request.urlopen(req) as r:
        body = r.read()
        return json.loads(body) if body else {}


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    if len(args) != 4:
        sys.exit(__doc__)
    apk, name, code, notes_file = args
    stable = "--stable" in sys.argv
    token = os.environ["GH_TOKEN"]
    data = open(apk, "rb").read()
    sha = hashlib.sha256(data).hexdigest()
    asset = f"trinity-{name}.apk"
    manifest = {"versionCode": int(code), "versionName": name, "apk": asset, "sha256": sha, "size": len(data), "minSdk": 26}
    notes = open(notes_file, encoding="utf-8").read().strip()
    notes += f"\n\nSHA-256 (`{asset}`): `{sha}`"

    rel = api("POST", f"https://api.github.com/repos/{REPO}/releases", token, json.dumps({
        "tag_name": f"v{name}", "target_commitish": "main", "name": f"Trinity {name}",
        "body": notes, "prerelease": not stable,
    }).encode())
    up = rel["upload_url"].split("{")[0]
    api("POST", f"{up}?name={asset}", token, data, "application/vnd.android.package-archive")
    api("POST", f"{up}?name={asset}.sha256", token, f"{sha}  {asset}\n".encode(), "text/plain")
    api("POST", f"{up}?name=update.json", token, json.dumps(manifest, indent=2).encode(), "application/json")
    print(rel["html_url"])
    print(json.dumps(manifest))


if __name__ == "__main__":
    main()
