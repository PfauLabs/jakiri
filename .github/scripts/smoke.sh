#!/bin/sh
set -eu

tarball="$1"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/jakiri-smoke.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT

tar -xzf "$tarball" -C "$tmp"
dir="$(find "$tmp" -mindepth 1 -maxdepth 1 -type d -name 'jakiri-*' | head -n 1)"
mkdir -p "$tmp/bin"
ln -s "$dir/bin/jakiri" "$tmp/bin/jakiri"

java_home="$(java -XshowSettings:properties -version 2>&1 | awk -F'= ' '/java.home/{print $2; exit}')"
out="$(env -i PATH="/usr/bin:/bin" HOME="$tmp/home" JAVA_HOME="$java_home" "$tmp/bin/jakiri" --version)"
case "$out" in
    jakiri\ *) ;;
    *) echo "unexpected --version output: $out" >&2; exit 1 ;;
esac
echo "smoke OK: $out"
