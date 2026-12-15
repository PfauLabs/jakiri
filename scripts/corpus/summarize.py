#!/usr/bin/env python3
"""Summarize corpus findings per repository and per kind (normalized per prod KLOC)."""
from __future__ import annotations

import json
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent
RAW_DIR = ROOT / "results/raw"
OUT_PATH = ROOT / "results/summary.md"


def main() -> int:
    metas = []
    for p in sorted(RAW_DIR.glob("*.meta.json")):
        metas.append(json.loads(p.read_text(encoding="utf-8")))

    by_kind: dict[str, dict[str, float]] = defaultdict(lambda: {"repos": 0, "kloc": 0.0, "findings": 0})
    lines = [
        "# jakiri Corpus Summary",
        "",
        "| Repo | Kind | Exit | Prod KLOC | Findings | Findings/KLOC | Seconds |",
        "|---|---|---:|---:|---:|---:|---:|",
    ]
    for m in metas:
        kloc = m["prod_kloc"]
        cnt = m["count"]
        rate = f"{(cnt / kloc):.2f}" if cnt >= 0 and kloc > 0 else "-"
        lines.append(
            f"| {m['name']} | {m['kind']} | {m['exit_code']} | {kloc:.2f} | {cnt} | {rate} | {m['seconds']:.2f} |"
        )
        if m["exit_code"] in (0, 1):
            bk = by_kind[m["kind"]]
            bk["repos"] += 1
            bk["kloc"] += kloc
            bk["findings"] += max(0, cnt)

    lines.extend(["", "## By Kind", "", "| Kind | Repos | Prod KLOC | Findings | Findings/KLOC |", "|---|---:|---:|---:|---:|"])
    for kind in sorted(by_kind):
        bk = by_kind[kind]
        rate = f"{(bk['findings'] / bk['kloc']):.2f}" if bk["kloc"] > 0 else "-"
        lines.append(f"| {kind} | {int(bk['repos'])} | {bk['kloc']:.2f} | {int(bk['findings'])} | {rate} |")

    OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    OUT_PATH.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
