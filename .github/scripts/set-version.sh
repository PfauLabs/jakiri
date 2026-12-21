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
text = rm.read_text(encoding="utf-8")
text = re.sub(r'id\("io\.pfaulabs\.jakiri"\) version "[^"]+"',
              f'id("io.pfaulabs.jakiri") version "{version}"',
              text)
text = re.sub(r'(io\.pfaulabs:jakiri-maven4?-plugin:)[^:\s`"]+',
              rf'\g<1>{version}',
              text)
text = re.sub(r'(<artifactId>jakiri-maven4?-plugin</artifactId>(?:\s*<!--.*?-->)*\s*<version>)[^<]+(</version>)',
              rf'\g<1>{version}\g<2>',
              text)
rm.write_text(text, encoding="utf-8")
PY
