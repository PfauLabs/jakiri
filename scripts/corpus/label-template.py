#!/usr/bin/env python3
"""Sync scripts/corpus/results/raw/*.json into scripts/corpus/labels.tsv."""
from __future__ import annotations

import csv
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent
RAW_DIR = ROOT / "results/raw"
LABELS_PATH = ROOT / "labels.tsv"
RETIRED_PATH = ROOT / "labels-retired.tsv"
FIELDS = ["fingerprint", "rule", "repo", "location", "label", "note"]


def load_tsv(path: Path) -> list[dict[str, str]]:
    if not path.exists():
        return []
    with path.open(encoding="utf-8") as fh:
        return list(csv.DictReader(fh, delimiter="\t"))


def save_tsv(path: Path, rows: list[dict[str, str]]) -> None:
    with path.open("w", encoding="utf-8", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=FIELDS, delimiter="\t")
        w.writeheader()
        for r in rows:
            w.writerow({k: r.get(k, "") for k in FIELDS})


def main() -> int:
    existing = load_tsv(LABELS_PATH)
    retired = load_tsv(RETIRED_PATH)

    by_fp = {(r["repo"], r["fingerprint"]): r for r in existing}
    by_loc = {(r["repo"], r["rule"], r["location"]): r for r in existing}

    current: list[dict[str, str]] = []
    seen_keys: set[tuple[str, str]] = set()

    for json_path in sorted(RAW_DIR.glob("*.json")):
        if json_path.name.endswith(".meta.json"):
            continue
        repo = json_path.stem
        data = json.loads(json_path.read_text(encoding="utf-8"))
        for f in data.get("findings", []):
            loc_obj = f.get("location") or {}
            loc = f"{loc_obj.get('file', '')}:{loc_obj.get('line', 0)}"
            fp = f["fingerprint"]
            rule = f["rule"]
            prev = by_fp.get((repo, fp)) or by_loc.get((repo, rule, loc))
            row = {
                "fingerprint": fp,
                "rule": rule,
                "repo": repo,
                "location": loc,
                "label": prev["label"] if prev else "",
                "note": prev["note"] if prev else "",
            }
            current.append(row)
            seen_keys.add((repo, fp))

    for old in existing:
        if (old["repo"], old["fingerprint"]) not in seen_keys and old.get("label"):
            retired.append(old)

    current.sort(key=lambda r: (r["rule"], r["fingerprint"], r["repo"], r["location"]))
    save_tsv(LABELS_PATH, current)
    if retired:
        save_tsv(RETIRED_PATH, retired)
    print(f"Synced {len(current)} active findings ({len(retired)} retired).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
