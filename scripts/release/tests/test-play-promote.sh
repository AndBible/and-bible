#!/usr/bin/env bash
# Tests for scripts/release/play-promote.sh without Play: fastlane is a stub (FASTLANE) that records argv to
# $STUB_DIR/calls and prints a canned track list per track (STUB_TRACK_<track>, format "[1299, 1300]" as
# `fastlane run google_play_track_version_codes` prints it; the S2-validated log format).
# Run: bash scripts/release/tests/test-play-promote.sh [name-filter]
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SCRIPT="$(cd "$HERE/.." && pwd)/play-promote.sh"
T="$(mktemp -d)"
FILTER="${1:-}"
trap 'rm -rf "$T"' EXIT
pass=0; failn=0; cur=
fail() { echo "FAIL [$cur]: $*" >&2; : > "$T/failflag"; echo 1; }
SENTINEL="PLAY-SENTINEL-$RANDOM$RANDOM$RANDOM"
export STUB_DIR="$T/stub"
mkdir -p "$T/sess" "$T/notes/en-US/changelogs"; echo "notes" > "$T/notes/en-US/changelogs/1300.txt"
printf '{"type": "service_account", "private_key": "%s"}\n' "$SENTINEL" > "$T/sess/play-service-account.json"

cat > "$T/fastlane" <<'EOS'
#!/usr/bin/env bash
printf 'fastlane %s\n' "$*" >> "$STUB_DIR/calls"
if [ "$1" = run ]; then
    for a in "$@"; do case "$a" in track:*) t="${a#track:}" ;; esac; done
    v="STUB_TRACK_$t"
    echo "[10:11:12]: Driving the lane [7, 8]"      # other bracket groups must not be mistaken for version codes
    echo "[10:11:12]: Result: ${!v:-[]}"
    echo "[10:11:13]: done [9]"
    exit "${STUB_TRACKS_RC:-0}"
fi
[ -z "${STUB_SUPPLY_ERR:-}" ] || { echo "$STUB_SUPPLY_ERR"; exit 1; }
exit "${STUB_SUPPLY_RC:-0}"
EOS
chmod +x "$T/fastlane"

run() {   # run <args>: stdout+stderr in $T/out, stdout alone in $T/stdout, status in $RC
    rm -f "$STUB_DIR/calls"; mkdir -p "$STUB_DIR"
    FASTLANE="$T/fastlane" RELEASE_SECRETS_DIR="$T/sess" bash "$SCRIPT" "$@" --out "$T/logs" > "$T/stdout" 2> "$T/stderr"
    RC=$?; cat "$T/stdout" "$T/stderr" > "$T/out"
}
supply_line() { grep '^fastlane supply' "$STUB_DIR/calls" 2>/dev/null; }

test_listing_uploads_texts_only() {   # store listing (texts, video, icon, feature graphic) without track, build, changelogs or screenshots
    mkdir -p "$T/meta/en-US"; echo t > "$T/meta/en-US/title.txt"
    run listing --metadata-dir "$T/meta"
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "listing uploaded" ] || return "$(fail "out: $(cat "$T/stdout")")"
    local l; l=$(supply_line)
    for f in "--metadata_path $T/meta" "--skip_upload_metadata false" "--skip_upload_changelogs true" \
             "--skip_upload_images false" "--skip_upload_screenshots true" "--skip_upload_aab true" "--skip_upload_apk true"; do
        [[ "$l" == *"$f"* ]] || return "$(fail "missing '$f' in: $l")"
    done
    for f in "--track_promote_to" "--version_code" "--rollout" "--release_status"; do
        [[ "$l" != *"$f"* ]] || return "$(fail "unexpected '$f' in: $l")"
    done
    ! grep -q '^fastlane run' "$STUB_DIR/calls" || return "$(fail "listing must not list tracks")"
}
test_listing_needs_metadata_dir() {
    run listing --metadata-dir "$T/nope"
    [ "$RC" != 0 ] && ! supply_line >/dev/null || return "$(fail "rc=$RC $(cat "$T/out")")"
}
test_listing_failure_is_reported() {
    mkdir -p "$T/meta/en-US"
    STUB_SUPPLY_ERR="[!] yue - Invalid request" run listing --metadata-dir "$T/meta"
    [ "$RC" != 0 ] && grep -q "supply failed" "$T/out" || return "$(fail "rc=$RC $(cat "$T/out")")"
}
test_listing_dry_run_hides_key() {
    mkdir -p "$T/meta/en-US"
    run listing --metadata-dir "$T/meta" --dry-run
    grep -q '\[dry-run\].*--skip_upload_metadata false.*<session>/play-service-account.json' "$T/out" || return "$(fail "$(cat "$T/out")")"
    ! grep -q "$SENTINEL" "$T/out" || return "$(fail "key leaked")"
}
test_tracks_lists_holders() {
    STUB_TRACK_internal="[1299, 1300]" STUB_TRACK_beta="[1300]" STUB_TRACK_production="[1200]" run tracks 1300
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "tracks: internal beta" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_tracks_none() {
    STUB_TRACK_internal="[1]" run tracks 1300
    [ "$(cat "$T/stdout")" = "tracks: none" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_tracks_not_substring() {   # 130 must not match 1300
    STUB_TRACK_internal="[1300]" run tracks 130
    [ "$(cat "$T/stdout")" = "tracks: none" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_promote_beta_args() {
    STUB_TRACK_internal="[1300]" run promote --from internal --to beta --version-code 1300
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "promoted 1300 internal -> beta" ] || return "$(fail "out: $(cat "$T/stdout")")"
    local l; l=$(supply_line)
    for f in "--track internal" "--track_promote_to beta" "--version_code 1300" "--track_promote_release_status completed" \
        "--skip_upload_aab true" "--skip_upload_apk true" "--skip_upload_metadata true" "--skip_upload_images true" \
        "--skip_upload_screenshots true" "--package_name net.bible.android.activity" "--json_key $T/sess/play-service-account.json"; do
        case "$l" in *"$f"*) ;; *) return "$(fail "missing '$f' in: $l")" ;; esac
    done
}
test_promote_production_rollout_partial() {
    STUB_TRACK_beta="[1300]" run promote --from beta --to production --version-code 1300 --rollout 0.2
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    local l; l=$(supply_line)
    case "$l" in *"--track_promote_release_status completed"*"--rollout 0.2"*) ;; *) return "$(fail "$l")" ;; esac
    case "$l" in *" --release_status"*) return "$(fail "plain --release_status used: $l")" ;; esac
}
test_promote_production_full() {
    STUB_TRACK_beta="[1300]" run promote --from beta --to production --version-code 1300 --rollout 1.0
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    local l; l=$(supply_line)
    case "$l" in *"--track_promote_release_status completed"*) ;; *) return "$(fail "$l")" ;; esac
    case "$l" in *"--rollout"*) return "$(fail "fraction flag on full rollout: $l")" ;; esac
}
test_already_on_target_is_pass() {
    STUB_TRACK_internal="[1300]" STUB_TRACK_beta="[1300]" run promote --from internal --to beta --version-code 1300
    [ "$RC" = 0 ] || return "$(fail "rc=$RC")"
    [ "$(cat "$T/stdout")" = "already on beta: 1300" ] || return "$(fail "out: $(cat "$T/stdout")")"
    [ -z "$(supply_line)" ] || return "$(fail "supply was called")"
}
test_not_on_source_fails() {
    STUB_TRACK_internal="[1]" run promote --from internal --to beta --version-code 1300
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    [ "$(cat "$T/stdout")" = "not on internal: 1300" ] || return "$(fail "out: $(cat "$T/stdout")")"
    [ -z "$(supply_line)" ] || return "$(fail "supply was called")"
}
test_with_listing_uploads_metadata() {
    STUB_TRACK_beta="[1300]" run promote --from beta --to production --version-code 1300 --notes-dir "$T/notes" --with-listing
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    local l; l=$(supply_line)
    case "$l" in *"--metadata_path $T/notes"*) ;; *) return "$(fail "no metadata_path: $l")" ;; esac
    case "$l" in *"--skip_upload_metadata false"*"--skip_upload_images false"*"--skip_upload_screenshots false"*) ;; *) return "$(fail "$l")" ;; esac
    case "$l" in *"--sync_image_upload true"*) ;; *) return "$(fail "unchanged images are sent again: $l")" ;; esac
    STUB_TRACK_beta="[1300]" run promote --from beta --to production --version-code 1300 --notes-dir "$T/notes" --with-listing --force-images
    l=$(supply_line)
    case "$l" in *"--sync_image_upload"*) return "$(fail "--force-images still syncs: $l")" ;; *"--skip_upload_screenshots false"*) ;; *) return "$(fail "force: $l")" ;; esac
}
test_notes_without_listing_skips_listing() {
    STUB_TRACK_beta="[1300]" run promote --from beta --to production --version-code 1300 --notes-dir "$T/notes"
    local l; l=$(supply_line)
    case "$l" in *"--metadata_path $T/notes"*"--skip_upload_changelogs false"*"--skip_upload_metadata true"*"--skip_upload_images true"*"--skip_upload_screenshots true"*) ;; *) return "$(fail "$l")" ;; esac
}
test_dry_run_runs_nothing() {
    run promote --from internal --to beta --version-code 1300 --dry-run
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ ! -s "$STUB_DIR/calls" ] || return "$(fail "fastlane called: $(cat "$STUB_DIR/calls")")"
    grep -q '\[dry-run\].*--track_promote_to beta.*<session>/play-service-account.json' "$T/out" || return "$(fail "$(cat "$T/out")")"
}
test_rollout_subcommand() {
    STUB_TRACK_production="[1300]" run rollout --version-code 1300 --fraction 0.5
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "rollout 1300 production 0.5" ] || return "$(fail "out: $(cat "$T/stdout")")"
    case "$(supply_line)" in *"--track production"*"--rollout 0.5"*) ;; *) return "$(fail "$(supply_line)")" ;; esac
    case "$(supply_line)" in *track_promote_to*) return "$(fail "track_promote_to on rollout raise")" ;; esac
}
test_rollout_no_inprogress_release() {
    STUB_TRACK_production="[1300]" STUB_SUPPLY_ERR="[10:11:13]: Unable to find the requested release on track 'production'" \
        run rollout --version-code 1300 --fraction 0.5
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -q "no inProgress release" "$T/stderr" || return "$(fail "message: $(cat "$T/stderr")")"
}
test_supply_not_on_source_error_text() {
    STUB_TRACK_internal="[1300]" STUB_SUPPLY_ERR="[10:11:13]: Track 'internal' doesn't have any releases" \
        run promote --from internal --to beta --version-code 1300
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    [ "$(cat "$T/stdout")" = "not on internal: 1300" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_rollout_requires_production() {
    STUB_TRACK_beta="[1300]" run rollout --version-code 1300 --fraction 0.5
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    [ -z "$(supply_line)" ] || return "$(fail "supply called")"
}
test_bad_args() {
    run promote --from production --to beta --version-code 1300; [ "$RC" != 0 ] || return "$(fail "backwards promote accepted")"
    run promote --from internal --to beta --version-code x; [ "$RC" != 0 ] || return "$(fail "bad version code accepted")"
    run promote --from beta --to production --version-code 1 --rollout 1.5; [ "$RC" != 0 ] || return "$(fail "rollout 1.5 accepted")"
    run promote --from beta --to production --version-code 1 --rollout 0; [ "$RC" != 0 ] || return "$(fail "rollout 0 accepted")"
}
test_supply_failure_fails_with_log() {
    STUB_TRACK_internal="[1300]" STUB_SUPPLY_ERR="boom" run promote --from internal --to beta --version-code 1300
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -q "supply.log" "$T/stderr" || return "$(fail "no log pointer: $(cat "$T/stderr")")"
}
test_json_key_never_on_stdout() {
    STUB_TRACK_internal="[1300]" run promote --from internal --to beta --version-code 1300
    STUB_TRACK_internal="[1300]" STUB_SUPPLY_ERR="failed" run promote --from internal --to beta --version-code 1300
    if grep -q "$SENTINEL" "$T/out" "$STUB_DIR/calls"; then return "$(fail "sentinel leaked")"; fi
    if grep -rq "$SENTINEL" "$T/logs" 2>/dev/null; then return "$(fail "sentinel in logs")"; fi
    grep -q -- "--json_key $T/sess/play-service-account.json" "$STUB_DIR/calls" || return "$(fail "json_key is not a path")"
}

test_missing_value_does_not_hang() {
    local a
    for a in "promote --from" "promote --to" "promote --version-code" "promote --from internal --to beta --version-code 1300 --rollout" \
        "promote --from internal --to beta --version-code 1300 --notes-dir" "rollout --version-code" "rollout --version-code 1300 --fraction"; do
        # shellcheck disable=SC2086
        timeout 5 env FASTLANE="$T/fastlane" RELEASE_SECRETS_DIR="$T/sess" bash "$SCRIPT" $a --out "$T/logs" >/dev/null 2>&1 < /dev/null
        [ "$?" != 124 ] || return "$(fail "hang: $a")"
    done
    timeout 5 env FASTLANE="$T/fastlane" bash "$SCRIPT" promote --from internal --to beta --version-code >/dev/null 2>&1
    [ "$?" = 2 ] || return "$(fail "missing value must be a usage error (rc 2)")"
}
test_parser_reads_only_result_line() {
    STUB_TRACK_internal="[1]" run tracks 7
    [ "$(cat "$T/stdout")" = "tracks: none" ] || return "$(fail "7 from a log line matched: $(cat "$T/stdout")")"
    run tracks 9
    [ "$(cat "$T/stdout")" = "tracks: none" ] || return "$(fail "9 from a trailing line matched")"
}
test_rollout_full_already_complete_passes() {
    STUB_TRACK_production="[1300]" STUB_SUPPLY_ERR="Unable to find the requested release on track 'production'" \
        run rollout --version-code 1300 --fraction 1.0
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    [ "$(cat "$T/stdout")" = "rollout 1300 production already complete" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_rollout_full_not_on_production_fails() {
    STUB_TRACK_production="[1]" run rollout --version-code 1300 --fraction 1.0
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    [ "$(cat "$T/stdout")" = "not on production: 1300" ] || return "$(fail "out: $(cat "$T/stdout")")"
}
test_rollout_with_beta_rejected() {
    STUB_TRACK_internal="[1300]" run promote --from internal --to beta --version-code 1300 --rollout 0.5
    [ "$RC" != 0 ] || return "$(fail "accepted")"
    [ -z "$(supply_line)" ] || return "$(fail "supply called")"
}
test_notes_missing_changelog_fails_early() {
    mkdir -p "$T/notes2/en-US/changelogs"
    STUB_TRACK_internal="[1300]" run promote --from internal --to beta --version-code 1300 --notes-dir "$T/notes2"
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    grep -q "notes2/en-US/changelogs/1300.txt" "$T/stderr" || return "$(fail "message: $(cat "$T/stderr")")"
    [ -z "$(supply_line)" ] || return "$(fail "supply called")"
}
test_dry_run_quotes_args() {
    mkdir -p "$T/n o/en-US/changelogs"; echo x > "$T/n o/en-US/changelogs/1300.txt"
    run promote --from internal --to beta --version-code 1300 --notes-dir "$T/n o" --dry-run
    grep -qF -- "--metadata_path $T/n\\ o" "$T/out" || return "$(fail "unquoted: $(cat "$T/out")")"
}
test_rollout_integer_one_is_full() {
    STUB_TRACK_beta="[1300]" run promote --from beta --to production --version-code 1300 --rollout 1
    [ "$RC" = 0 ] || return "$(fail "rc=$RC $(cat "$T/out")")"
    case "$(supply_line)" in *"--rollout"*) return "$(fail "$(supply_line)")" ;; esac
}
test_rollout_argv() {
    STUB_TRACK_production="[1300]" run rollout --version-code 1300 --fraction 0.5
    local l; l=$(supply_line)
    for f in "--track production" "--rollout 0.5" "--version_code 1300" "--skip_upload_changelogs true" "--skip_upload_metadata true" \
        "--json_key $T/sess/play-service-account.json"; do
        case "$l" in *"$f"*) ;; *) return "$(fail "missing '$f': $l")" ;; esac
    done
}
test_failed_track_listing_fails() {
    STUB_TRACKS_RC=1 STUB_TRACK_internal="[1300]" run promote --from internal --to beta --version-code 1300
    [ "$RC" = 1 ] || return "$(fail "rc=$RC")"
    [ -z "$(supply_line)" ] || return "$(fail "supply called")"
    [ -z "$(cat "$T/stdout")" ] || return "$(fail "stdout: $(cat "$T/stdout")")"
}
test_no_notes_skips_changelogs() {
    STUB_TRACK_internal="[1300]" run promote --from internal --to beta --version-code 1300
    case "$(supply_line)" in *"--skip_upload_changelogs true"*) ;; *) return "$(fail "$(supply_line)")" ;; esac
    case "$(supply_line)" in *"--metadata_path"*) return "$(fail "metadata_path without notes")" ;; esac
}

for f in $(declare -F | awk '{print $3}' | grep '^test_'); do
    [[ -z "$FILTER" || "$f" == *"$FILTER"* ]] || continue
    cur="$f"; rm -f "$T/failflag"; rm -rf "$T/logs"
    "$f"
    if [ -e "$T/failflag" ]; then failn=$((failn+1)); else pass=$((pass+1)); fi
done
echo "play-promote tests: $pass passed, $failn failed"
[ "$failn" = 0 ]
