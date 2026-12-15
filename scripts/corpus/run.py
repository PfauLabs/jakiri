#!/usr/bin/env python3
"""Run jakiri against every repository in scripts/corpus/manifest.tsv."""
from __future__ import annotations

import argparse
import csv
import json
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent
REPO_ROOT = ROOT.parent.parent
WORK_DIR = ROOT / "work"
RESULTS_DIR = ROOT / "results"
RAW_DIR = RESULTS_DIR / "raw"


def count_java_kloc(repo_dir: Path) -> tuple[float, float]:
    prod_lines = 0
    test_lines = 0
    for path in repo_dir.rglob("*.java"):
        parts = set(path.parts)
        if ".git" in parts or "build" in parts or ".gradle" in parts:
            continue
        try:
            text = path.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        lines = sum(1 for ln in text.splitlines() if ln.strip() and not ln.strip().startswith("//"))
        s = str(path).replace("\\", "/")
        if "/src/test/" in s or "/src/androidTest/" in s or "/src/integrationTest/" in s:
            test_lines += lines
        else:
            prod_lines += lines
    return round(prod_lines / 1000.0, 2), round(test_lines / 1000.0, 2)


def fetch_repo(name: str, url: str, commit: str) -> Path:
    dest = WORK_DIR / name
    if dest.exists():
        cur = subprocess.run(["git", "-C", str(dest), "rev-parse", "HEAD"], capture_output=True, text=True)
        if cur.returncode == 0 and cur.stdout.strip().startswith(commit):
            return dest
        shutil.rmtree(dest)
    dest.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["git", "init", str(dest)], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    subprocess.run(["git", "-C", str(dest), "remote", "add", "origin", url], check=True)
    subprocess.run(["git", "-C", str(dest), "fetch", "--depth", "1", "origin", commit], check=True)
    subprocess.run(["git", "-C", str(dest), "checkout", "--detach", "FETCH_HEAD"], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return dest


def scrubbed_env(java_major: str | None = None) -> dict[str, str]:
    keep = ("PATH", "HOME", "USER", "TMPDIR", "JAVA_HOME", "LANG", "LC_ALL")
    env = {k: v for k, v in os.environ.items() if k in keep}
    if java_major:
        # Resolve requested JDK via macOS java_home or standard JVM dirs
        try:
            jh = subprocess.check_output(
                ["/usr/libexec/java_home", "-v", java_major], text=True, stderr=subprocess.DEVNULL
            ).strip()
            if jh:
                env["JAVA_HOME"] = jh
                env["PATH"] = f"{jh}/bin:" + env.get("PATH", "")
        except (OSError, subprocess.CalledProcessError):
            pass
    return env


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest", default=str(ROOT / "manifest.tsv"))
    parser.add_argument("--only", help="Comma-separated repo names to run")
    parser.add_argument("--skip-build", action="store_true")
    parser.add_argument("--timeout", type=int, default=180, help="Per-repo timeout in seconds")
    args = parser.parse_args()

    if not args.skip_build:
        subprocess.run(["./gradlew", ":cli:installDist", "--no-daemon"], cwd=REPO_ROOT, check=True)

    jakiri_bin = REPO_ROOT / "cli/build/install/jakiri/bin/jakiri"
    if not jakiri_bin.exists():
        print(f"Missing {jakiri_bin}", file=sys.stderr)
        return 2

    only_set = set(args.only.split(",")) if args.only else None
    RAW_DIR.mkdir(parents=True, exist_ok=True)

    with open(args.manifest, encoding="utf-8") as fh:
        rows = list(csv.DictReader(fh, delimiter="\t"))

    for row in rows:
        name = row["name"].strip()
        if not name or name.startswith("#"):
            continue
        if only_set and name not in only_set:
            continue
        print(f"==> {name} ({row['kind']})", flush=True)
        try:
            repo_dir = Path(row["url"]) if os.path.isdir(row["url"]) else fetch_repo(name, row["url"], row["commit"])
        except subprocess.CalledProcessError as exc:
            print(f"  fetch failed: {exc}", file=sys.stderr)
            continue

        prod_kloc, test_kloc = count_java_kloc(repo_dir)
        cmd = [str(jakiri_bin), "check", str(repo_dir), "--format", "json", "--profile", "all"]
        if row.get("exclude"):
            cmd.extend(["--exclude", row["exclude"]])

        t0 = time.monotonic()
        try:
            proc = subprocess.run(
                cmd, capture_output=True, text=True,
                env=scrubbed_env((row.get("java") or "").strip() or None),
                timeout=args.timeout,
            )
            returncode = proc.returncode
            stdout = proc.stdout
            stderr = proc.stderr
        except subprocess.TimeoutExpired as exc:
            returncode = 124
            stdout = ""
            stderr = f"timeout after {args.timeout}s\n" + (exc.stderr.decode("utf-8", "ignore") if isinstance(exc.stderr, bytes) else (exc.stderr or ""))
        elapsed = round(time.monotonic() - t0, 2)

        raw_out = RAW_DIR / f"{name}.json"
        if returncode in (0, 1) and stdout.strip().startswith("{"):
            raw_out.write_text(stdout, encoding="utf-8")
            parsed = json.loads(stdout)
            count = parsed.get("count", 0)
        else:
            count = -1
            (RAW_DIR / f"{name}.stderr").write_text(stderr, encoding="utf-8")

        meta = {
            "name": name,
            "kind": row["kind"],
            "commit": row["commit"],
            "exit_code": returncode,
            "seconds": elapsed,
            "prod_kloc": prod_kloc,
            "test_kloc": test_kloc,
            "count": count,
        }
        (RAW_DIR / f"{name}.meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
        print(f"  exit={returncode} findings={count} prod_kloc={prod_kloc} time={elapsed}s", flush=True)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
