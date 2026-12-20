#!/bin/sh
set -eu

REPO="${JAKIRI_REPO:-PfauLabs/jakiri}"
RELEASES_URL="${JAKIRI_RELEASES_URL:-https://github.com/$REPO/releases}"
INSTALL_DIR="${JAKIRI_INSTALL_DIR:-${HOME}/.local/share/jakiri}"
BIN_DIR="${JAKIRI_BIN_DIR:-${HOME}/.local/bin}"
VERSION="${JAKIRI_VERSION:-}"

case "$(uname -s 2>/dev/null || true)" in
    MINGW*|MSYS*|CYGWIN*)
        printf '%s\n' "jakiri: install.sh is for macOS and Linux; on Windows run: irm https://github.com/PfauLabs/jakiri/releases/latest/download/install.ps1 | iex" >&2
        exit 1
        ;;
esac

need_cmd() {
    if ! command -v "$1" >/dev/null 2>&1; then
        printf 'jakiri: required command `%s` not found\n' "$1" >&2
        exit 1
    fi
}

need_cmd curl
need_cmd tar

if command -v sha256sum >/dev/null 2>&1; then
    sha_cmd="sha256sum"
elif command -v shasum >/dev/null 2>&1; then
    sha_cmd="shasum -a 256"
else
    printf '%s\n' "jakiri: sha256sum or shasum is required to verify download integrity" >&2
    exit 1
fi

# Verify Java 21+ is available
java_bin=""
if [ -n "${JAKIRI_JAVA_HOME:-}" ]; then
    java_bin="$JAKIRI_JAVA_HOME/bin/java"
elif [ -n "${JAVA_HOME:-}" ]; then
    java_bin="$JAVA_HOME/bin/java"
else
    java_bin="$(command -v java 2>/dev/null || true)"
fi
if [ -z "$java_bin" ] || [ ! -x "$java_bin" ]; then
    printf '%s\n' "jakiri: Java 21 or newer is required; install JDK 21+ and retry" >&2
    exit 1
fi
major="$("$java_bin" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1)"
if [ -z "$major" ] || [ "$major" -lt 21 ]; then
    printf 'jakiri: Java 21 or newer is required (found Java %s at %s)\n' "${major:-unknown}" "$java_bin" >&2
    exit 1
fi

if [ -z "$VERSION" ]; then
    effective="$(curl -fsSLI -o /dev/null -w '%{url_effective}' "$RELEASES_URL/latest")"
    tag="${effective##*/}"
    VERSION="${tag#v}"
fi
VERSION="${VERSION#v}"
if [ -z "$VERSION" ]; then
    printf '%s\n' "jakiri: could not resolve latest release version" >&2
    exit 1
fi

archive="jakiri-${VERSION}.tar.gz"
base_url="$RELEASES_URL/download/v${VERSION}"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/jakiri-install.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT

curl -fsSL "$base_url/$archive" -o "$tmp/$archive"
curl -fsSL "$base_url/SHA256SUMS.txt" -o "$tmp/SHA256SUMS.txt"

expected="$(awk -v f="$archive" '$2 == f || $2 == ("*" f) { print $1; exit }' "$tmp/SHA256SUMS.txt")"
if [ -z "$expected" ]; then
    printf 'jakiri: %s not found in SHA256SUMS.txt\n' "$archive" >&2
    exit 1
fi
actual="$($sha_cmd "$tmp/$archive" | awk '{ print $1 }')"
if [ "$actual" != "$expected" ]; then
    printf 'jakiri: checksum mismatch for %s (expected %s, got %s)\n' "$archive" "$expected" "$actual" >&2
    exit 1
fi

target_dir="$INSTALL_DIR/$VERSION"
if [ -e "$target_dir" ] && [ ! -f "$target_dir/.jakiri-install" ]; then
    printf 'jakiri: refusing to overwrite unmanaged directory %s\n' "$target_dir" >&2
    exit 1
fi

mkdir -p "$INSTALL_DIR" "$BIN_DIR"
stage="$tmp/stage"
mkdir -p "$stage"
tar -xzf "$tmp/$archive" -C "$stage"
unpacked="$stage/jakiri-${VERSION}"
if [ ! -x "$unpacked/bin/jakiri" ]; then
    printf '%s\n' "jakiri: archive layout unexpected (missing bin/jakiri)" >&2
    exit 1
fi
touch "$unpacked/.jakiri-install"

rm -rf "$target_dir"
mv "$unpacked" "$target_dir"

link_path="$BIN_DIR/jakiri"
if [ -e "$link_path" ] && [ ! -L "$link_path" ]; then
    printf 'jakiri: refusing to overwrite non-symlink %s\n' "$link_path" >&2
    exit 1
fi
ln -sf "$target_dir/bin/jakiri" "$link_path"

# Clean older managed versions
for d in "$INSTALL_DIR"/*; do
    if [ -d "$d" ] && [ "$d" != "$target_dir" ] && [ -f "$d/.jakiri-install" ]; then
        rm -rf "$d"
    fi
done

"$link_path" --version
printf 'jakiri: installed to %s (linked at %s)\n' "$target_dir" "$link_path"
