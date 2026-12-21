#!/usr/bin/env bash
# Symbolicate an AndBible in-app iOS crash report on Linux (docs/ios-crash-symbolication.md): the report's native frames
# `AndBible + <offset>` get their function and file:line from the build's dSYM. The Linux counterpart of
# scripts/retrace-crash.sh (Android R8).
#
# Usage: scripts/retrace-ios-crash.sh [--dsym <dsym-<build>.tar.gz | dir | AndBible.app.dSYM>] <report.txt | ->
#   <report>        the in-app report text (the `Build:` line names the build; .gz is read as is; - reads stdin).
#                   Output: the same text on stdout, `[function (file:line)]` added to every AndBible frame.
#   --dsym PATH     (also a bare DWARF file) use this dSYM instead of looking it up by the report's `Build:` line
# Archive: $ANDBIBLE_DSYMS_DIR (default <repo>/.local/ios-dsyms) and <repo>/.local/release/*/ios, searched for
# dsym-<build>.tar.gz (kept forever by scripts/release/ios-build.sh).
# Env: LLVM_SYMBOLIZER (default: llvm-symbolizer on PATH, else the Android Studio / NDK copy). Install: apt install llvm.
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/.." && pwd)"
ARCHIVE="${ANDBIBLE_DSYMS_DIR:-$REPO/.local/ios-dsyms}"
die() { echo "retrace-ios-crash: $*" >&2; exit 1; }
usage() { sed -n '2,/^set /p' "$0" | sed '$d; s/^# \{0,1\}//' >&2; exit 2; }

DSYM= LOG=
while [ $# -gt 0 ]; do
    case "$1" in
    --dsym) DSYM="${2:?}"; shift 2 ;;
    -h|--help) usage ;;
    -) LOG=-; shift ;;
    -*) usage ;;
    *) LOG="$1"; shift ;;
    esac
done
[ -n "$LOG" ] || usage

find_symbolizer() {
    local c
    if [ -n "${LLVM_SYMBOLIZER:-}" ]; then echo "$LLVM_SYMBOLIZER"; return 0; fi
    for c in llvm-symbolizer $(compgen -c llvm-symbolizer- 2>/dev/null | sort -rV); do
        command -v "$c" && return 0
    done
    for c in /opt/*/apps/android-studio/plugins/android-ndk/resources/lldb/bin/llvm-symbolizer \
             "${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"/ndk/*/toolchains/llvm/prebuilt/*/bin/llvm-symbolizer; do
        [ -x "$c" ] && { echo "$c"; return 0; }
    done
    echo "retrace-ios-crash: no llvm-symbolizer found: apt install llvm (or set LLVM_SYMBOLIZER)" >&2
    return 1
}
cat_any() { case "$1" in *.gz) gzip -dc -- "$1" ;; *) cat -- "$1" ;; esac; }

W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
if [ "$LOG" = - ]; then cat > "$W/log.txt"; else [ -f "$LOG" ] || die "no such report: $LOG"; cat_any "$LOG" > "$W/log.txt"; fi

BUILD=$(sed -n 's/^Build: *\([0-9.]*\).*/\1/p' "$W/log.txt" | head -n 1)
VERSION=$(sed -n 's/^Version: *\([0-9.]*\).*/\1/p' "$W/log.txt" | head -n 1)
if [ -z "$DSYM" ]; then
    [ -n "$BUILD" ] || die "the report has no 'Build:' line: pass the dSYM with --dsym"
    for f in "$ARCHIVE"/dsym-"$BUILD".tar.gz "$ARCHIVE"/*/dsym-"$BUILD".tar.gz "$REPO"/.local/release/*/ios/dsym-"$BUILD".tar.gz; do
        [ -f "$f" ] && { DSYM=$f; break; }
    done
    [ -n "$DSYM" ] || die "no dSYM for build $BUILD under $ARCHIVE or .local/release/*/ios. It was kept by the release run that built it (dsym-$BUILD.tar.gz); if that archive is lost, the build cannot be symbolicated (docs/ios-crash-symbolication.md)"
    env=$(dirname "$DSYM")/artifact.env
    if [ -n "$VERSION" ] && [ -f "$env" ]; then
        have=$(sed -n 's/^VERSION_NAME=//p' "$env" | head -n 1)
        [ -z "$have" ] || [ "$have" = "$VERSION" ] || echo "retrace-ios-crash: WARNING: the report is version $VERSION, $env says $have" >&2
    fi
fi
echo "retrace-ios-crash: dSYM $DSYM (build ${BUILD:-unknown})" >&2

if [ -d "$DSYM" ]; then SRC=$DSYM
elif [ -f "$DSYM" ] && [[ "$DSYM" == *.tar.gz || "$DSYM" == *.tgz ]]; then
    mkdir -p "$W/dsym"; tar -xzf "$DSYM" -C "$W/dsym" || die "cannot extract $DSYM"; SRC="$W/dsym"
elif [ -f "$DSYM" ]; then SRC=$DSYM
else die "no such dSYM: $DSYM"; fi
# The app's DWARF: <dir>/AndBible.app.dSYM/Contents/Resources/DWARF/AndBible, or the dSYM / DWARF file given directly.
if [ -f "$SRC" ]; then DWARF=$SRC
else
    DWARF=$(find "$SRC" -path '*AndBible.app.dSYM/Contents/Resources/DWARF/*' -type f 2>/dev/null | head -n 1)
    [ -n "$DWARF" ] || DWARF=$(find "$SRC" -path '*/Contents/Resources/DWARF/AndBible' -type f 2>/dev/null | head -n 1)
fi
[ -n "$DWARF" ] || die "no AndBible.app.dSYM/Contents/Resources/DWARF/AndBible in $DSYM"

SYM=$(find_symbolizer) || exit 1
python3 -I "$HERE/ios_symbolicate.py" --dwarf "$DWARF" --symbolizer "$SYM" "$W/log.txt"
exit $?    # no exec: the EXIT trap must remove $W (the extracted dSYMs are ~125 MB)
