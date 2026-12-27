#!/usr/bin/env bash
# Tests for scripts/release/release-stores.sh (promote | publish | status): play-promote.sh, asc.sh, check-store-texts.py
# and curl are stubs (PLAY_PROMOTE, ASC, CHECK_TEXTS, CURL); the bundle is real, encrypted to a throwaway key in a temp
# GNUPGHOME, and a gpg wrapper counts decrypts; flock is real; RELEASE_RAMDIR_MOUNT=none. No network, no Mac, no YubiKey.
# Run: bash scripts/release/tests/test-release-stores.sh [name-filter]
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
REAL_REPO="$(cd "$HERE/../../.." && pwd)"
SCRIPT="$REAL_REPO/scripts/release/release-stores.sh"
T="$(mktemp -d)"
FILTER="${1:-}"
export GNUPGHOME="$T/gnupg"
cleanup() { pkill -KILL -f "$T/" 2>/dev/null; gpgconf --kill all >/dev/null 2>&1; rm -rf "$T"; }
trap cleanup EXIT
pass=0; failn=0; cur=
fail() { echo "FAIL [$cur]: $*" >&2; : > "$T/failflag"; echo 1; }
SENTINEL="REL-SENTINEL-$RANDOM$RANDOM$RANDOM"

REAL_GPG=$(command -v gpg); export REAL_GPG
mkdir -p "$T/bin" "$GNUPGHOME" "$T/etc-jailbee" "$T/src" "$T/home"; chmod 700 "$GNUPGHOME"
printf '{"short_name": "pub"}\n' > "$T/etc-jailbee/container.json"
cat > "$T/bin/gpg" <<'EOS'
#!/usr/bin/env bash
for a; do [ "$a" = --decrypt ] && echo x >> "$STUB_DIR/decrypts"; done
exec "$REAL_GPG" "$@"
EOS
printf '#!/usr/bin/env bash\nexit 0\n' > "$T/bin/fastlane"
cat > "$T/curl" <<'EOS'
#!/usr/bin/env bash
url="${*: -1}"; h=${url#https://}; h=${h%/}
case " ${STUB_BLOCKED:-} " in *" $h "*) printf 000; exit 7 ;; esac
printf 404
EOS
cat > "$T/check-texts" <<'EOS'
#!/usr/bin/env bash
echo "check-texts $*" >> "$STUB_DIR/calls"
case " $* " in *" --platform "*) ;; *) echo "check-texts stub: no --platform" >&2; exit 2 ;; esac
[ -z "${STUB_TEXTS_FAIL:-}" ] || { echo "texts: broken file"; exit 1; }
echo "check-store-texts: ok"
EOS
cat > "$T/play" <<'EOS'
#!/usr/bin/env bash
echo "play $* sess=${RELEASE_SECRETS_DIR:+set}" >> "$STUB_DIR/calls"
echo $$ >> "$STUB_DIR/pids"
[ -z "${STUB_A_SLEEP:-}" ] || { sleep "$STUB_A_SLEEP" & echo $! >> "$STUB_DIR/sleeppids"; wait $!; }
case "$1" in
tracks) echo "tracks: ${STUB_TRACKS-internal}"; exit "${STUB_TRACKS_RC:-0}" ;;
promote) case " $* " in *" --rollout "*) case " $* " in *" --to production "*) ;; *) echo "--rollout only applies to --to production" >&2; exit 1 ;; esac ;; esac
    [ -z "${STUB_ALREADY:-}" ] || { echo "already on beta: 1261"; exit 0; }
    [ -z "${STUB_PROMOTE_FAIL:-}" ] || { echo "promote failed"; exit 1; }; echo "promoted 1261 internal -> beta" ;;
rollout) [ -z "${STUB_A_FAIL:-}" ] || { echo "rollout failed"; exit 1; }; echo "rollout 1261 production 1.0" ;;
*) echo "play stub: unknown subcommand $1" >&2; exit 2 ;;
esac
EOS
cat > "$T/asc" <<'EOS'
#!/usr/bin/env bash
echo "asc $* sess=${RELEASE_SECRETS_DIR:+set}" >> "$STUB_DIR/calls"
echo $$ >> "$STUB_DIR/pids"
# positive control for the leak check: the decrypted key really holds the sentinel
[ -z "${RELEASE_SECRETS_DIR:-}" ] || ! grep -q REL-SENTINEL "$RELEASE_SECRETS_DIR/AuthKey.p8" 2>/dev/null || echo "key-readable" >> "$STUB_DIR/keyseen"
case "$1" in
build) case " $* " in *" --require-beta "*) [ -z "${STUB_NOBETA:-}" ] || { echo "asc: no build of 6.0.1261 is in the beta group" >&2; exit 1; }; echo "build 6.0.1261 2026.1210.031500 VALID (in beta group, IN_BETA_TESTING)"; exit 0 ;; esac
    [ -z "${STUB_BUILD_FAIL:-}" ] || { echo "build failed"; exit 1; }; echo "build 6.0.1261 2026.1210.031500 VALID" ;;
beta) case " $* " in *" --whats-new "*) ;; *) echo "asc stub: beta needs --whats-new" >&2; exit 2 ;; esac
    [ -f "$(sed -n 's/.*--whats-new \([^ ]*\).*/\1/p' <<<"$*")" ] || { echo "asc stub: no whats-new file" >&2; exit 2; }
    [ -z "${STUB_I_FAIL:-}" ] || { echo "beta failed"; exit 1; }; echo "beta 6.0.1261 2026.1210.031500 group=X review=WAITING" ;;
production) case " $* " in *" --release-type "*" --metadata "*) ;; *) echo "asc stub: production flags" >&2; exit 2 ;; esac
    case " $* " in *" --screenshots "*|*" --keep-screenshots "*) ;; *) echo "asc stub: production needs screenshots flag" >&2; exit 2 ;; esac
    [ -z "${STUB_I_FAIL:-}" ] || { echo "production failed"; exit 1; }; echo "submitted 6.0.1261 2026.1210.031500 type=manual" ;;
state) [ -z "${STUB_STATE_FAIL:-}" ] || { echo "state failed"; exit 1; }; echo "state 6.0.1261 ${STUB_STATE:-PENDING_DEVELOPER_RELEASE}" ;;
release) echo "released 6.0.1261" ;;
*) echo "asc stub: unknown subcommand $1" >&2; exit 2 ;;
esac
EOS
cat > "$T/images" <<'EOS'
#!/usr/bin/env bash
echo "images $*" >> "$STUB_DIR/calls"
[ "${1:-}" != --check ] || [ -z "${STUB_IMG_CHECK_FAIL:-}" ] || { echo "ru-RU: partial locale"; exit 1; }
exit 0
EOS
chmod +x "$T/images" "$T/bin/"* "$T/curl" "$T/check-texts" "$T/play" "$T/asc"

"$REAL_GPG" --batch --quiet --passphrase '' --quick-gen-key 'Rel Test <rel@test.invalid>' default default never 2>/dev/null
KEYID=$("$REAL_GPG" --list-keys --with-colons rel@test.invalid 2>/dev/null | awk -F: '/^sub/{print $5; exit}')
mkdir -p "$T/m"
MEMBERS="andbible.p12 keystore.properties play-service-account.json AuthKey.p8 asc-api.env"
{ echo format=1; for m in $MEMBERS; do echo "member=$m"; done; } > "$T/m/MANIFEST"
for m in $MEMBERS; do echo "$SENTINEL $m" > "$T/m/$m"; done
tar -C "$T/m" -cf - . | "$REAL_GPG" --batch --yes --trust-model always --encrypt --recipient "$KEYID!" -o "$T/src/andbible-release-secrets.tar.gpg" 2>/dev/null
rm -rf "$T/m"

mk_repo() {   # mk_repo [suffix]
    R="$T/repo"; rm -rf "$R" "$STUB_DIR" "$T/tmp" "$T/xdg" "$T/shots"; mkdir -p "$STUB_DIR" "$T/tmp" "$T/xdg"
    git init -q "$R"; cd "$R" || return 1
    git config user.email t@t; git config user.name t
    mkdir -p scripts; cp "$REAL_REPO/scripts/lib-version.sh" scripts/
    printf 'versionMajorMinor=6.0\nversionCode=1261\nversionNameSuffix=%s\n' "${1--beta}" > version.properties
    printf '.local/\nfastlane/review_information.local.yml\n' > .gitignore
    mkdir -p fastlane/metadata/android/en-US/changelogs fastlane/metadata/ios/en-US
    echo "contact_first_name: A" > fastlane/review_information.local.yml
    echo "Fixes." > fastlane/metadata/android/en-US/changelogs/1261.txt; echo "Fixes." > fastlane/metadata/ios/en-US/release_notes.txt
    git add -A; git commit -q -m init
}
mk_shots() {   # an approved screenshot set
    local d f
    for d in android/en-US/phone android/en-US/seven-inch android/en-US/ten-inch; do mkdir -p "$T/shots/$d"; for f in 01 02; do : > "$T/shots/$d/$f.jpg"; done; done
    for d in ios/en-US/iphone-6.9 ios/en-US/iphone-6.5 ios/en-US/ipad-13; do mkdir -p "$T/shots/$d"; : > "$T/shots/$d/01.jpg"; done
}
envs() {
    env PATH="$T/bin:$PATH" STUB_DIR="$STUB_DIR" REPO_ROOT="$R" HOME="$T/home" TMPDIR="$T/tmp" XDG_RUNTIME_DIR="$T/xdg" \
        RELEASE_LOCK_FILE="$T/xdg/release.lock" RELEASE_RAMDIR_MOUNT=none RELEASE_SECRETS_SRC="${SRC_DIR-$T/src}" JAILBEE_ETC="$T/etc-jailbee" \
        PLAY_PROMOTE="$T/play" ASC="$T/asc" CHECK_TEXTS="$T/check-texts" FASTLANE_IMAGES="$T/images" CURL="$T/curl" SHOTS_DIR="$T/shots" \
        RELEASE_KILL_WAIT="${RELEASE_KILL_WAIT:-10}" "$@"
}
run() { envs bash "$SCRIPT" "$@" < /dev/null > "$T/out" 2>&1; RC=$?; }
count() { [ -f "$1" ] && wc -l < "$1" || echo 0; }
ramdirs() { find "$T/tmp" -mindepth 1 -maxdepth 1 -name 'release-secrets.*' | wc -l; }
SUMF() { echo "$R/.local/release/1261/$1/summary.txt"; }
called() { grep -q "$1" "$STUB_DIR/calls" 2>/dev/null; }

test_fresh_container_no_tag() {
    mk_repo; run promote --to beta
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    grep -q '^android PASS' "$(SUMF promote-beta)" && grep -q '^ios PASS' "$(SUMF promote-beta)" || return "$(fail "summary: $(cat "$(SUMF promote-beta)")")"
    called '^play promote --from internal --to beta' && called '^asc beta 1261' || return "$(fail "calls: $(cat "$STUB_DIR/calls")")"
}
test_misses_listed_before_touch() {
    mk_repo ""
    SRC_DIR="$T/nosrc" STUB_BLOCKED="androidpublisher.googleapis.com" STUB_TEXTS_FAIL=1 run promote --to production --hold
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    local k
    for k in 'secrets' 'androidpublisher.googleapis.com' 'store texts' 'screenshots' 'PLAY_MANAGED_PUBLISHING'; do
        grep -qi "$k" "$T/out" || return "$(fail "miss '$k' not listed: $(cat "$T/out")")"
    done
    [ ! -e "$STUB_DIR/decrypts" ] || return "$(fail "decrypted")"
}
test_beta_suffix_refused_for_production() {
    mk_repo -beta; mk_shots
    run promote --to production --from internal
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -qi 'suffix' "$T/out" || return "$(fail "no suffix miss: $(cat "$T/out")")"
    [ "$(count "$STUB_DIR/decrypts")" = 0 ] || return "$(fail "decrypted")"
}
test_hold_refused_for_beta() {
    mk_repo; PLAY_MANAGED_PUBLISHING=on run promote --to beta --hold
    [ "$RC" != 0 ] || return "$(fail "accepted")"
    [ "$(count "$STUB_DIR/decrypts")" = 0 ] || return "$(fail "decrypted")"
}
test_retry_android_already_promoted() {
    mk_repo; STUB_ALREADY=1 run promote --to beta --platform android
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    grep -q '^android PASS already on beta' "$(SUMF promote-beta)" || return "$(fail "summary: $(cat "$(SUMF promote-beta)")")"
    called '^play promote' || return "$(fail "promote not called")"
    # and the same run fails when promote really fails (the test can see a failure)
    mk_repo; STUB_PROMOTE_FAIL=1 run promote --to beta --platform android
    [ "$RC" = 1 ] && grep -q '^android FAIL' "$(SUMF promote-beta)" || return "$(fail "failure not seen: rc=$RC")"
}
test_ios_fail_android_pass() {
    mk_repo; STUB_I_FAIL=1 run promote --to beta
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -q '^android PASS' "$(SUMF promote-beta)" && grep -q '^ios FAIL' "$(SUMF promote-beta)" || return "$(fail "summary: $(cat "$(SUMF promote-beta)")")"
    grep -qx 'retry: make release-promote TO=beta PLATFORM=ios' "$(SUMF promote-beta)" || return "$(fail "retry: $(cat "$(SUMF promote-beta)")")"
    grep -q 'PLATFORM=android' "$(SUMF promote-beta)" && return "$(fail "retry for the passed platform")"
    true
}
test_one_decrypt_both_platforms() {
    mk_repo; run promote --to beta
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    [ "$(count "$STUB_DIR/decrypts")" = 1 ] || return "$(fail "decrypts=$(count "$STUB_DIR/decrypts")")"
    grep -q '^play tracks.*sess=set' "$STUB_DIR/calls" && grep -q '^asc build.*sess=set' "$STUB_DIR/calls" || return "$(fail "no session: $(cat "$STUB_DIR/calls")")"
    [ "$(ramdirs)" = 0 ] || return "$(fail "ramdir left")"
    [ -s "$STUB_DIR/keyseen" ] || return "$(fail "positive control: the stub never saw the sentinel in the decrypted key")"
    grep -rq "$SENTINEL" "$T/out" "$R/.local" && return "$(fail "sentinel leaked into the output or .local/")"
    true
}
test_publish_refuses_when_ios_in_review() {
    mk_repo ""; STUB_STATE=IN_REVIEW run publish --platform ios
    [ "$RC" = 1 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    called '^asc release' && return "$(fail "release was called")"
    called '^asc state' || return "$(fail "state not read")"
    grep -q 'IN_REVIEW' "$(SUMF publish)" || return "$(fail "state not reported: $(cat "$(SUMF publish)")")"
}
test_publish_hold_needs_play_confirmation() {
    mk_repo ""; run publish
    [ "$RC" = 1 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    grep -q 'PLAY_APPROVED' "$T/out" || return "$(fail "no hint: $(cat "$T/out")")"
    [ ! -e "$STUB_DIR/decrypts" ] || return "$(fail "decrypted")"
    PLAY_APPROVED=yes run publish
    [ "$RC" = 0 ] || return "$(fail "confirmed run rc=$RC: $(cat "$T/out")")"
    called '^asc release' || return "$(fail "not released")"
    grep -q '^next: click Publish in Play Console now' "$(SUMF publish)" || return "$(fail "summary: $(cat "$(SUMF publish)")")"
}
test_publish_explicit_rollout() {
    mk_repo ""; run publish --platform android --rollout 0.5
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    called '^play rollout --version-code 1261 --fraction 0.5' || return "$(fail "calls: $(cat "$STUB_DIR/calls")")"
    mk_repo ""; run publish --rollout 0.5   # both platforms: a known rollout needs no Play confirmation
    [ "$RC" = 0 ] || return "$(fail "both: rc=$RC: $(cat "$T/out")")"
    called '^asc release' || return "$(fail "ios not released")"
    mk_repo ""; run publish --platform android --rollout 2
    [ "$RC" = 1 ] && [ "$(count "$STUB_DIR/decrypts")" = 0 ] || return "$(fail "bad rollout accepted: rc=$RC")"
}
test_publish_marker_is_only_a_hint() {
    mk_repo ""; mkdir -p "$R/.local/release/1261/promote-production"; echo 0.1 > "$R/.local/release/1261/promote-production/android.rollout"
    run publish --platform android
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    called '^play ' && return "$(fail "a staged rollout was completed nobody asked for: $(cat "$STUB_DIR/calls")")"
    grep -q 'ROLLOUT=1.0' "$(SUMF publish)" && grep -q '0.1' "$(SUMF publish)" || return "$(fail "no hint: $(cat "$(SUMF publish)")")"
    run publish --platform android --rollout 1.0
    called '^play rollout --version-code 1261 --fraction 1.0' || return "$(fail "explicit 1.0: $(cat "$STUB_DIR/calls")")"
}
test_publish_retry_line_carries_rollout() {
    mk_repo ""; STUB_STATE=IN_REVIEW run publish --rollout 0.5
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -qx 'retry: make release-publish PLATFORM=ios' "$(SUMF publish)" || return "$(fail "ios retry: $(cat "$(SUMF publish)")")"
    mk_repo ""; STUB_A_FAIL=1 run publish --platform android --rollout 0.5
    grep -qx 'retry: make release-publish PLATFORM=android ROLLOUT=0.5' "$(SUMF publish)" || return "$(fail "android retry: $(cat "$(SUMF publish)")")"
}
test_publish_rerun_after_release_is_pass() {
    local s
    for s in READY_FOR_SALE PENDING_APPLE_RELEASE PROCESSING_FOR_APP_STORE; do
        mk_repo ""; STUB_STATE=$s run publish --platform ios
        [ "$RC" = 0 ] || return "$(fail "$s: rc=$RC: $(cat "$T/out")")"
        called '^asc release' && return "$(fail "$s: release called again")"
        grep -q "already" "$(SUMF publish)" || return "$(fail "$s: summary: $(cat "$(SUMF publish)")")"
    done
}
test_production_ios_requires_the_beta_build() {
    mk_repo ""; mk_shots; run promote --to production --platform ios
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    called '^asc build 1261 --require-beta' && called '^asc production 1261 .*--require-beta' || return "$(fail "calls: $(cat "$STUB_DIR/calls")")"
    mk_repo ""; mk_shots; run promote --to production --platform ios --from internal
    [ "$RC" = 0 ] || return "$(fail "internal: rc=$RC")"
    called '^asc .*--require-beta' && return "$(fail "FROM=internal still requires the beta: $(cat "$STUB_DIR/calls")")"
    mk_repo; run promote --to beta --platform ios
    called '^asc .*--require-beta' && return "$(fail "beta promote requires the beta")"
    true
}
test_production_ios_preflight_lists_post_touch_misses() {
    mk_repo ""; mk_shots; rm "$R/fastlane/review_information.local.yml" "$R/fastlane/metadata/ios/en-US/release_notes.txt"; git add -A; git commit -qm x
    ASC_RUBY=/nonexistent/ruby JQ=/nonexistent/jq run promote --to production --platform ios
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    local k
    for k in review_information release_notes jq ruby; do grep -qi "$k" "$T/out" || return "$(fail "miss '$k' not listed: $(cat "$T/out")")"; done
    [ ! -e "$STUB_DIR/decrypts" ] || return "$(fail "decrypted")"
    mk_repo ""; mk_shots; rm "$R/fastlane/review_information.local.yml"
    ASC_RUBY=/nonexistent/ruby run promote --to production --platform android
    grep -qi 'review_information' "$T/out" && return "$(fail "android-only run asks for the iOS review contact")"
    true
}
test_rollout_refused_for_beta() {
    mk_repo; run promote --to beta --rollout 0.5
    [ "$RC" = 1 ] && grep -qi 'rollout' "$T/out" && [ ! -e "$STUB_DIR/decrypts" ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
}
test_production_from_internal_only_suggests_beta_first() {
    mk_repo ""; mk_shots; STUB_TRACKS=internal run promote --to production --platform android
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -q 'TO=beta' "$R/.local/release/1261/promote-production/android.log" && grep -q 'FROM=internal' "$R/.local/release/1261/promote-production/android.log" \
        || return "$(fail "log: $(cat "$R/.local/release/1261/promote-production/android.log")")"
}
test_status_fails_when_any_ios_call_fails() {
    mk_repo; STUB_BUILD_FAIL=1 run status
    [ "$RC" = 1 ] || return "$(fail "build failure hidden: rc=$RC")"
    mk_repo; STUB_STATE_FAIL=1 run status
    [ "$RC" = 1 ] || return "$(fail "state failure hidden: rc=$RC")"
}
test_publish_without_rollout_prints_both_steps() {
    mk_repo ""; run publish --platform android
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    called '^play ' && return "$(fail "play was called")"
    grep -q '^next: click Publish in Play Console now if the release is held' "$(SUMF publish)" && grep -q 'ROLLOUT=<f>' "$(SUMF publish)" \
        || return "$(fail "summary: $(cat "$(SUMF publish)")")"
}
test_production_android_uploads_approved_screenshots() {
    mk_repo ""; mk_shots; STUB_TRACKS="internal beta" run promote --to production --platform android
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    called '^images --check' || return "$(fail "no preflight check")"
    local i p; i=$(grep -n '^images --src' "$STUB_DIR/calls" | cut -d: -f1 | head -1); p=$(grep -n '^play promote' "$STUB_DIR/calls" | cut -d: -f1 | head -1)
    [ -n "$i" ] && [ -n "$p" ] && [ "$i" -lt "$p" ] || return "$(fail "images not copied before promote: $(cat "$STUB_DIR/calls")")"
    called '^play promote .*--with-listing' || return "$(fail "no --with-listing")"
    [ "$(cat "$R/.local/release/1261/promote-production/android.rollout")" = 1.0 ] || return "$(fail "no marker")"
    mk_repo ""; mk_shots; STUB_IMG_CHECK_FAIL=1 run promote --to production --platform android
    [ "$RC" = 1 ] && grep -q 'partial locale' "$T/out" && [ ! -e "$STUB_DIR/decrypts" ] || return "$(fail "check failure not a miss: rc=$RC $(cat "$T/out")")"
    mk_repo ""; STUB_TRACKS="internal beta" run promote --to production --platform android --screenshots keep
    [ "$RC" = 0 ] || return "$(fail "keep: rc=$RC: $(cat "$T/out")")"
    called '^images' && return "$(fail "images touched with keep")"
    called '^play promote .*--with-listing' && return "$(fail "listing with keep")"
    mk_repo ""; mk_shots; STUB_TRACKS="internal beta" run promote --to production
    grep -q -e '--force-' "$STUB_DIR/calls" && return "$(fail "forced by default: $(cat "$STUB_DIR/calls")")"
    mk_repo ""; mk_shots; STUB_I_FAIL=1 STUB_TRACKS="internal beta" run promote --to production --screenshots all
    called '^play promote .*--with-listing --force-images' && called '^asc production .*--force-screenshots' || return "$(fail "all: $(cat "$STUB_DIR/calls")")"
    grep -qx 'retry: make release-promote TO=production PLATFORM=ios SCREENSHOTS=all' "$(SUMF promote-production)" || return "$(fail "all retry: $(cat "$(SUMF promote-production)")")"
    true
}
test_production_screenshot_check_counts_jpg_and_rejects_empty_folder() {
    # promoted Play images are NN.jpg (store-screenshots), App Store ones NN.png: both must count
    mk_repo ""; mk_shots; STUB_TRACKS="internal beta" run promote --to production --platform android
    [ "$RC" = 0 ] || return "$(fail ".jpg-only android set refused: rc=$RC: $(cat "$T/out")")"
    mk_repo ""; mk_shots; rm -f "$T"/shots/android/en-US/phone/*
    STUB_TRACKS="internal beta" run promote --to production --platform android
    [ "$RC" = 1 ] && grep -q 'too few images' "$T/out" || return "$(fail "empty folder passed: rc=$RC: $(cat "$T/out")")"
}
test_hold_with_rollout_refused() {
    mk_repo ""; mk_shots; PLAY_MANAGED_PUBLISHING=on run promote --to production --hold --rollout 0.1
    [ "$RC" = 1 ] && grep -q 'rollout' "$T/out" && [ ! -e "$STUB_DIR/decrypts" ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
}
test_dry_run_touches_nothing() {
    mk_repo; SRC_DIR="$T/nosrc" STUB_BLOCKED="androidpublisher.googleapis.com api.appstoreconnect.apple.com" run promote --to beta --dry-run
    [ "$RC" = 0 ] || return "$(fail "dry run needs no secrets mount or egress: rc=$RC: $(cat "$T/out")")"
    grep -q 'dry-run' "$T/out" || return "$(fail "no plan")"
    [ ! -e "$STUB_DIR/decrypts" ] || return "$(fail "decrypted")"
    called '^play promote .*--dry-run' && called '^asc beta 1261 .*--dry-run' || return "$(fail "helpers not asked to dry-run: $(cat "$STUB_DIR/calls")")"
    grep -v -e '--dry-run' -e '^check-texts' "$STUB_DIR/calls" | grep -q . && return "$(fail "a call without --dry-run: $(cat "$STUB_DIR/calls")")"
    grep -q 'sess=set' "$STUB_DIR/calls" && return "$(fail "secrets session in a dry run")"
    mk_repo ""; run publish --dry-run --platform ios
    [ "$RC" = 0 ] && called '^asc state 1261 --dry-run' && called '^asc release 1261 --dry-run' && [ ! -e "$STUB_DIR/decrypts" ] || return "$(fail "publish dry-run: rc=$RC $(cat "$STUB_DIR/calls")")"
    mk_repo ""; run publish --dry-run --platform android --rollout 0.5
    called '^play rollout .*--fraction 0.5 .*--dry-run' || return "$(fail "rollout dry-run: $(cat "$STUB_DIR/calls")")"
}
test_hold_retry_line_and_asc_egress_line() {
    mk_repo ""; mk_shots; STUB_I_FAIL=1 STUB_TRACKS="internal beta" PLAY_MANAGED_PUBLISHING=on run promote --to production --hold
    grep -qx 'retry: make release-promote TO=production PLATFORM=ios HOLD=1 PLAY_MANAGED_PUBLISHING=on' "$(SUMF promote-production)" || return "$(fail "retry: $(cat "$(SUMF promote-production)")")"
    grep -q 'net egress rm api.appstoreconnect.apple.com' "$(SUMF promote-production)" || return "$(fail "no asc egress line")"
}
test_make_rejects_bad_flags() {
    local o
    make -s -C "$REAL_REPO" release-promote TO=beta HOLD=0 >/dev/null 2>&1 && return "$(fail "HOLD=0 accepted")"
    make -s -C "$REAL_REPO" release-promote TO=beta DRY_RUN=0 >/dev/null 2>&1 && return "$(fail "DRY_RUN=0 accepted")"
    make -s -C "$REAL_REPO" release-publish ROLLOUT=2 >/dev/null 2>&1 && return "$(fail "ROLLOUT=2 accepted")"
    o=$(make -s -n -C "$REAL_REPO" release-publish ROLLOUT=0.5 PLATFORM=android 2>&1)
    grep -q 'publish --platform android --rollout 0.5' <<<"$o" || return "$(fail "make -n: $o")"
    make -s -C "$REAL_REPO" release-promote TO=beta SCREENSHOTS=some >/dev/null 2>&1 && return "$(fail "SCREENSHOTS=some accepted")"
    o=$(make -s -n -C "$REAL_REPO" release-promote TO=production SCREENSHOTS=all 2>&1)
    grep -q -e '--screenshots all' <<<"$o" || return "$(fail "make -n SCREENSHOTS=all: $o")"
}
test_beta_promote_carries_no_rollout_and_ios_uses_english_changelog() {
    mk_repo; run promote --to beta
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    called '^play promote .*--rollout' && return "$(fail "beta promote carried --rollout")"
    called '^asc beta 1261 --whats-new .*/android/en-US/changelogs/1261.txt' || return "$(fail "calls: $(cat "$STUB_DIR/calls")")"
    called '^check-texts .*--platform both' || return "$(fail "platform not passed")"
    mk_repo; run promote --to beta --platform android
    called '^check-texts .*--platform android' || return "$(fail "platform not passed (android)")"
    mk_repo ""; mk_shots; STUB_TRACKS="internal beta" run promote --to production --platform android
    called '^play promote .*--to production .*--rollout 1.0' || return "$(fail "production lacks --rollout: $(cat "$STUB_DIR/calls")")"
    mk_repo; rm -f "$R/fastlane/metadata/android/en-US/changelogs/1261.txt"; git commit -qam x
    run promote --to beta --platform ios
    [ "$RC" = 1 ] && grep -q 'changelog' "$T/out" && [ ! -e "$STUB_DIR/decrypts" ] || return "$(fail "missing changelog not a miss: $(cat "$T/out")")"
}
test_copied_screenshots_do_not_block_retry() {
    mk_repo ""; mk_shots; mkdir -p "$R/fastlane/metadata/android/en-US/images/phone"; echo a > "$R/fastlane/metadata/android/en-US/images/phone/1.png"
    git add -A; git commit -qm images; echo b > "$R/fastlane/metadata/android/en-US/images/phone/1.png"
    STUB_TRACKS="internal beta" run promote --to production --platform android
    [ "$RC" = 0 ] || return "$(fail "dirty images blocked: rc=$RC $(cat "$T/out")")"
    grep -q '^next: .*commit the copied screenshots (fastlane/metadata/android/\*/images)' "$(SUMF promote-production)" || return "$(fail "no commit hint: $(cat "$(SUMF promote-production)")")"
}
test_beta_next_line_is_beta_period() {
    mk_repo; run promote --to beta
    grep -q '^next: .*beta period.*make release-promote TO=production' "$(SUMF promote-beta)" || return "$(fail "next: $(cat "$(SUMF promote-beta)")")"
    grep -q 'github-release' "$(SUMF promote-beta)" && return "$(fail "github line after promote beta")"
    true
}
test_dry_run_creates_nothing_and_skips_confirmation() {
    mk_repo ""; run publish --dry-run
    [ "$RC" = 0 ] || return "$(fail "dry-run publish asked for confirmation: rc=$RC $(cat "$T/out")")"
    [ ! -e "$R/.local/release/1261" ] || return "$(fail "run dir created in a dry run")"
}
test_dry_run_production_does_not_demand_the_review_contact_file() {
    mk_repo ""; mk_shots; rm "$R/fastlane/review_information.local.yml"
    run promote --to production --platform ios --dry-run
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    grep -qi 'would be required' "$T/out" && grep -q 'review_information' "$T/out" || return "$(fail "no would-be-required note: $(cat "$T/out")")"
    run promote --to production --platform ios
    [ "$RC" = 1 ] || return "$(fail "real run accepted a missing contact file")"
}
test_dry_run_and_status_show_the_beta_build() {
    mk_repo ""; mk_shots; run promote --to production --platform ios --dry-run
    called '^asc build 1261 --require-beta --dry-run' || return "$(fail "calls: $(cat "$STUB_DIR/calls")")"
    grep -qi 'beta group' "$T/out" && grep -q 'IN_BETA_TESTING' "$T/out" || return "$(fail "dry text does not say so: $(cat "$T/out")")"
    mk_repo; run status
    called '^asc build 1261 --require-beta' && grep -q 'IN_BETA_TESTING' "$T/out" || return "$(fail "status: $(cat "$T/out")")"
    mk_repo; STUB_NOBETA=1 run status
    [ "$RC" = 0 ] && grep -qi 'production would be refused' "$T/out" || return "$(fail "no-beta status: rc=$RC $(cat "$T/out")")"
}
test_status_writes_nothing() {
    mk_repo; run status
    [ "$RC" = 0 ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    called '^play tracks' && called '^asc build' && called '^asc state' || return "$(fail "calls: $(cat "$STUB_DIR/calls")")"
    grep -q '^play promote\|^play rollout\|^asc release\|^asc beta\|^asc production' "$STUB_DIR/calls" && return "$(fail "a write was called")"
    true
}
wiped_on_signal() {   # wiped_on_signal <TERM|INT|HUP> <expected rc>
    mk_repo; export STUB_A_SLEEP=30; rm -f "$T/pg"
    envs perl -e '$SIG{INT}="DEFAULT"; setpgrp(0,0); open(my $f, ">", "'"$T/pg"'"); print $f $$; close $f; exec @ARGV' bash "$SCRIPT" promote --to beta --platform android < /dev/null > "$T/out" 2>&1 &
    local job=$! i
    unset STUB_A_SLEEP
    for i in $(seq 100); do [ "$(count "$STUB_DIR/pids")" -ge 1 ] && [ -s "$T/pg" ] && break; sleep 0.1; done
    local bg; bg=$(cat "$T/pg" 2>/dev/null)
    [ -n "$bg" ] && [ "$(count "$STUB_DIR/pids")" -ge 1 ] || { kill -9 -- -"$bg" 2>/dev/null; return "$(fail "never started: $(cat "$T/out")")"; }
    [ "$(ramdirs)" = 1 ] || return "$(fail "no ram dir while running")"
    kill -"$1" -- -"$bg"; wait "$job"; RC=$?
    [ "$RC" = "$2" ] || return "$(fail "rc=$RC: $(cat "$T/out")")"
    sleep 0.3
    [ "$(ramdirs)" = 0 ] || return "$(fail "ramdir left")"
    local p; for p in $(cat "$STUB_DIR/pids" "$STUB_DIR/sleeppids" 2>/dev/null); do kill -0 "$p" 2>/dev/null && return "$(fail "pid $p alive")"; done
    true
}
test_ram_dir_wiped_on_term() { wiped_on_signal TERM 143; }
test_ram_dir_wiped_on_int() { wiped_on_signal INT 130; }
test_ram_dir_wiped_on_hup() { wiped_on_signal HUP 129; }

export STUB_DIR="$T/stub"
for t in $(declare -F | awk '{print $3}' | grep '^test_'); do
    [[ -z "$FILTER" || "$t" == *"$FILTER"* ]] || continue
    cur=$t; rm -f "$T/failflag"
    "$t" >/dev/null 2>"$T/err" || : > "$T/failflag"
    [ -s "$T/err" ] && cat "$T/err"
    if [ -e "$T/failflag" ]; then failn=$((failn + 1)); echo "not ok $t"; else pass=$((pass + 1)); echo "ok   $t"; fi
done
echo "$pass passed, $failn failed"
[ "$failn" = 0 ]
