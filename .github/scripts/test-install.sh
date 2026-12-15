#!/bin/sh
set -eu

tarball="$1"
abs_tar="$(cd "$(dirname "$tarball")" && pwd)/$(basename "$tarball")"
archive="$(basename "$abs_tar")"
version="${archive#jakiri-}"
version="${version%.tar.gz}"

tmp="$(mktemp -d "${TMPDIR:-/tmp}/jakiri-test-install.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT

mirror="$tmp/releases/download/v${version}"
mkdir -p "$mirror" "$tmp/install" "$tmp/bin"
cp "$abs_tar" "$mirror/$archive"
if command -v sha256sum >/dev/null 2>&1; then
    (cd "$mirror" && sha256sum "$archive" > SHA256SUMS.txt)
else
    (cd "$mirror" && shasum -a 256 "$archive" > SHA256SUMS.txt)
fi

JAKIRI_VERSION="$version" \
JAKIRI_RELEASES_URL="file://$tmp/releases" \
JAKIRI_INSTALL_DIR="$tmp/install" \
JAKIRI_BIN_DIR="$tmp/bin" \
sh install.sh

"$tmp/bin/jakiri" --version | grep -q "jakiri $version"
test -f "$tmp/install/$version/.jakiri-install"
echo "install.sh test OK: $version"
