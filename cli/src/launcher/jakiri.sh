#!/bin/sh
set -eu

# Resolve symlinks to find the installation home.
script="$0"
while [ -L "$script" ]; do
    dir="$(cd -P "$(dirname "$script")" && pwd)"
    target="$(readlink "$script")"
    case "$target" in
        /*) script="$target" ;;
        *)  script="$dir/$target" ;;
    esac
done
JAKIRI_HOME_DIR="$(cd -P "$(dirname "$script")/.." && pwd)"

java_home=""
if [ -n "${JAKIRI_JAVA_HOME:-}" ]; then
    java_home="$JAKIRI_JAVA_HOME"
    java_bin="$JAKIRI_JAVA_HOME/bin/java"
elif [ -n "${JAVA_HOME:-}" ]; then
    java_home="$JAVA_HOME"
    java_bin="$JAVA_HOME/bin/java"
else
    java_bin="$(command -v java 2>/dev/null || true)"
fi

if [ -z "$java_bin" ] || [ ! -x "$java_bin" ]; then
    printf '%s\n' "jakiri: Java 21 or newer is required; install a JDK 21+ and set JAVA_HOME or PATH" >&2
    exit 2
fi

release_file=""
if [ -n "$java_home" ] && [ -r "$java_home/release" ]; then
    release_file="$java_home/release"
else
    cand="$(dirname "$(dirname "$java_bin")")/release"
    if [ -r "$cand" ]; then
        release_file="$cand"
    elif [ -L "$java_bin" ]; then
        resolved_java="$java_bin"
        while [ -L "$resolved_java" ]; do
            jdir="$(cd -P "$(dirname "$resolved_java")" && pwd)"
            jtarget="$(readlink "$resolved_java")"
            case "$jtarget" in
                /*) resolved_java="$jtarget" ;;
                *)  resolved_java="$jdir/$jtarget" ;;
            esac
        done
        cand="$(dirname "$(dirname "$resolved_java")")/release"
        if [ -r "$cand" ]; then
            release_file="$cand"
        fi
    fi
fi

major=""
if [ -n "$release_file" ] && [ -r "$release_file" ]; then
    while IFS= read -r line || [ -n "$line" ]; do
        case "$line" in
            JAVA_VERSION=\"*)
                v="${line#JAVA_VERSION=\"}"
                v="${v%%\"*}"
                v="${v%%[!0-9]*}"
                major="$v"
                break
                ;;
        esac
    done < "$release_file"
fi

if [ -z "$major" ]; then
    ver_out="$("$java_bin" -version 2>&1 || true)"
    major="$(printf '%s\n' "$ver_out" | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n 1)"
fi

if [ -z "$major" ] || [ "$major" -lt 21 ]; then
    printf '%s\n' "jakiri: Java 21 or newer is required (found Java ${major:-unknown} at $java_bin)" >&2
    exit 2
fi

stdout_tty=false
stderr_tty=false
if [ -t 1 ]; then stdout_tty=true; fi
if [ -t 2 ]; then stderr_tty=true; fi

tmp_dir="${TMPDIR:-/tmp}"
opts="${JAKIRI_OPTS:-}"
classpath="@CLASSPATH@"
unsafe_flag=""
if [ "$major" -ge 23 ]; then
    unsafe_flag="--sun-misc-unsafe-memory-access=allow"
fi

# Never leak jakiri's own env vars into child Gradle processes.
unset JAKIRI_OPTS JAKIRI_JAVA_HOME

# shellcheck disable=SC2086
exec "$java_bin" \
    -Xss16m \
    -XX:+UseParallelGC \
    $unsafe_flag \
    "-XX:ErrorFile=${tmp_dir%/}/jakiri-hs_err_pid%p.log" \
    "-Djakiri.stdout.tty=$stdout_tty" \
    "-Djakiri.stderr.tty=$stderr_tty" \
    "-Djakiri.home=$JAKIRI_HOME_DIR" \
    $opts \
    -cp "$classpath" \
    io.pfaulabs.jakiri.Main "$@"
