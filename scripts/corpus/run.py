#!/usr/bin/env python3
"""Run jakiri against every repository in scripts/corpus/manifest.tsv."""
from __future__ import annotations

import argparse
import csv
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent
REPO_ROOT = ROOT.parent.parent
WORK_DIR = ROOT / "work"
TOOLS_DIR = WORK_DIR / ".tools"
RESULTS_DIR = ROOT / "results"
RAW_DIR = RESULTS_DIR / "raw"

DEFAULT_MAVEN_VERSION = "3.9.16"
DEFAULT_MAVEN_URL = (
    f"https://archive.apache.org/dist/maven/maven-3/{DEFAULT_MAVEN_VERSION}"
    f"/binaries/apache-maven-{DEFAULT_MAVEN_VERSION}-bin.tar.gz"
)
GRADLE_MARKERS = ("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts")


def read_jakiri_version() -> str:
    text = (REPO_ROOT / "gradle.properties").read_text(encoding="utf-8")
    m = re.search(r"^version\s*=\s*(.+)$", text, flags=re.M)
    if not m:
        raise RuntimeError("Could not read version from gradle.properties")
    return m.group(1).strip()


def count_java_kloc(repo_dir: Path) -> float:
    prod_lines = 0
    for path in repo_dir.rglob("*.java"):
        parts = set(path.parts)
        if ".git" in parts or "build" in parts or ".gradle" in parts or "target" in parts:
            continue
        s = str(path).replace("\\", "/")
        if "/src/test/" in s or "/src/androidTest/" in s or "/src/integrationTest/" in s:
            continue
        try:
            text = path.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        prod_lines += sum(1 for ln in text.splitlines() if ln.strip() and not ln.strip().startswith("//"))
    return round(prod_lines / 1000.0, 2)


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


def detect_build(repo_dir: Path, declared: str) -> str:
    if declared:
        return declared
    if any((repo_dir / marker).is_file() for marker in GRADLE_MARKERS):
        return "gradle"
    if (repo_dir / "pom.xml").is_file():
        return "maven"
    return "gradle"


def ensure_maven_binary(repo_dir: Path, explicit_mvn: str | None) -> str:
    if explicit_mvn:
        return explicit_mvn
    mvnw = repo_dir / "mvnw"
    if mvnw.is_file() and os.access(mvnw, os.X_OK):
        return str(mvnw)
    which = shutil.which("mvn")
    if which:
        return which
    cached = TOOLS_DIR / f"apache-maven-{DEFAULT_MAVEN_VERSION}" / "bin" / "mvn"
    if cached.is_file():
        return str(cached)
    TOOLS_DIR.mkdir(parents=True, exist_ok=True)
    archive = TOOLS_DIR / f"apache-maven-{DEFAULT_MAVEN_VERSION}-bin.tar.gz"
    print(f"  downloading Apache Maven {DEFAULT_MAVEN_VERSION} -> {TOOLS_DIR}", flush=True)
    subprocess.run(["curl", "-fsSL", "-o", str(archive), DEFAULT_MAVEN_URL], check=True)
    with tarfile.open(archive, "r:gz") as tf:
        tf.extractall(TOOLS_DIR, filter="data")
    archive.unlink(missing_ok=True)
    return str(cached)


def scrubbed_env(java_major: str | None = None, maven_heap: str | None = None) -> dict[str, str]:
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
    if maven_heap:
        env["MAVEN_OPTS"] = f"-Xmx{maven_heap}"
    return env


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest", default=str(ROOT / "manifest.tsv"))
    parser.add_argument("--only", help="Comma-separated repo names to run")
    parser.add_argument("--skip-build", action="store_true")
    parser.add_argument("--mvn", help="Explicit path to mvn binary for Maven repos")
    parser.add_argument("--maven-heap", default="6g", help="MAVEN_OPTS -Xmx value for Maven repos (default: 6g)")
    parser.add_argument("--timeout", type=int, default=300, help="Per-repo timeout in seconds")
    args = parser.parse_args()

    only_set = set(args.only.split(",")) if args.only else None
    RAW_DIR.mkdir(parents=True, exist_ok=True)

    with open(args.manifest, encoding="utf-8") as fh:
        rows = [
            row for row in csv.DictReader(fh, delimiter="\t")
            if row["name"].strip() and not row["name"].strip().startswith("#")
            and (only_set is None or row["name"].strip() in only_set)
        ]

    jakiri_version = read_jakiri_version()
    need_gradle_cli = any((row.get("build") or "").strip() in ("", "gradle") for row in rows)
    need_maven3 = any((row.get("build") or "").strip() in ("", "maven") for row in rows)
    need_maven4 = any((row.get("build") or "").strip() == "maven4" for row in rows)

    if not args.skip_build:
        gradle_tasks = []
        if need_gradle_cli:
            gradle_tasks.append(":cli:installDist")
        if need_maven3:
            gradle_tasks.append(":jakiri-maven-plugin:publishToMavenLocal")
        if need_maven4:
            gradle_tasks.append(":jakiri-maven4-plugin:publishToMavenLocal")
        if gradle_tasks:
            subprocess.run(["./gradlew", *gradle_tasks, "--no-daemon"], cwd=REPO_ROOT, check=True)

    jakiri_bin = REPO_ROOT / "cli/build/install/jakiri/bin/jakiri"

    for row in rows:
        name = row["name"].strip()
        print(f"==> {name} ({row['kind']})", flush=True)
        try:
            repo_dir = Path(row["url"]) if os.path.isdir(row["url"]) else fetch_repo(name, row["url"], row["commit"])
        except subprocess.CalledProcessError as exc:
            print(f"  fetch failed: {exc}", file=sys.stderr)
            continue

        build = detect_build(repo_dir, (row.get("build") or "").strip())
        prod_kloc = count_java_kloc(repo_dir)
        raw_out = RAW_DIR / f"{name}.json"
        java_major = (row.get("java") or "").strip() or None

        t0 = time.monotonic()
        pre_cmd = (row.get("pre_cmd") or "").strip()
        if build in ("maven", "maven4"):
            mvn_bin = ensure_maven_binary(repo_dir, args.mvn)
            artifact = "jakiri-maven4-plugin" if build == "maven4" else "jakiri-maven-plugin"
            raw_out.unlink(missing_ok=True)
            env = scrubbed_env(java_major, maven_heap=args.maven_heap)
            if pre_cmd:
                resolved_pre = pre_cmd.replace("$MVN", mvn_bin)
                pre_proc = subprocess.run(
                    resolved_pre,
                    shell=True,
                    capture_output=True,
                    text=True,
                    env=env,
                    cwd=repo_dir,
                    timeout=args.timeout,
                )
                if pre_proc.returncode != 0:
                    elapsed = round(time.monotonic() - t0, 2)
                    (RAW_DIR / f"{name}.stderr").write_text(
                        (pre_proc.stdout + "\n" + pre_proc.stderr).strip() + "\n", encoding="utf-8"
                    )
                    meta = {
                        "name": name,
                        "kind": row["kind"],
                        "build": build,
                        "commit": row["commit"],
                        "exit_code": pre_proc.returncode,
                        "seconds": elapsed,
                        "prod_kloc": prod_kloc,
                        "count": -1,
                    }
                    (RAW_DIR / f"{name}.meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
                    print(f"  pre_cmd failed exit={pre_proc.returncode} time={elapsed}s", flush=True)
                    continue
            cmd = [
                mvn_bin,
                "-B",
                f"io.pfaulabs:{artifact}:{jakiri_version}:check",
                "-Djakiri.format=json",
                f"-Djakiri.output={raw_out}",
                "-Djakiri.profile=all",
                "-Djakiri.failOnFindings=false",
            ]
            if row.get("exclude"):
                cmd.append(f"-Djakiri.exclude={row['exclude']}")
            cwd = repo_dir
        else:
            if not jakiri_bin.exists():
                print(f"Missing {jakiri_bin}", file=sys.stderr)
                return 2
            cmd = [str(jakiri_bin), "check", str(repo_dir), "--format", "json", "--profile", "all"]
            if row.get("exclude"):
                cmd.extend(["--exclude", row["exclude"]])
            env = scrubbed_env(java_major)
            cwd = None

        try:
            proc = subprocess.run(
                cmd, capture_output=True, text=True,
                env=env,
                cwd=cwd,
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

        if build in ("maven", "maven4"):
            if returncode == 0 and raw_out.is_file():
                parsed = json.loads(raw_out.read_text(encoding="utf-8"))
                count = parsed.get("count", 0)
                returncode = 1 if count > 0 else 0
            else:
                count = -1
                (RAW_DIR / f"{name}.stderr").write_text(
                    (stdout + "\n" + stderr).strip() + "\n", encoding="utf-8"
                )
        else:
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
            "build": build,
            "commit": row["commit"],
            "exit_code": returncode,
            "seconds": elapsed,
            "prod_kloc": prod_kloc,
            "count": count,
        }
        (RAW_DIR / f"{name}.meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
        print(f"  build={build} exit={returncode} findings={count} prod_kloc={prod_kloc} time={elapsed}s", flush=True)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
