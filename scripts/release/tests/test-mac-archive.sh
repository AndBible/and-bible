#!/usr/bin/env bash
# Tests for scripts/release/mac/archive.sh without a Mac: xcodebuild, xcodegen, codesign, plutil, hdiutil, diskutil, npm,
# shasum and unzip are stubs on PATH that record argv and produce the minimal files the next step reads.
# Run: bash scripts/release/tests/test-mac-archive.sh [name-filter]
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
REAL_REPO="$(cd "$HERE/../../.." && pwd)"
SCRIPT="$REAL_REPO/scripts/release/mac/archive.sh"
T="$(mktemp -d)"
FILTER="${1:-}"
trap 'rm -rf "$T"' EXIT
pass=0; failn=0; cur=
fail() { echo "FAIL [$cur]: $*" >&2; : > "$T/failflag"; echo 1; }

BUILD=2026.1105.120000 VERSION=6.0.1250 COMMIT=abcdef0123
FULL=abcdef0123456789abcdef0123456789abcdef01
KEYID=KEYID12345

mkdir -p "$T/bin"
cat > "$T/bin/xcodebuild" <<'EOS'
#!/usr/bin/env bash
echo "xcodebuild $*" >> "$STUB_DIR/calls"
echo "$*" >> "$STUB_DIR/xcodebuild.argv"
case "$*" in
*" archive"*)
    [ -z "${STUB_ARCHIVE_SLEEP:-}" ] || sleep "$STUB_ARCHIVE_SLEEP"
    [ "${STUB_ARCHIVE_RC:-0}" = 0 ] || { echo "error: archive broke"; exit "$STUB_ARCHIVE_RC"; }
    ap=$(echo "$*" | sed -n 's/.*-archivePath \([^ ]*\).*/\1/p')
    mkdir -p "$ap/Products/Applications/AndBible.app"; echo "x=1" > "$ap/Products/Applications/AndBible.app/Info.plist"
    [ "${STUB_NO_APPEX:-0}" = 1 ] || mkdir -p "$ap/Products/Applications/AndBible.app/PlugIns/AndBibleWidgets.appex"
    [ "${STUB_NO_DSYM:-0}" = 1 ] || mkdir -p "$ap/dSYMs/AndBible.app.dSYM/Contents/Resources/DWARF" "$ap/dSYMs/SharedUi.framework.dSYM" ;;
*-exportArchive*)
    ep=$(echo "$*" | sed -n 's/.*-exportPath \([^ ]*\).*/\1/p')
    mkdir -p "$ep"
    case "$ep" in *export) : > "$ep/AndBible.ipa" ;; *upload) echo upload-called > "$STUB_DIR/upload-called" ;; esac ;;
esac
exit 0
EOS
cat > "$T/bin/xcodegen" <<'EOS'
#!/usr/bin/env bash
echo "xcodegen $*" >> "$STUB_DIR/calls"
EOS
cat > "$T/bin/codesign" <<'EOS'
#!/usr/bin/env bash
echo "codesign $*" >> "$STUB_DIR/calls"
case "$*" in
*"--entitlements"*"--force"*|*"--force"*"--entitlements"*)
    f=$(echo "$*" | sed -n 's/.*--entitlements \([^ ]*\).*/\1/p'); cp "$f" "$STUB_DIR/signed.entitlements"
    case "$*" in *AndBibleWidgets.appex*) cp "$f" "$STUB_DIR/widgets.entitlements.copy" ;; esac ;;
*"-dv"*AndBibleWidgets.appex*)
    echo "Identifier=${STUB_APPEX_IDENT:-org.andbible.ios.widgets}" >&2
    echo "Authority=${STUB_EXT_AUTH:-Apple Distribution: Tuomas (X6A6CDK8T7)}" >&2
    echo "TeamIdentifier=${STUB_TEAM:-X6A6CDK8T7}" >&2 ;;
*"-dv"*)
    echo "Identifier=${STUB_IDENT:-org.andbible.ios}" >&2
    echo "Authority=${STUB_AUTH:-Apple Distribution: Tuomas (X6A6CDK8T7)}" >&2
    echo "TeamIdentifier=${STUB_TEAM:-X6A6CDK8T7}" >&2 ;;
*"-d --entitlements"*AndBibleWidgets.appex*)
    # Real codesign prints the whole plist as ONE XML line (see .local/release/testflight/*/ipa-entitlements.txt).
    printf '<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict><key>application-identifier</key><string>X6A6CDK8T7.org.andbible.ios.widgets</string>'
    [ "${STUB_NO_APPEX_GROUP:-0}" = 1 ] || printf '<key>com.apple.security.application-groups</key><array><string>group.org.andbible.ios%s</string></array>' "${STUB_APPEX_GROUP_SUFFIX:-}"
    printf '</dict></plist>\n'
    [ "${STUB_EXT_GTA:-absent}" = absent ] || echo "get-task-allow=$STUB_EXT_GTA" ;;
*"-d --entitlements"*)
    printf '<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict><key>application-identifier</key><string>X6A6CDK8T7.org.andbible.ios</string>'
    [ "${STUB_NO_ICLOUD:-0}" = 1 ] || printf '<key>com.apple.developer.icloud-container-identifiers</key><array><string>iCloud.org.andbible.ios</string></array>'
    [ "${STUB_NO_APP_GROUP:-0}" = 1 ] || printf '<key>com.apple.security.application-groups</key><array><string>group.org.andbible.ios</string></array>'
    printf '</dict></plist>\n'
    [ "${STUB_GTA:-false}" = absent ] || echo "get-task-allow=${STUB_GTA:-false}" ;;
esac
exit 0
EOS
# plutil: -p <file|-> prints stdin/file; -extract KEY raw -o - FILE reads "KEY=value" lines from FILE
cat > "$T/bin/plutil" <<'EOS'
#!/usr/bin/env bash
case "$1" in
-p) if [ "$2" = - ]; then sed 's/get-task-allow=/"get-task-allow" => /'; else cat "$2"; fi ;;
-extract) grep "^$2=" "${@: -1}" | head -1 | cut -d= -f2- ;;
esac
EOS
cat > "$T/bin/unzip" <<'EOS'
#!/usr/bin/env bash
mkdir -p Payload/AndBible.app
[ "${STUB_IPA_NO_APPEX:-0}" = 1 ] || mkdir -p Payload/AndBible.app/PlugIns/AndBibleWidgets.appex
printf 'CFBundleShortVersionString=%s\nCFBundleVersion=%s\n' "${STUB_IPA_VERSION:-6.0.1250}" "${STUB_IPA_BUILD:-2026.1105.120000}" > Payload/AndBible.app/Info.plist
EOS
# dwarfdump --uuid <dSYM>: one line per architecture; STUB_NO_DWARF=1 prints nothing (a dSYM without debug info)
cat > "$T/bin/dwarfdump" <<'EOS'
#!/usr/bin/env bash
# STUB_NO_DWARF=1: the app's dSYM has none; STUB_NO_DWARF_OTHER=1: the other dSYMs have none
case "$2" in *AndBible.app.dSYM) [ "${STUB_NO_DWARF:-0}" = 1 ] && exit 0; n=1 ;; *) [ "${STUB_NO_DWARF_OTHER:-0}" = 1 ] && exit 0; n=2 ;; esac; echo "UUID: 0A1B2C3D-0000-4000-8000-00000000000$n (arm64) $2/Contents/Resources/DWARF/x"
EOS
cat > "$T/bin/hdiutil" <<'EOS'
#!/usr/bin/env bash
echo "hdiutil $*" >> "$STUB_DIR/detach.calls"; [ "$1" = info ] && echo 0; exit 0
EOS
cat > "$T/bin/diskutil" <<'EOS'
#!/usr/bin/env bash
echo "diskutil $*" >> "$STUB_DIR/detach.calls"; exit 0
EOS
cat > "$T/bin/npm" <<'EOS'
#!/usr/bin/env bash
echo "npm $*" >> "$STUB_DIR/calls"; echo "npm ran"; exit 0
EOS
cat > "$T/bin/shasum" <<'EOS'
#!/usr/bin/env bash
echo "0123456789abcdef  $1"
EOS
chmod +x "$T/bin/"*

mk_tree() {   # fresh Mac-like tree with synced files, key volume and matching xcconfig
    W="$T/work"; rm -rf "$W"; STUB_DIR="$T/stub"; rm -rf "$STUB_DIR"; mkdir -p "$STUB_DIR"
    mkdir -p "$W/app/bibleview-js/node_modules" "$W/iosApp/Config" "$W/iosApp/iosApp" "$W/vol"
    : > "$W/app/bibleview-js/package-lock.json"
    cp "$REAL_REPO/iosApp/iosApp/iosApp.entitlements" "$W/iosApp/iosApp/"
    mkdir -p "$W/iosApp/AndBibleWidgets"; cp "$REAL_REPO/iosApp/AndBibleWidgets/AndBibleWidgets.entitlements" "$W/iosApp/AndBibleWidgets/"
    printf 'MARKETING_VERSION = %s\nAND_BIBLE_COMMIT_HASH = %s\nAND_BIBLE_COMMIT_OVERRIDE = \n' "$VERSION" "$FULL" > "$W/iosApp/Config/Version.xcconfig"
    echo secret > "$W/vol/AuthKey_$KEYID.p8"
    export STUB_DIR
    unset STUB_NO_DSYM STUB_NO_DWARF STUB_NO_DWARF_OTHER STUB_NO_APPEX STUB_IPA_NO_APPEX STUB_APPEX_IDENT STUB_NO_APPEX_GROUP STUB_ARCHIVE_RC STUB_IDENT STUB_AUTH STUB_TEAM STUB_NO_ICLOUD STUB_GTA STUB_NO_APP_GROUP STUB_APPEX_GROUP_SUFFIX STUB_EXT_GTA STUB_EXT_AUTH STUB_IPA_VERSION STUB_IPA_BUILD
}
run_args() {   # run_args <args...> verbatim
    cd "$W" || return 1
    ANDBIBLE_TEST_EXPORT_PATH="$T/bin:/usr/bin:/bin" PATH="$T/bin:$PATH" bash "$SCRIPT" "$@" > "$T/out.txt" 2>&1
    RC=$?
}
run() {   # run [dest] -> rc in $RC, output in $OUT_TXT
    cd "$W" || return 1
    ANDBIBLE_TEST_EXPORT_PATH="$T/bin:/usr/bin:/bin" PATH="$T/bin:$PATH" bash "$SCRIPT" "$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT" "${1:-upload}" > "$T/out.txt" 2>&1
    RC=$?
}
SUM() { echo "$W/build/release/testflight-$BUILD/summary.txt"; }
called() { grep -q "$1" "$STUB_DIR/calls" 2>/dev/null; }

test_xcconfig_mismatch_refuses() {
    mk_tree; sed -i 's/^AND_BIBLE_COMMIT_HASH = .*/AND_BIBLE_COMMIT_HASH = 1111111111222222222233333333334444444444/' "$W/iosApp/Config/Version.xcconfig"
    run; [ "$RC" != 0 ] || return "$(fail "commit mismatch accepted")"
    called xcodebuild && return "$(fail "xcodebuild ran after commit mismatch")"
    mk_tree; sed -i 's/^MARKETING_VERSION = .*/MARKETING_VERSION = 9.9.9/' "$W/iosApp/Config/Version.xcconfig"
    run; [ "$RC" != 0 ] || return "$(fail "version mismatch accepted")"
    called xcodebuild && return "$(fail "xcodebuild ran after version mismatch")"
    mk_tree; sed -i 's/^AND_BIBLE_COMMIT_HASH = .*/AND_BIBLE_COMMIT_HASH = /' "$W/iosApp/Config/Version.xcconfig"
    run; [ "$RC" != 0 ] || return "$(fail "empty commit hash accepted")"
    tail -1 "$(SUM)" | grep -q '^result=FAIL' || return "$(fail "no FAIL result: $(cat "$(SUM)")")"
}
test_xcconfig_prefix_commit_accepted() {
    mk_tree; run export; [ "$RC" = 0 ] || return "$(fail "matching full-hash xcconfig refused: $(cat "$T/out.txt")")"
    mk_tree; sed -i "s/^AND_BIBLE_COMMIT_HASH = .*/AND_BIBLE_COMMIT_HASH = $COMMIT/" "$W/iosApp/Config/Version.xcconfig"
    run export; [ "$RC" = 0 ] || return "$(fail "10-char xcconfig hash refused")"
}
test_missing_key_refuses() {
    mk_tree; rm "$W/vol/AuthKey_$KEYID.p8"; run
    [ "$RC" != 0 ] || return "$(fail "missing key accepted")"
    called xcodebuild && return "$(fail "xcodebuild ran without key")"
    called npm && return "$(fail "npm ran without key")"
    [ -s "$STUB_DIR/detach.calls" ] || return "$(fail "volume not detached")"
}
test_entitlements_expanded() {
    mk_tree; run; [ "$RC" = 0 ] || return "$(fail "run failed: $(cat "$T/out.txt")")"
    [ -f "$STUB_DIR/signed.entitlements" ] || return "$(fail "codesign --entitlements not called")"
    grep -q 'iCloud.org.andbible.ios' "$STUB_DIR/signed.entitlements" || return "$(fail "no iCloud container")"
    grep -q '\$(' "$STUB_DIR/signed.entitlements" && return "$(fail "unexpanded variable")"
    return 0
}
test_missing_appex_in_archive_fails_naming_it() {
    mk_tree; STUB_NO_APPEX=1 run; [ "$RC" != 0 ] || return "$(fail "archive without the extension accepted")"
    grep -q 'AndBibleWidgets.appex' "$T/out.txt" || return "$(fail "message does not name the appex: $(cat "$T/out.txt")")"
    [ ! -e "$STUB_DIR/upload-called" ] || return "$(fail "upload called")"
    grep -q 'exportArchive' "$STUB_DIR/xcodebuild.argv" && return "$(fail "export ran without the extension")"
    tail -1 "$(SUM)" | grep -q '^result=FAIL' || return "$(fail "no FAIL result")"
    return 0
}
test_extension_signed_with_app_group() {
    mk_tree; run; [ "$RC" = 0 ] || return "$(fail "run failed: $(cat "$T/out.txt")")"
    grep -q 'codesign --force.*AndBibleWidgets.appex' "$STUB_DIR/calls" || return "$(fail "appex not re-signed")"
    grep -q 'group.org.andbible.ios' "$STUB_DIR/signed.entitlements" || return "$(fail "app entitlements lack the app group")"
    grep -q '\$(' "$STUB_DIR/signed.entitlements" && return "$(fail "unexpanded variable in app entitlements")"
    # The extension's own entitlements file (widgets.entitlements) must carry the group and no unexpanded variable too.
    [ -f "$STUB_DIR/widgets.entitlements.copy" ] || return "$(fail "widgets.entitlements content not captured")"
    grep -q 'group.org.andbible.ios' "$STUB_DIR/widgets.entitlements.copy" || return "$(fail "widgets.entitlements lacks the app group")"
    grep -q '\$(' "$STUB_DIR/widgets.entitlements.copy" && return "$(fail "unexpanded variable in widgets.entitlements")"
    return 0
}
test_ipa_check_failure_blocks_upload() {
    local v
    for v in "STUB_IPA_NO_APPEX=1" "STUB_APPEX_IDENT=org.andbible.ios.other" "STUB_NO_APPEX_GROUP=1" "STUB_APPEX_GROUP_SUFFIX=.evil" "STUB_NO_APP_GROUP=1" "STUB_EXT_GTA=true" "STUB_EXT_AUTH=Apple Development: x" "STUB_NO_ICLOUD=1" "STUB_GTA=true" "STUB_IDENT=org.other.app" "STUB_TEAM=ZZZZZZZZZZ" \
             "STUB_AUTH=Apple Development: x" "STUB_IPA_VERSION=1.0.0" "STUB_IPA_BUILD=1"; do
        mk_tree; export "$v"; run
        [ "$RC" != 0 ] || return "$(fail "$v accepted")"
        [ ! -e "$STUB_DIR/upload-called" ] || return "$(fail "$v: upload called")"
        grep -q 'exportPath [^ ]*upload' "$STUB_DIR/xcodebuild.argv" && return "$(fail "$v: upload export called")"
        tail -1 "$(SUM)" | grep -q '^result=FAIL' || return "$(fail "$v: no FAIL result")"
        unset "${v%%=*}"
    done
    return 0
}
test_upload_happy_path() {
    mk_tree; run; [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out.txt")")"
    [ -e "$STUB_DIR/upload-called" ] || return "$(fail "no upload")"
    [ "$(tail -1 "$(SUM)")" = "result=PASS upload" ] || return "$(fail "summary: $(cat "$(SUM)")")"
    local k; for k in version=$VERSION build=$BUILD commit=$COMMIT archive_s= export_s= upload_s= checks=; do
        grep -q "^$k" "$(SUM)" || return "$(fail "summary lacks $k")"
    done
    [ -d "$W/build/release/AndBible-$BUILD.xcarchive" ] || return "$(fail "archive path")"
    local f; for f in bibleview.log archive.log export.log upload.log; do
        [ -f "$W/build/release/testflight-$BUILD/$f" ] || return "$(fail "no $f")"
    done
    grep -q 'CURRENT_PROJECT_VERSION='"$BUILD" "$STUB_DIR/xcodebuild.argv" || return "$(fail "build number not passed")"
}
test_export_mode_never_uploads() {
    mk_tree; run export; [ "$RC" = 0 ] || return "$(fail "rc=$RC")"
    [ ! -e "$STUB_DIR/upload-called" ] || return "$(fail "upload called")"
    grep -q 'exportPath [^ ]*upload' "$STUB_DIR/xcodebuild.argv" && return "$(fail "upload export called")"
    [ "$(tail -1 "$(SUM)")" = "result=PASS export" ] || return "$(fail "summary: $(tail -1 "$(SUM)")")"
    [ ! -e "$W/build/release/testflight-$BUILD/upload.log" ] || return "$(fail "upload.log in export mode")"
}
test_volume_detached_on_failure() {
    mk_tree; STUB_ARCHIVE_RC=1 run; [ "$RC" != 0 ] || return "$(fail "archive failure accepted")"
    grep -q 'detach\|eject' "$STUB_DIR/detach.calls" || return "$(fail "no detach after failure")"
    mk_tree; run; grep -q 'detach\|eject' "$STUB_DIR/detach.calls" || return "$(fail "no detach after success")"
}
test_summary_written_on_failure() {
    mk_tree; STUB_ARCHIVE_RC=1 run
    [ -f "$(SUM)" ] || return "$(fail "no summary")"
    [ "$(tail -1 "$(SUM)")" = "result=FAIL archive" ] || return "$(fail "last line: $(tail -1 "$(SUM)")")"
    grep -q "^build=$BUILD" "$(SUM)" || return "$(fail "no build line")"
}
test_term_writes_summary_and_detaches() {
    mk_tree; cd "$W" || return 1
    STUB_ARCHIVE_SLEEP=30 ANDBIBLE_TEST_EXPORT_PATH="$T/bin:/usr/bin:/bin" PATH="$T/bin:$PATH" \
        perl -e 'setpgrp(0,0); exec @ARGV' bash "$SCRIPT" "$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT" export > "$T/out.txt" 2>&1 &
    local pid=$! i
    for i in $(seq 100); do grep -q archive "$STUB_DIR/calls" 2>/dev/null && break; sleep 0.1; done
    kill -TERM -- -"$pid"; wait "$pid"; RC=$?
    [ "$RC" = 143 ] || return "$(fail "rc=$RC, want 143")"
    [ "$(tail -1 "$(SUM)")" = "result=FAIL archive" ] || return "$(fail "summary after TERM: $(cat "$(SUM)" 2>&1)")"
    grep -q 'detach\|eject' "$STUB_DIR/detach.calls" || return "$(fail "no detach after TERM")"
}
test_die_message_has_no_exit_code() {
    mk_tree; sed -i 's/^MARKETING_VERSION = .*/MARKETING_VERSION = 9.9.9/' "$W/iosApp/Config/Version.xcconfig"
    run; grep -q "'9.9.9' != '$VERSION'\$" "$T/out.txt" || return "$(fail "message: $(cat "$T/out.txt")")"
}
test_get_task_allow_absent_passes() {
    mk_tree; STUB_GTA=absent run export; [ "$RC" = 0 ] || return "$(fail "absent get-task-allow refused: $(cat "$T/out.txt")")"
    mk_tree; STUB_GTA=false run export; [ "$RC" = 0 ] || return "$(fail "false get-task-allow refused")"
}
test_empty_args_refuse() {
    local i args
    for i in 1 2 3 4 5 6 7; do
        mk_tree; args=("$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT"); args[$((i-1))]=""
        run_args "${args[@]}" export
        [ "$RC" != 0 ] || return "$(fail "empty arg $i accepted")"
        called xcodebuild && return "$(fail "xcodebuild ran with empty arg $i")"
    done
    return 0
}
test_inexact_identifier_refused() {
    mk_tree; STUB_IDENT=org.andbible.ios.extra run; [ "$RC" != 0 ] || return "$(fail "identifier suffix accepted")"
    [ ! -e "$STUB_DIR/upload-called" ] || return "$(fail "upload called")"
}
test_test_seam_warns() {
    mk_tree; run export; grep -q 'WARNING: ANDBIBLE_TEST_EXPORT_PATH' "$T/out.txt" || return "$(fail "no warning")"
}
test_bad_destination_refuses() {
    mk_tree; run bogus; [ "$RC" != 0 ] || return "$(fail "bogus destination accepted")"
    called xcodebuild && return "$(fail "xcodebuild ran")"
    return 0
}
mk_archive() {   # mk_archive <build> <version>: a previous run's archive on the Mac
    local app="$W/build/release/AndBible-$1.xcarchive/Products/Applications/AndBible.app"
    mkdir -p "$app/PlugIns/AndBibleWidgets.appex" "$W/build/release/AndBible-$1.xcarchive/dSYMs/AndBible.app.dSYM"; printf 'CFBundleVersion=%s\nCFBundleShortVersionString=%s\n' "$1" "$2" > "$app/Info.plist"
}
test_reuse_skips_archive_steps() {
    mk_tree; mk_archive "$BUILD" "$VERSION"; run_args "$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT" upload reuse
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out.txt")")"
    grep -q ' archive' "$STUB_DIR/xcodebuild.argv" && grep -v exportArchive "$STUB_DIR/xcodebuild.argv" | grep -q . \
        && return "$(fail "archive ran: $(cat "$STUB_DIR/xcodebuild.argv")")"
    called npm && return "$(fail "bibleview built")"
    called xcodegen && return "$(fail "xcodegen ran")"
    grep -q -- '--entitlements' "$STUB_DIR/calls" && grep -q 'codesign --force' "$STUB_DIR/calls" && return "$(fail "re-signed")"
    [ -e "$STUB_DIR/upload-called" ] || return "$(fail "no upload")"
    grep -q 'exportPath [^ ]*export' "$STUB_DIR/xcodebuild.argv" || return "$(fail "no fresh export")"
    [ "$(tail -1 "$(SUM)")" = "result=PASS upload" ] || return "$(fail "summary: $(cat "$(SUM)")")"
}
test_reuse_missing_archive_exits_3() {
    mk_tree; run_args "$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT" upload reuse
    [ "$RC" = 3 ] || return "$(fail "rc=$RC, want 3: $(cat "$T/out.txt")")"
    called xcodebuild && return "$(fail "xcodebuild ran")"
    grep -q 'detach\|eject' "$STUB_DIR/detach.calls" || return "$(fail "volume not detached")"
}
test_reuse_archive_without_appex_exits_3() {
    mk_tree; mk_archive "$BUILD" "$VERSION"; rm -rf "$W/build/release/AndBible-$BUILD.xcarchive/Products/Applications/AndBible.app/PlugIns"
    run_args "$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT" upload reuse
    [ "$RC" = 3 ] || return "$(fail "rc=$RC, want 3")"
    grep -q 'AndBibleWidgets.appex' "$T/out.txt" || return "$(fail "message does not name the appex")"
    called xcodebuild && return "$(fail "xcodebuild ran")"
    return 0
}
test_reuse_version_mismatch_exits_3() {
    mk_tree; mk_archive "$BUILD" 6.0.1249; run_args "$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT" upload reuse
    [ "$RC" = 3 ] || return "$(fail "version mismatch: rc=$RC")"
    mk_tree; mk_archive 2026.1105.999999 "$VERSION"
    mkdir -p "$W/build/release/AndBible-$BUILD.xcarchive/Products/Applications/AndBible.app"
    printf 'CFBundleVersion=1\nCFBundleShortVersionString=%s\n' "$VERSION" > "$W/build/release/AndBible-$BUILD.xcarchive/Products/Applications/AndBible.app/Info.plist"
    run_args "$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT" upload reuse
    [ "$RC" = 3 ] || return "$(fail "build mismatch: rc=$RC")"
    called xcodebuild && return "$(fail "xcodebuild ran")"
    return 0
}
DSYM_TAR() { echo "$W/build/release/testflight-$BUILD/dsym-$BUILD.tar.gz"; }
test_dsyms_packed_before_export() {
    mk_tree; run export; [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out.txt")")"
    [ -s "$(DSYM_TAR)" ] || return "$(fail "no dsym tarball")"
    tar -tzf "$(DSYM_TAR)" | grep -q 'AndBible.app.dSYM' && tar -tzf "$(DSYM_TAR)" | grep -q 'SharedUi.framework.dSYM' \
        || return "$(fail "tarball lacks a dSYM: $(tar -tzf "$(DSYM_TAR)")")"
    local u="$W/build/release/testflight-$BUILD/dsym-$BUILD.uuids"
    [ "$(wc -l < "$u" | tr -d ' ')" = 2 ] && grep -Eq '^[0-9A-F-]{36} arm64 AndBible.app.dSYM$' "$u" || return "$(fail "uuids: $(cat "$u")")"
    grep -q 'dsyms=ok' "$(SUM)" || return "$(fail "checks lacks dsyms=ok: $(cat "$(SUM)")")"
}
test_missing_dsym_fails_before_export() {
    mk_tree; STUB_NO_DSYM=1 run; [ "$RC" != 0 ] || return "$(fail "an archive without dSYMs was accepted")"
    [ "$(tail -1 "$(SUM)")" = "result=FAIL dsyms" ] || return "$(fail "summary: $(tail -1 "$(SUM)")")"
    grep -q exportArchive "$STUB_DIR/xcodebuild.argv" && return "$(fail "exported without dSYMs")"
    [ ! -e "$STUB_DIR/upload-called" ] || return "$(fail "uploaded")"
    mk_tree; STUB_NO_DWARF=1 run; [ "$RC" != 0 ] && [ ! -e "$STUB_DIR/upload-called" ] || return "$(fail "dSYM without DWARF accepted/uploaded: rc=$RC")"
    [ ! -e "$(DSYM_TAR)" ] || return "$(fail "tarball of a DWARF-less dSYM kept")"
}
test_other_dsym_without_dwarf_only_warns() {
    mk_tree; STUB_NO_DWARF_OTHER=1 run
    [ "$RC" = 0 ] && [ -s "$(DSYM_TAR)" ] || return "$(fail "rc=$RC: a non-app dSYM without DWARF failed the build: $(cat "$T/out.txt")")"
    grep -q 'SharedUi.framework.dSYM has no DWARF' "$T/out.txt" || return "$(fail "no warning")"
    grep -q 'AndBible.app.dSYM' "$W/build/release/testflight-$BUILD/dsym-$BUILD.uuids" || return "$(fail "app uuid missing")"
}
test_reuse_packs_dsyms() {
    mk_tree; mk_archive "$BUILD" "$VERSION"; run_args "$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT" export reuse
    [ "$RC" = 0 ] && [ -s "$(DSYM_TAR)" ] || return "$(fail "rc=$RC, no dsym tarball on the reuse path: $(cat "$T/out.txt")")"
}
test_bad_ninth_argument_refuses() {
    mk_tree; run_args "$W/vol" "$KEYID" issuer-0000 X6A6CDK8T7 "$BUILD" "$VERSION" "$COMMIT" upload bogus
    [ "$RC" = 2 ] || return "$(fail "rc=$RC")"
    called xcodebuild && return "$(fail "xcodebuild ran")"
    return 0
}

for t in $(declare -F | awk '{print $3}' | grep '^test_'); do
    [ -z "$FILTER" ] || [[ "$t" == *"$FILTER"* ]] || continue
    cur=$t; rm -f "$T/failflag"
    "$t"; rc=$?
    if [ "$rc" = 0 ] && [ ! -e "$T/failflag" ]; then pass=$((pass+1)); echo "PASS $t"; else failn=$((failn+1)); echo "FAILED $t"; fi
done
echo "passed=$pass failed=$failn"
[ "$failn" = 0 ]
