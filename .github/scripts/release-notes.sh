#!/bin/sh
set -eu

version="$1"
python3 - "$version" <<'PY'
import sys
from pathlib import Path

version = sys.argv[1]
text = Path("CHANGELOG.md").read_text(encoding="utf-8")
header = f"## [{version}]"
idx = text.index(header)
start = text.index("\n", idx) + 1
end = text.find("\n## [", start)
body = text[start:] if end < 0 else text[start:end]
print(body.strip())
PY
