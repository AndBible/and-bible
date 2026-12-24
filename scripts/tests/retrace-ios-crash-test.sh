#!/usr/bin/env bash
# Tests for scripts/retrace-ios-crash.sh: dSYM lookup by the report's Build: line, --dsym forms, failure messages.
# A fake llvm-symbolizer and a header-only Mach-O stand in for the real tools; the real symbolizer against a real dSYM is
# covered by test_ios_symbolicate.py (RealDsymTest).
# Run: bash scripts/tests/retrace-ios-crash-test.sh
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SCRIPT="$HERE/../retrace-ios-crash.sh"
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
pass=0; failn=0
ok() { pass=$((pass+1)); echo "ok   $1"; }
bad() { failn=$((failn+1)); echo "FAIL $1: $2"; }

cat > "$T/fake-symbolizer" <<'EOS'
#!/bin/sh
while read a; do printf 'fn_%s\nf.kt:1:1\n\n' "$a"; done
EOS
chmod +x "$T/fake-symbolizer"
python3 -I - "$T/AndBible" <<'EOS'
import struct, sys
seg = struct.pack("<II16sQQQQiiII", 0x19, 72, b"__TEXT", 0x100000000, 0x1000, 0, 0, 0, 0, 0, 0)
open(sys.argv[1], "wb").write(struct.pack("<IiiIIIII", 0xFEEDFACF, 0x0100000C, 0, 10, 1, len(seg), 0, 0) + seg)
EOS
mk_dsym() { # mk_dsym <dir>: <dir>/AndBible.app.dSYM/Contents/Resources/DWARF/AndBible
    mkdir -p "$1/AndBible.app.dSYM/Contents/Resources/DWARF"; cp "$T/AndBible" "$1/AndBible.app.dSYM/Contents/Resources/DWARF/AndBible"
}
mk_dsym "$T/pack"; tar -C "$T/pack" -czf "$T/dsym-2026.1218.075621.tar.gz" .
printf 'Version: 6.0.1294\nBuild: 2026.1218.075621\n    at 0   AndBible + 255\n    at 1   UIKitCore x + 1\n' > "$T/report.txt"
export LLVM_SYMBOLIZER="$T/fake-symbolizer"
run() { "$SCRIPT" "$@" > "$T/out" 2> "$T/err"; RC=$?; }

# 1. explicit tarball
run --dsym "$T/dsym-2026.1218.075621.tar.gz" "$T/report.txt"
{ [ "$RC" = 0 ] && grep -q 'at 0   AndBible + 255   \[fn_0x1000000fe (f.kt:1:1)\]' "$T/out" && grep -qx '    at 1   UIKitCore x + 1' "$T/out"; } && ok explicit_tarball || bad explicit_tarball "rc=$RC $(cat "$T/out" "$T/err")"
# 1b. the temp dir (with the extracted dSYM) is removed after a tarball run, and python's exit code is propagated
TD="$T/tmpd"; mkdir -p "$TD"
TMPDIR="$TD" run --dsym "$T/dsym-2026.1218.075621.tar.gz" "$T/report.txt"
{ [ "$RC" = 0 ] && [ -z "$(ls -A "$TD")" ]; } && ok temp_dir_removed || bad temp_dir_removed "rc=$RC left: $(ls -A "$TD")"
printf 'x' > "$T/garbage-dwarf"
TMPDIR="$TD" run --dsym "$T/garbage-dwarf" "$T/report.txt"
{ [ "$RC" = 1 ] && [ -z "$(ls -A "$TD")" ]; } && ok failure_rc_propagated_and_cleaned || bad failure_rc_propagated_and_cleaned "rc=$RC left: $(ls -A "$TD")"
# 2. directory and bare DWARF
run --dsym "$T/pack" "$T/report.txt"; [ "$RC" = 0 ] && grep -q 'fn_0x1000000fe' "$T/out" && ok dsym_dir || bad dsym_dir "rc=$RC $(cat "$T/err")"
run --dsym "$T/AndBible" "$T/report.txt"; [ "$RC" = 0 ] && grep -q 'fn_0x1000000fe' "$T/out" && ok bare_dwarf || bad bare_dwarf "rc=$RC $(cat "$T/err")"
# 3. lookup by Build: in .local/release/*/ios and in $ANDBIBLE_DSYMS_DIR, stdin report
mkdir -p "$T/arch/1294/ios"; cp "$T/dsym-2026.1218.075621.tar.gz" "$T/arch/1294/ios/"
printf 'VERSION_NAME=6.0.1294\n' > "$T/arch/1294/ios/artifact.env"
ANDBIBLE_DSYMS_DIR="$T/arch/1294/ios" "$SCRIPT" - < "$T/report.txt" > "$T/out" 2> "$T/err"; RC=$?
{ [ "$RC" = 0 ] && grep -q fn_0x1000000fe "$T/out" && ! grep -q WARNING "$T/err"; } && ok lookup_by_build || bad lookup_by_build "rc=$RC $(cat "$T/err")"
# 4. version mismatch is only a warning
sed -i 's/^Version: .*/Version: 6.0.1200/' "$T/report.txt"
ANDBIBLE_DSYMS_DIR="$T/arch/1294/ios" "$SCRIPT" "$T/report.txt" > "$T/out" 2> "$T/err"; RC=$?
{ [ "$RC" = 0 ] && grep -q 'WARNING.*6.0.1200' "$T/err"; } && ok version_mismatch_warns || bad version_mismatch_warns "rc=$RC $(cat "$T/err")"
# 5. unknown build: clear message, nonzero
printf 'Build: 2026.0101.000000\n  at 0 AndBible + 1\n' > "$T/other.txt"
ANDBIBLE_DSYMS_DIR="$T/empty" run "$T/other.txt"
{ [ "$RC" = 1 ] && grep -q 'no dSYM for build 2026.0101.000000' "$T/err"; } && ok unknown_build || bad unknown_build "rc=$RC $(cat "$T/err")"
# 6. no Build: line and no --dsym
printf 'at 0 AndBible + 1\n' > "$T/nobuild.txt"; run "$T/nobuild.txt"
{ [ "$RC" = 1 ] && grep -q "no 'Build:' line" "$T/err"; } && ok no_build_line || bad no_build_line "rc=$RC"
# 7. a tarball without the app's dSYM
mkdir -p "$T/wrong/SharedUi.framework.dSYM"; tar -C "$T/wrong" -czf "$T/wrong.tar.gz" .
run --dsym "$T/wrong.tar.gz" "$T/report.txt"
{ [ "$RC" = 1 ] && grep -q 'no AndBible.app.dSYM' "$T/err"; } && ok tarball_without_app_dsym || bad tarball_without_app_dsym "rc=$RC $(cat "$T/err")"
# 8. no symbolizer
LLVM_SYMBOLIZER= PATH=/usr/bin:/bin run --dsym "$T/pack" "$T/report.txt"
if command -v llvm-symbolizer >/dev/null || ls /opt/*/apps/android-studio/plugins/android-ndk/resources/lldb/bin/llvm-symbolizer >/dev/null 2>&1; then ok no_symbolizer_skipped
else { [ "$RC" = 1 ] && grep -q 'apt install llvm' "$T/err"; } && ok no_symbolizer || bad no_symbolizer "rc=$RC $(cat "$T/err")"; fi
echo "$pass passed, $failn failed"; [ "$failn" = 0 ]
