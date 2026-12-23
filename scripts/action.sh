#!/usr/bin/env bash
#
# The GitHub Action (action.yml): runs the jakiri Gradle plugin if the build applies it, and otherwise downloads the
# jakiri release that this checkout belongs to.
set -euo pipefail

fail() {
    echo "::error::$*"
    exit 2
}

case "$INPUT_FAIL_ON_FINDINGS" in
    true | false) ;;
    *) fail "fail-on-findings must be true or false, got '$INPUT_FAIL_ON_FINDINGS'." ;;
esac

# Both kinds of `check` take a format, print the report, and return 0 (no findings), 1 (findings) or 2 (error).
if grep -Eqs "^[^/]*[\"']io\.pfaulabs\.jakiri[\"']" "$INPUT_PATH/settings.gradle" "$INPUT_PATH/settings.gradle.kts"; then
    echo "Running the jakiri Gradle plugin of this build."
    args=(:jakiriCheck)
    profile_flag=--rule-profile
    # Gradle resolves files against the build, the action against the repository.
    if [ -n "$INPUT_BASELINE" ]; then
        INPUT_BASELINE="$(cd "$(dirname "$INPUT_BASELINE")" && pwd)/$(basename "$INPUT_BASELINE")"
        [ "$RUNNER_OS" != Windows ] || INPUT_BASELINE=$(cygpath -m "$INPUT_BASELINE")
    fi
    check() {
        local out="$RUNNER_TEMP/jakiri-report" log="$RUNNER_TEMP/jakiri-gradle.log" code=0
        rm -f "$out"
        (
            cd "$INPUT_PATH"
            gradle=(gradle)
            [ ! -f gradlew ] || gradle=(sh ./gradlew)
            "${gradle[@]}" -q --console=plain "${args[@]}" --format "$1" --output "$out"
        ) >"$log" 2>&1 || code=$?
        # Gradle fails the same way for findings and for errors, but only findings leave a report.
        if [ -s "$out" ]; then
            cat "$out"
            [ "$code" -eq 0 ] || return 1
        else
            cat "$log" >&2
            [ "$code" -eq 0 ] || return 2
        fi
    }
else
    # The release workflow stamps the version, so a tag of this repository runs the release of that tag.
    version=$(sed -n 's/^version=//p' "$GITHUB_ACTION_PATH/gradle.properties")
    name="jakiri-$version"
    archive="$name.tar.gz"
    dir="$RUNNER_TEMP/jakiri-$version"
    if [ ! -d "$dir" ]; then
        download=$(mktemp -d "$RUNNER_TEMP/jakiri.XXXXXX")
        # No `|| fail` after the subshell: it would turn `set -e` off inside, and with it the checksum.
        (
            cd "$download"
            for file in "$archive" SHA256SUMS.txt; do
                curl -fsSL --retry 3 -O "https://github.com/PfauLabs/jakiri/releases/download/v$version/$file"
            done
            # macOS may lack `sha256sum`, and Git Bash on Windows lacks `shasum`.
            sha256=$(command -v sha256sum || echo "shasum -a 256")
            grep " [ *]$archive\$" SHA256SUMS.txt | $sha256 -c -
            tar -xzf "$archive"
        )
        mv "$download" "$dir"
    fi
    linter="$dir/$name/bin/jakiri"
    [ "$RUNNER_OS" != Windows ] || linter="$linter.bat"

    args=(--color never)
    profile_flag=--profile
    check() {
        "$linter" check "$INPUT_PATH" "${args[@]}" --format "$1"
    }
fi
[ -z "$INPUT_PROFILE" ] || args+=("$profile_flag" "$INPUT_PROFILE")
[ -z "$INPUT_ONLY" ] || args+=(--only "$INPUT_ONLY")
[ -z "$INPUT_IGNORE" ] || args+=(--ignore "$INPUT_IGNORE")
[ -z "$INPUT_BASELINE" ] || args+=(--baseline "$INPUT_BASELINE")

# jakiri reports paths relative to the project, GitHub wants them relative to the repository.
prefix=${INPUT_PATH#./}
prefix=${prefix%/}/
[ "$prefix" != ./ ] || prefix=

if [ -n "$INPUT_SARIF" ]; then
    mkdir -p "$(dirname "$INPUT_SARIF")"
    status=0
    report=$(check sarif) || status=$?
    [ "$status" -le 1 ] || exit "$status"
    PREFIX=${prefix// /%20} awk '
        /^ *"uri": "/ && !/"uri": "file:/ { i = index($0, ": \""); $0 = substr($0, 1, i + 2) ENVIRON["PREFIX"] substr($0, i + 3) }
        { print }
    ' <<<"$report" >"$INPUT_SARIF"
fi

status=0
report=$(check text) || status=$?
printf '%s\n' "$report"
PREFIX=$prefix awk '
    function escape(text) { gsub(/%/, "%25", text); gsub(/\r/, "", text); return text }
    function property(text) { text = escape(text); gsub(/:/, "%3A", text); gsub(/,/, "%2C", text); return text }
    /^(error|warning)\[[a-z-]+\]: / {
        level = $0; sub(/\[.*/, "", level)
        rule = $0; sub(/^[a-z]+\[/, "", rule); sub(/\].*/, "", rule)
        message = $0; sub(/^[^ ]+ /, "", message)
        next
    }
    level && /^ *--> / {
        at = $0; sub(/^ *--> /, "", at)
        n = split(at, parts, ":")
        file = substr(at, 1, length(at) - length(parts[n - 1]) - length(parts[n]) - 2)
        printf "::%s file=%s,line=%s,col=%s,title=jakiri %s::%s\n", level, property(ENVIRON["PREFIX"] file),
            parts[n - 1], parts[n] + 0, rule, escape(message)
        level = ""
    }
' <<<"$report"

[ "$status" -ne 1 ] || [ "$INPUT_FAIL_ON_FINDINGS" = true ] || status=0
exit "$status"
