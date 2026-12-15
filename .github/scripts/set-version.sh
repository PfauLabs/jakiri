#!/bin/sh
set -eu

version="$1"
python3 - "$version" <<'PY'
import re, sys
from pathlib import Path

version = sys.argv[1]
gp = Path("gradle.properties")
gp.write_text(re.sub(r'^version=.*$', f'version={version}', gp.read_text(encoding="utf-8"), flags=re.M), encoding="utf-8")

rm = Path("README.md")
rm.write_text(re.sub(r'id\("io\.github\.onemorelint\.jakiri"\) version "[^"]+"',
                     f'id("io.github.onemorelint.jakiri") version "{version}"',
                     rm.read_text(encoding="utf-8")), encoding="utf-8")
PY
