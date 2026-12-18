#!/usr/bin/env python3
"""Génère catalog.json : toutes les apps Android publiées en release GitHub.

Pour chaque dépôt de ClawFabriceH92 qui porte un APK en release, télécharge
l'APK (mis en cache par asset id), lit son manifeste avec aapt2 (package,
versionName, libellé) et écrit un catalogue JSON servi par raw.githubusercontent.

Usage : python3 tools/gen_catalog.py [--no-push]
"""
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path

OWNER = "ClawFabriceH92"
REPO = "appupdater"
ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "catalog.json"
CACHE = Path("/root/.cache/apps-catalog")
CACHE.mkdir(parents=True, exist_ok=True)
META_FILE = CACHE / "meta.json"
AAPT2 = "/opt/android-sdk/build-tools/35.0.0/aapt2"


def gh(*args: str) -> str:
    r = subprocess.run(["gh", "api", *args], capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(f"gh api {' '.join(args)}: {r.stderr.strip()}")
    return r.stdout


def pick_apk(releases: list) -> tuple[dict, dict] | None:
    """Release la plus récente (hors brouillon) portant un APK non debug."""
    ordered = sorted(releases, key=lambda r: r.get("published_at") or "", reverse=True)
    fallback = None
    for rel in ordered:
        if rel.get("draft"):
            continue
        assets = [a for a in rel.get("assets", []) if a.get("name", "").endswith(".apk")]
        if not assets:
            continue
        signed = [a for a in assets if "debug" not in a["name"].lower()]
        if signed:
            return rel, signed[0]
        if fallback is None:
            fallback = (rel, assets[0])
    return fallback


def badging(apk: Path) -> dict | None:
    r = subprocess.run([AAPT2, "dump", "badging", str(apk)], capture_output=True, text=True)
    if r.returncode != 0:
        return None
    info = {}
    for line in r.stdout.splitlines():
        if line.startswith("package:"):
            for part in line.split():
                if part.startswith("name="):
                    info["packageName"] = part[5:].strip("'\"")
                elif part.startswith("versionName="):
                    info["version"] = part[12:].strip("'\"")
    m = [l for l in r.stdout.splitlines() if l.startswith("application-label:")]
    if m:
        info["label"] = m[0].split(":", 1)[1].strip().strip("'\"")
    return info if info.get("packageName") and info.get("version") else None


def main() -> int:
    push = "--no-push" not in sys.argv
    meta = json.loads(META_FILE.read_text()) if META_FILE.exists() else {}
    repos = json.loads(gh(f"users/{OWNER}/repos?per_page=100"))
    apps = []
    for repo in sorted(repos, key=lambda r: r["name"].lower()):
        name = repo["name"]
        if repo.get("archived") or repo.get("fork"):
            continue
        try:
            releases = json.loads(gh(f"repos/{OWNER}/{name}/releases?per_page=10"))
        except RuntimeError as e:
            print(f"! {name}: {e}")
            continue
        if not isinstance(releases, list):
            continue
        picked = pick_apk(releases)
        if not picked:
            continue
        rel, asset = picked
        key = str(asset["id"])
        cached = CACHE / f"{key}.apk"
        if key in meta and cached.exists() and cached.stat().st_size == asset["size"]:
            info = meta[key]
        else:
            print(f"+ {name}: téléchargement {asset['name']} ({asset['size'] // 1024} Ko)")
            tmp = cached.with_suffix(".part")
            url = asset["browser_download_url"]
            dl = subprocess.run(
                ["curl", "-sSL", "--retry", "3", "--retry-delay", "2", "-o", str(tmp), url],
                capture_output=True, text=True,
            )
            if dl.returncode != 0 or not tmp.exists() or tmp.stat().st_size != asset["size"]:
                size = tmp.stat().st_size if tmp.exists() else 0
                print(f"! {name}: téléchargement incomplet ({size}/{asset['size']}) {dl.stderr.strip()}")
                tmp.unlink(missing_ok=True)
                continue
            tmp.rename(cached)
            info = badging(cached)
            if not info:
                print(f"! {name}: manifeste illisible ({asset['name']})")
                cached.unlink(missing_ok=True)
                continue
            info["sha256"] = hashlib.sha256(cached.read_bytes()).hexdigest()
            meta[key] = info
        label = info.get("label") or name
        apps.append({
            "repo": f"{OWNER}/{name}",
            "name": name,
            "label": label,
            "packageName": info["packageName"],
            "version": info["version"],
            "tag": rel["tag_name"],
            "apkName": asset["name"],
            "apkUrl": asset["browser_download_url"],
            "sizeBytes": asset["size"],
            "sha256": info["sha256"],
            "publishedAt": rel.get("published_at") or "",
        })
        print(f"  = {label} ({info['packageName']}) v{info['version']} [{name}]")

    apps.sort(key=lambda a: a["label"].lower())
    catalog = {
        "generatedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "apps": apps,
    }
    META_FILE.write_text(json.dumps(meta, ensure_ascii=False, indent=2) + "\n")

    # Ne réécrit le fichier que si la liste change vraiment (generatedAt seul ne
    # justifie pas un commit quotidien).
    unchanged = False
    if OUT.exists():
        try:
            old = json.loads(OUT.read_text())
            unchanged = old.get("apps") == apps
        except Exception:
            unchanged = False
    if unchanged:
        print(f"{len(apps)} app(s) — catalogue inchangé")
        return 0

    OUT.write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + "\n")
    print(f"{len(apps)} app(s) -> {OUT}")

    if push:
        subprocess.run(["git", "-C", str(ROOT), "add", "catalog.json"], check=True)
        diff = subprocess.run(["git", "-C", str(ROOT), "diff", "--cached", "--quiet"])
        if diff.returncode != 0:
            subprocess.run(
                ["git", "-C", str(ROOT), "commit", "-q", "-m",
                 f"catalogue : {len(apps)} apps ({catalog['generatedAt']})"],
                check=True,
            )
            subprocess.run(["git", "-C", str(ROOT), "push", "-q", "origin", "HEAD:main"], check=True)
            print("catalogue poussé")
        else:
            print("catalogue inchangé")
    return 0


if __name__ == "__main__":
    sys.exit(main())
