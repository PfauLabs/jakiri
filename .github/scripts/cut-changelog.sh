#!/bin/sh
set -eu

version="$1"
date_str="$(date -u +%Y-%m-%d)"

if ! grep -q '^## \[Unreleased\]' CHANGELOG.md; then
    echo "CHANGELOG.md is missing ## [Unreleased]" >&2
    exit 1
fi

python3 - "$version" "$date_str" <<'PY'
import sys
from pathlib import Path

version, date_str = sys.argv[1], sys.argv[2]
p = Path("CHANGELOG.md")
text = p.read_text(encoding="utf-8")
marker = "## [Unreleased]\n"
idx = text.index(marker)
after = text[idx + len(marker):]
next_sec = after.find("\n## [")
body = after if next_sec < 0 else after[:next_sec]
if not body.strip():
    raise SystemExit("CHANGELOG.md [Unreleased] section is empty")
updated = text[:idx] + f"## [Unreleased]\n\n## [{version}] - {date_str}\n" + after
p.write_text(updated, encoding="utf-8")
PY
