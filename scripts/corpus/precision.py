#!/usr/bin/env python3
"""Compute per-rule precision and 95% Wilson score intervals from labels.tsv and heldout/labels.tsv.

The two sets are never added up: the rules were tuned on the corpus, so its figures flatter them. The held-out
repositories were first analyzed by a build that was frozen before it saw them, and are labeled as that build
reported them."""
from __future__ import annotations

import csv
import math
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent
LABELS_PATH = ROOT / "labels.tsv"
HELDOUT_PATH = ROOT / "heldout" / "labels.tsv"
OUT_PATH = ROOT / "results/precision.md"
Z = 1.959963984540054
SLOP_MIN_PRECISION = 0.80
SLOP_MIN_LABELED = 30


def wilson(tp: int, n: int) -> tuple[float, float]:
    if n == 0:
        return 0.0, 0.0
    p = tp / n
    denom = 1.0 + (Z * Z) / n
    center = (p + (Z * Z) / (2.0 * n)) / denom
    margin = (Z * math.sqrt((p * (1.0 - p) + (Z * Z) / (4.0 * n)) / n)) / denom
    return max(0.0, center - margin), min(1.0, center + margin)


def table(labels_path: Path) -> list[str]:
    stats: dict[str, dict[str, int]] = defaultdict(lambda: {"TP": 0, "FP": 0, "unsure": 0, "unlabeled": 0})
    repos_by_rule: dict[str, set[str]] = defaultdict(set)

    with labels_path.open(encoding="utf-8") as fh:
        for row in csv.DictReader(fh, delimiter="\t"):
            rule = row["rule"]
            label = row["label"].strip()
            if label in ("TP", "FP", "unsure"):
                stats[rule][label] += 1
                if label in ("TP", "FP"):
                    repos_by_rule[rule].add(row["repo"])
            else:
                stats[rule]["unlabeled"] += 1

    lines = [
        "| Rule | TP | FP | Unsure | Unlabeled | Precision | 95% Wilson CI | Repos | Slop-ready? |",
        "|---|---:|---:|---:|---:|---:|---|---:|---|",
    ]
    for rule in sorted(stats):
        s = stats[rule]
        n = s["TP"] + s["FP"]
        prec = s["TP"] / n if n else 0.0
        lo, hi = wilson(s["TP"], n)
        repo_cnt = len(repos_by_rule[rule])
        ready = "yes" if n >= SLOP_MIN_LABELED and prec >= SLOP_MIN_PRECISION and repo_cnt >= 3 else "no"
        lines.append(
            f"| `{rule}` | {s['TP']} | {s['FP']} | {s['unsure']} | {s['unlabeled']} "
            f"| {prec:.2f} | [{lo:.2f}, {hi:.2f}] | {repo_cnt} | {ready} |"
        )
    return lines


def main() -> int:
    if not LABELS_PATH.exists():
        print("No labels.tsv found.")
        return 1

    lines = ["# jakiri Corpus Precision", "", *table(LABELS_PATH)]
    if HELDOUT_PATH.exists():
        lines += [
            "",
            "## Held-out repositories",
            "",
            "Never seen before the build was frozen; labels are for what that build reported.",
            "",
            *table(HELDOUT_PATH),
        ]

    OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    OUT_PATH.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
