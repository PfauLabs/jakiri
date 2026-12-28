#!/usr/bin/env bash
#
# The GitHub Action (action.yml): runs jakiri through its Gradle or Maven plugin, or for a Gradle build that does not
# apply the plugin, downloads the jakiri release that this checkout belongs to.
set -euo pipefail

fail() {
    echo "::error::$*"
    exit 2
}

case "$INPUT_FAIL_ON_FINDINGS" in
    true | false) ;;
    *) fail "fail-on-findings must be true or false, got '$INPUT_FAIL_ON_FINDINGS'." ;;
esac

# The release workflow stamps the version, so a tag of this repository runs the release of that tag.
version=$(sed -n 's/^version=//p' "$GITHUB_ACTION_PATH/gradle.properties")

# Every `check` below takes a format, prints the report, and returns 0 (no findings), 1 (findings) or 2 (error).
tool=cli
pom_plugin=$(sed -n 's/.*<artifactId>\(jakiri-maven4*-plugin\)<.*/\1/p' "$INPUT_PATH/pom.xml" 2>/dev/null || true)
if grep -Eqs "^[^/]*[\"']io\.pfaulabs\.jakiri[\"']" "$INPUT_PATH/settings.gradle" "$INPUT_PATH/settings.gradle.kts"; then
    tool=gradle
elif [ -n "$pom_plugin" ]; then
    tool=maven
elif [ -f "$INPUT_PATH/pom.xml" ] && ! compgen -G "$INPUT_PATH/*.gradle*" >/dev/null; then
    tool=maven
fi

if [ "$tool" != cli ]; then
    [ -z "$INPUT_SINCE" ] || fail "since works only for a Gradle build without the jakiri plugin. Use baseline here."
    # The build tools resolve files against the build, the action against the repository.
    [ -z "$INPUT_BASELINE" ] || INPUT_BASELINE="$(cd "$(dirname "$INPUT_BASELINE")" && pwd)/$(basename "$INPUT_BASELINE")"
    out="$RUNNER_TEMP/jakiri-report"
    if [ "$RUNNER_OS" = Windows ]; then
        out=$(cygpath -m "$out")
        [ -z "$INPUT_BASELINE" ] || INPUT_BASELINE=$(cygpath -m "$INPUT_BASELINE")
    fi
    check() {
        local log="$RUNNER_TEMP/jakiri-build.log" code=0
        rm -f "$out"
        (cd "$INPUT_PATH" && "${args[@]}" "${format_flag}$1") >"$log" 2>&1 || code=$?
        # A build fails the same way for findings and for errors, but only findings leave a report.
        if [ -s "$out" ]; then
            cat "$out"
            [ "$code" -eq 0 ] || return 1
        else
            cat "$log" >&2
            [ "$code" -eq 0 ] || return 2
        fi
    }
fi

case "$tool" in
    gradle)
        echo "Running the jakiri Gradle plugin of this build."
        args=(gradle)
        [ ! -f "$INPUT_PATH/gradlew" ] || args=(sh ./gradlew)
        args+=(-q --console=plain :jakiriCheck "--output=$out")
        format_flag=--format=
        prefix_flag=--
        profile_flag=--rule-profile=
        ;;
    maven)
        args=(mvn)
        [ ! -f "$INPUT_PATH/mvnw" ] || args=(sh ./mvnw)
        if [ -n "$pom_plugin" ]; then
            # Without a version, Maven takes the one in the POM.
            goal="io.pfaulabs:${pom_plugin%%$'\n'*}:check"
        else
            case "$(cd "$INPUT_PATH" && "${args[@]}" -v)" in
                *"Apache Maven 4"*) goal="io.pfaulabs:jakiri-maven4-plugin:$version:check" ;;
                *) goal="io.pfaulabs:jakiri-maven-plugin:$version:check" ;;
            esac
        fi
        echo "Running $goal."
        args+=(-q -B "$goal" "-Djakiri.output=$out")
        format_flag=-Djakiri.format=
        prefix_flag=-Djakiri.
        profile_flag=-Djakiri.profile=
        ;;
    cli)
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

        args=(check "$INPUT_PATH" --color=never)
        prefix_flag=--
        profile_flag=--profile=
        check() {
            "$linter" "${args[@]}" "--format=$1"
        }
        ;;
esac
[ -z "$INPUT_PROFILE" ] || args+=("$profile_flag$INPUT_PROFILE")
[ -z "$INPUT_ONLY" ] || args+=("${prefix_flag}only=$INPUT_ONLY")
[ -z "$INPUT_IGNORE" ] || args+=("${prefix_flag}ignore=$INPUT_IGNORE")
[ -z "$INPUT_BASELINE" ] || args+=("${prefix_flag}baseline=$INPUT_BASELINE")
[ -z "$INPUT_SINCE" ] || args+=("--since=$INPUT_SINCE")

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
